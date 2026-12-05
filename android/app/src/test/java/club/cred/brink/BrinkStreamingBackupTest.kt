package club.cred.brink

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.util.JsonWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkStreamingBackupTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        context.cacheDir.listFiles()?.filter { it.name.startsWith("prepared-backup-") || it.name.startsWith("brink-drive-download-") }?.forEach { it.deleteRecursively() }
    }
    @After fun tearDown() { BrinkStorage.closeForTests() }
    private fun metadata() = JSONObject().put("format", "brink-android").put("version", 1).put("createdAt", 123)
        .put("liked", JSONArray()).put("followed", JSONArray()).put("queue", JSONArray()).put("bookmarks", JSONArray()).put("playlists", JSONArray())
        .put("progress", JSONObject().put("history", JSONArray()).put("resumes", JSONArray()).put("completed", JSONArray()).put("total", 0))
    private fun episode(index: Int, description: String = "Description") = JSONObject().put("id", "episode-$index").put("showId", "show")
        .put("title", "Episode $index").put("showTitle", "Show").put("audio", "https://example.invalid/audio/$index")
        .put("description", description).put("notesHtml", "<p>Notes $index</p>")
    private fun prepared(count: Int = 2, description: String = "Description"): BrinkPreparedBackup = BrinkPreparedBackup.create(context) { output ->
        JsonWriter(output.writer(Charsets.UTF_8)).use { writer ->
            writer.beginObject()
            val metadata = metadata()
            metadata.keys().forEach { writer.name(it); BrinkBackupJson.writeValue(writer, metadata.get(it)) }
            writer.name("catalog").beginArray().beginObject()
            // Episodes deliberately precede the metadata header to pin order-independent staging.
            writer.name("episodes").beginArray()
            repeat(count) { BrinkBackupJson.writeValue(writer, episode(it, description)) }
            writer.endArray().name("id").value("show").name("title").value("Show")
            writer.endObject().endArray().endObject()
        }
    }
    private fun temporaryCount() = context.cacheDir.listFiles().orEmpty().count { it.name.startsWith("prepared-backup-") }

    @Test fun priorProcessCacheCleanupKeepsLivePreparedHandlesAndUnrelatedFiles() {
        prepared().use { live ->
            val orphan = File(context.cacheDir, "prepared-backup-${java.util.UUID.randomUUID()}").apply { mkdirs() }
            File(orphan, ".owner").writeText("prior-process")
            File(orphan, "library.json").writeText("old temporary bytes")
            val unrelated = File(context.cacheDir, "user-cache-directory").apply { mkdirs() }
            File(unrelated, "keep").writeText("kept")
            prepared().use { next ->
                assertFalse(orphan.exists())
                assertTrue(live.file.exists())
                live.verify(); next.verify()
                assertTrue(File(unrelated, "keep").exists())
            }
            unrelated.deleteRecursively()
        }
    }

    @Test fun legacyJsonStreamsThroughPreviewAndAtomicCatalogReplacementWithoutLosingRawNotes() {
        prepared().use { backup ->
            assertEquals(1, backup.preview.shows); assertEquals(2, backup.preview.episodes)
            backup.verify()
            BrinkStorage.transaction(context) { backup.replaceCatalog(context) }
            assertTrue(BrinkCatalogStore.containsEpisode(context, "episode-1"))
            assertEquals("<p>Notes 1</p>", BrinkCatalogStore.episode(context, "episode-1")!!.notesHtml)
            val copied = File(context.cacheDir, "copy.json")
            copied.outputStream().use(backup::copyTo)
            assertEquals(backup.checksum, BrinkBackupJson.md5(copied))
            copied.delete()
        }
        assertEquals(0, temporaryCount())
    }
    @Test fun multiMegabyteCatalogUsesPerRecordStagingAndRetainsExactEpisodeCount() {
        prepared(400, "metadata ".repeat(2000)).use { backup ->
            assertTrue(backup.bytes > 6 * 1024 * 1024)
            assertEquals(400, backup.preview.episodes)
            assertTrue(backup.containsEpisode("episode-399"))
        }
    }
    @Test fun aFullPhoneFailsWhileWritingAndDeletesOnlyItsTemporaryArtifacts() {
        val before = temporaryCount()
        val result = runCatching { BrinkPreparedBackup.create(context) { output ->
            output.write("{".toByteArray())
            // Stands in for the phone filling up part-way through a large backup.
            BrinkBackupJson.requireSpace(context.cacheDir, Long.MAX_VALUE / 2)
        } }
        assertTrue(result.exceptionOrNull() is BrinkBackupJson.OutOfSpace)
        assertTrue(result.exceptionOrNull() is BrinkBackupJson.TooLarge)
        assertEquals(before, temporaryCount())
    }

    @Test fun aLibraryOverTheOldLimitsStagesAndCompressesWithNoSizeCap() {
        // About 72 MiB uncompressed: over both the old 64 MiB staging and 20 MiB Drive limits.
        val count = 4_200
        prepared(count, "metadata ".repeat(2000)).use { backup ->
            assertTrue(backup.bytes > 64L * 1024 * 1024)
            assertEquals(count, backup.preview.episodes)
            val compressed = backup.compressed()
            assertTrue(compressed.bytes < backup.bytes / 5)
            assertEquals(BrinkBackupJson.md5(compressed.file), compressed.checksum)
            assertSame(compressed, backup.compressed())
        }
    }

    @Test fun plainAndGzipInputDecodeToTheSameBytes() {
        val plain = "{\"format\":\"brink-android\"}".toByteArray()
        val zipped = java.io.ByteArrayOutputStream().also { out -> java.util.zip.GZIPOutputStream(out).use { it.write(plain) } }.toByteArray()
        assertArrayEquals(plain, BrinkBackupJson.decoded(ByteArrayInputStream(plain)).readBytes())
        assertArrayEquals(plain, BrinkBackupJson.decoded(ByteArrayInputStream(zipped)).readBytes())
        assertArrayEquals(byteArrayOf(0x1f), BrinkBackupJson.decoded(ByteArrayInputStream(byteArrayOf(0x1f))).readBytes())
    }

    @Test fun backupsLeaveOutRefetchableTextExceptForEpisodesTheListenerKept() {
        val metadata = metadata().put("liked", JSONArray().put("liked")).put("queue", JSONArray().put("queued"))
            .put("bookmarks", JSONArray().put(JSONObject().put("episode", "bookmarked").put("position", 1)))
            .put("playlists", JSONArray().put(JSONObject().put("id", "p").put("name", "P").put("episodes", JSONArray().put("listed"))))
            .put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0)
                .put("resumes", JSONArray().put(JSONObject().put("id", "started").put("position", 5_000))
                    .put(JSONObject().put("id", "unstarted").put("position", 0))))
        val kept = BrinkBackupSnapshot.keptBodies(metadata)
        assertEquals(setOf("liked", "queued", "bookmarked", "listed", "started"), kept)
        fun written(id: String): JSONObject {
            val text = java.io.StringWriter()
            JsonWriter(text).use { BrinkBackupSnapshot.writeEpisode(it, episode(0).put("id", id), kept) }
            return JSONObject(text.toString())
        }
        val slim = written("unstarted")
        assertFalse(slim.has("description") || slim.has("notesHtml"))
        assertEquals(listOf("audio", "id", "showId", "showTitle", "title"), slim.keys().asSequence().sorted().toList())
        assertEquals("<p>Notes 0</p>", written("liked").getString("notesHtml"))
        assertEquals("Description", written("started").getString("description"))
    }

    @Test fun trimmedBackupsKeepEveryEpisodeTheListenersDataPointsAt() {
        val metadata = metadata().put("liked", JSONArray().put("liked")).put("queue", JSONArray().put("queued"))
            .put("bookmarks", JSONArray().put(JSONObject().put("episode", "bookmarked").put("position", 1)))
            .put("playlists", JSONArray().put(JSONObject().put("id", "p").put("name", "P").put("episodes", JSONArray().put("listed"))))
            .put("progress", JSONObject().put("total", 0).put("completed", JSONArray().put("finished"))
                .put("history", JSONArray().put(JSONObject().put("id", "heard").put("position", 0).put("listened", 1).put("at", 1)))
                .put("resumes", JSONArray().put(JSONObject().put("id", "unstarted").put("position", 0))))
            .put("archive", JSONObject().put("entries", JSONArray().put(JSONObject().put("id", "archived").put("archived", true))))
            .put("playback", PlaybackSnapshot("playing", listOf("queued"), 5).json())
        assertEquals(setOf("liked", "queued", "bookmarked", "listed", "finished", "heard", "unstarted", "archived", "playing", "downloaded"),
            BrinkBackupSnapshot.keptEpisodes(metadata, setOf("downloaded")))
        assertEquals(emptySet<String>(), BrinkBackupSnapshot.keptEpisodes(metadata().put("playback", PlaybackSnapshot().json())))
    }

    @Test fun driveAndFileBackupsDropUntouchedEpisodesButSyncKeepsThemAll() = runBlocking {
        fun row(id: String) = JSONObject().put("id", id).put("showId", "show").put("title", id).put("audio", "https://example.invalid/$id.mp3")
        val seed = metadata().put("catalog", JSONArray().put(JSONObject().put("id", "show").put("title", "Show")
            .put("episodes", JSONArray().put(row("liked")).put(row("finished")).put(row("untouched")))))
        seed.toString().byteInputStream().use { BrinkPreparedBackup.fromInput(context, it) }.use { backup ->
            BrinkStorage.transaction(context) { backup.replaceCatalog(context) }
        }
        check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf("liked")).commit())
        BrinkProgress(context).restore(JSONObject().put("history", JSONArray()).put("completed", JSONArray().put("finished")).put("total", 0))

        BrinkBackupSnapshot.afterPendingWrites(context, trimCatalog = true).use { trimmed ->
            assertTrue(trimmed.containsShow("show"))
            assertTrue(trimmed.containsEpisode("liked") && trimmed.containsEpisode("finished"))
            assertFalse(trimmed.containsEpisode("untouched"))
            // The trimmed file passes the same validation a restore runs.
            val copy = java.io.ByteArrayOutputStream().also(trimmed::copyTo).toByteArray()
            ByteArrayInputStream(copy).use { BrinkPreparedBackup.fromInput(context, it) }.use { assertEquals(2, it.preview.episodes) }
        }
        BrinkBackupSnapshot.afterPendingWrites(context).use { full -> assertTrue(full.containsEpisode("untouched")) }
    }

    @Test fun applyingASyncDocumentKeepsSavedNotesAndRewritesShowsInPlace() = runBlocking {
        prepared().use { backup -> BrinkStorage.transaction(context) { backup.replaceCatalog(context) } }
        val slot = BrinkCatalogStore.savedSlot(context, "show")
        assertNotNull(slot)
        // Google sync snapshots every row but leaves out notes for episodes the listener never touched.
        BrinkBackupSnapshot.afterPendingWrites(context).use { document ->
            assertFalse(document.episode("episode-1")!!.has("notesHtml"))
            BrinkStorage.transaction(context) { document.replaceCatalog(context) }
        }
        assertEquals(slot, BrinkCatalogStore.savedSlot(context, "show"))
        assertEquals("<p>Notes 1</p>", BrinkCatalogStore.episode(context, "episode-1")!!.notesHtml)
        assertEquals("Description", BrinkCatalogStore.episode(context, "episode-0")!!.description)

        // Another phone's edit still lands, with this phone's notes kept beside it.
        val changed = metadata().put("catalog", JSONArray().put(JSONObject().put("id", "show").put("title", "Show")
            .put("episodes", JSONArray().put(episode(0).put("title", "Renamed").apply { remove("description"); remove("notesHtml") })
                .put(JSONObject().put("id", "new").put("showId", "show").put("title", "New").put("audio", "https://example.invalid/new")))))
        changed.toString().byteInputStream().use { BrinkPreparedBackup.fromInput(context, it) }.use { document ->
            BrinkStorage.transaction(context) { document.replaceCatalog(context) }
        }
        val renamed = BrinkCatalogStore.episode(context, "episode-0")!!
        assertEquals("Renamed", renamed.title)
        assertEquals("<p>Notes 0</p>", renamed.notesHtml)
        assertTrue(BrinkCatalogStore.containsEpisode(context, "new"))
        // Episode rows are feed data: one this phone fetched but the other phone never saw is kept, with its notes.
        assertEquals("<p>Notes 1</p>", BrinkCatalogStore.episode(context, "episode-1")!!.notesHtml)
        assertEquals(listOf("episode-0", "new", "episode-1"), BrinkCatalogStore.episodeIds(context, "show").toList())
    }

    @Test fun aFeedFollowedTwiceKeepsItsEpisodesUnderBothShowsAfterASyncDocument() = runBlocking {
        fun episode(id: String, show: String) = Episode(id, show, id, show, "Notes $id", "https://example.invalid/$id.mp3", 60, "", 0)
        fun show(id: String) = Show(id, id, "", "", "", R.drawable.vergecast, listOf(episode("a", id), episode("b", id)))
        // Followed once from search and once by its URL: the same episode IDs under two shows.
        BrinkCatalogStore.save(context, listOf(show("itunes-1"), show("feed-1")))
        val owner = BrinkCatalogStore.indexedShow(context, "a")!!
        val other = if (owner == "itunes-1") "feed-1" else "itunes-1"
        // A sync document writes each episode once, under the show its index names.
        BrinkBackupSnapshot.afterPendingWrites(context).use { document ->
            assertEquals(0, document.episodeIds(other).count())
            BrinkStorage.transaction(context) { document.replaceCatalog(context) }
        }
        assertEquals(listOf("a", "b"), BrinkCatalogStore.episodeIds(context, other).toList())
        assertEquals(listOf("a", "b"), BrinkCatalogStore.episodeIds(context, owner).toList())
        assertEquals(owner, BrinkCatalogStore.indexedShow(context, "a"))
        assertTrue(BrinkCatalogStore.containsEpisode(context, "a"))
        // And the next document is the same, so repeated syncs do not flip ownership.
        BrinkBackupSnapshot.afterPendingWrites(context).use { assertEquals(0, it.episodeIds(other).count()) }
    }

    @Test fun aSyncDocumentThatChangesNothingRewritesNoRowsAndOneEditRewritesOnlyItsShow() = runBlocking {
        fun episode(id: String, show: String, title: String = id) =
            Episode(id, show, title, show, "Description of $id", "https://example.invalid/$id.mp3", 60, "", 0, notesHtml = "<p>Notes $id</p>")
        fun show(id: String) = Show(id, id, "", "", "", R.drawable.vergecast, List(3) { episode("$id-$it", id) })
        BrinkCatalogStore.save(context, listOf(show("one"), show("two")))
        // Routine sync: the document is this phone's own library, with untouched notes left out.
        BrinkBackupSnapshot.afterPendingWrites(context).use { document ->
            BrinkStorage.transaction(context) { document.replaceCatalog(context) }
        }
        assertEquals(0, BrinkCatalogStore.lastReplaceWrittenRows)
        assertEquals("<p>Notes one-1</p>", BrinkCatalogStore.episode(context, "one-1")!!.notesHtml)
        assertEquals(listOf("one-0", "one-1", "one-2"), BrinkCatalogStore.episodeIds(context, "one").toList())
        // Another phone renamed one episode: that show is rewritten in place with its notes kept, the other is not touched.
        val changed = BrinkBackupSnapshot.afterPendingWrites(context).use { document ->
            val text = document.file.readText()
            text.replace("\"title\":\"two-1\"", "\"title\":\"Renamed\"").also { assertNotEquals(text, it) }
        }
        changed.byteInputStream().use { BrinkPreparedBackup.fromInput(context, it) }.use { document ->
            BrinkStorage.transaction(context) { document.replaceCatalog(context) }
        }
        assertTrue(BrinkCatalogStore.lastReplaceWrittenRows in 1..4)
        assertEquals("Renamed", BrinkCatalogStore.episode(context, "two-1")!!.title)
        assertEquals("<p>Notes two-1</p>", BrinkCatalogStore.episode(context, "two-1")!!.notesHtml)
        assertEquals("<p>Notes one-0</p>", BrinkCatalogStore.episode(context, "one-0")!!.notesHtml)
        assertEquals(listOf("two-0", "two-1", "two-2"), BrinkCatalogStore.episodeIds(context, "two").toList())
    }

    @Test fun aKeptCopyOfAFeedFollowedTwiceTakesOverItsIndexWhenTheOwnerLeaves() = runBlocking {
        fun episode(id: String, show: String) = Episode(id, show, id, show, "Notes $id", "https://example.invalid/$id.mp3", 60, "", 0)
        fun show(id: String) = Show(id, id, "", "", "", R.drawable.vergecast, listOf(episode("a", id), episode("b", id)))
        BrinkCatalogStore.save(context, listOf(show("itunes-1"), show("feed-1")))
        val owner = BrinkCatalogStore.indexedShow(context, "a")!!
        val other = if (owner == "itunes-1") "feed-1" else "itunes-1"
        // The other phone unfollowed the copy that owned the episodes; this phone's document still lists them under it.
        val text = BrinkBackupSnapshot.afterPendingWrites(context).use { it.file.readText() }
        val document = JSONObject(text)
        val catalog = document.getJSONArray("catalog")
        val kept = JSONArray().apply { for (i in 0 until catalog.length()) catalog.getJSONObject(i).takeIf { it.getString("id") != owner }?.let(::put) }
        document.put("catalog", kept).put("followed", JSONArray().put(other))
        document.toString().byteInputStream().use { BrinkPreparedBackup.fromInput(context, it) }.use { prepared ->
            BrinkStorage.transaction(context) { prepared.replaceCatalog(context) }
        }
        assertFalse(BrinkCatalogStore.containsShow(context, owner))
        assertEquals(other, BrinkCatalogStore.indexedShow(context, "a"))
        assertEquals("Notes a", BrinkCatalogStore.episode(context, "a")!!.description)
        assertEquals(listOf("a", "b"), BrinkCatalogStore.episodeIds(context, other).toList())
    }

    @Test fun progressTooLargeForOneRecordIsRefusedWhenWrittenNotWhenRestored() {
        val resumes = JSONArray()
        // Restore budgets the whole progress field; each part alone stays under the record limit.
        val each = BrinkBackupJson.MAX_ENTITY_CHARS / 120 + 1
        repeat(each) { resumes.put(JSONObject().put("id", "episode-%040d".format(it)).put("position", 1_000).put("listened", 1_000).put("at", 1)) }
        val completed = JSONArray().apply { repeat(each) { put("completed-%040d".format(it)) } }
        val heavy = metadata().put("progress", JSONObject().put("history", JSONArray()).put("resumes", resumes).put("completed", completed).put("total", 0))
        assertTrue(resumes.toString().length < BrinkBackupJson.MAX_ENTITY_CHARS)
        assertTrue(runCatching { BrinkBackupSnapshot.requireRestorable(heavy) }.exceptionOrNull() is BrinkBackupJson.TooLarge)
        // A realistic heavy listener: 10,000 started and 10,000 finished episodes both write and restore.
        val usual = JSONArray().apply { repeat(10_000) { put(JSONObject().put("id", "e-%032d".format(it)).put("position", 1).put("listened", 1).put("at", 1)) } }
        val listener = metadata().put("progress", JSONObject().put("history", JSONArray()).put("resumes", usual)
            .put("completed", JSONArray().apply { repeat(10_000) { put("e-%032d".format(it)) } }).put("total", 0))
        BrinkBackupSnapshot.requireRestorable(listener)
        val file = metadata().put("progress", listener.getJSONObject("progress")).put("catalog", JSONArray()).toString()
        file.byteInputStream().use { BrinkPreparedBackup.fromInput(context, it) }.use { assertEquals(0, it.preview.shows) }
    }

    @Test fun aTooLargeLibraryBacksOffForADayInsteadOfRetryingEveryChange() {
        val failedAt = 1_000_000L
        assertFalse(BrinkDriveBackup.backingOff(0, failedAt))
        assertTrue(BrinkDriveBackup.backingOff(failedAt, failedAt))
        assertTrue(BrinkDriveBackup.backingOff(failedAt, failedAt + BrinkDriveBackup.TOO_LARGE_BACKOFF_MS - 1))
        assertFalse(BrinkDriveBackup.backingOff(failedAt, failedAt + BrinkDriveBackup.TOO_LARGE_BACKOFF_MS))
        // A clock moved backwards does not block backups indefinitely.
        assertFalse(BrinkDriveBackup.backingOff(failedAt, failedAt - 1))
        assertTrue(runCatching { BrinkBackupJson.copy(ByteArrayInputStream(ByteArray(10)), java.io.ByteArrayOutputStream(), 5) }
            .exceptionOrNull() is BrinkBackupJson.TooLarge)
    }

    @Test fun backupsLeaveOutLinksRestoreWouldRejectSoTheirOwnValidationPasses() {
        assertTrue(BrinkBackupSnapshot.webLink("https://images.example.com/a.jpg"))
        listOf("assets/masters.jpg", "file:///data/a.jpg", "https://user@example.com/a.jpg", "https:///a.jpg",
            "https://bad_host.example.com/a.jpg", "not a url").forEach { assertFalse(it, BrinkBackupSnapshot.webLink(it)) }
        val text = java.io.StringWriter()
        JsonWriter(text).use {
            BrinkBackupSnapshot.writeEpisode(it, episode(0).put("artworkUrl", "assets/masters.jpg").put("link", "https://example.com/e"), setOf("episode-0"))
        }
        val written = JSONObject(text.toString())
        assertFalse(written.has("artworkUrl"))
        assertEquals("https://example.com/e", written.getString("link"))
        assertEquals("<p>Notes 0</p>", written.getString("notesHtml"))
        // The written row passes the same validation a restore runs.
        val header = JSONObject().put("id", "show").put("title", "Show")
        BrinkBackup.validateCatalogRow(header, written.put("showId", "show"), context.filesDir)
    }

    private fun indexOf(haystack: ByteArray, needle: ByteArray, from: Int = 0): Int =
        (from..haystack.size - needle.size).first { start -> needle.indices.all { haystack[start + it] == needle[it] } }

    @Test fun driveUploadSendsTheCompressedCopyAndVerifiesItsChecksum() = runBlocking {
        prepared(200, "metadata ".repeat(500)).use { backup ->
            val compressed = backup.compressed()
            var uploaded: ByteArray? = null
            val client = BrinkDriveClient("fixture", streamTransport = DriveStreamTransport { _, method, length, body, type, _, response ->
                assertEquals("POST", method)
                assertTrue(type.startsWith("multipart/related"))
                val bytes = java.io.ByteArrayOutputStream().also { body!!(it) }.toByteArray()
                assertEquals(length, bytes.size.toLong())
                uploaded = bytes
                response.write(JSONObject().put("id", "backup_1").put("name", BrinkDriveClient.MANAGED_NAME)
                    .put("createdTime", "2026-11-08T10:00:00Z").put("size", compressed.bytes)
                    .put("appProperties", JSONObject().put(BrinkDriveClient.SOURCE_PROPERTY, "manual"))
                    .put("md5Checksum", compressed.checksum).toString().toByteArray())
            })
            val saved = client.upload(backup)
            assertEquals(compressed.bytes, saved.bytes)
            assertEquals(DriveBackupSource.Manual, saved.source)
            assertTrue(compressed.bytes * 4 < backup.bytes)
            val body = uploaded!!
            val metaStart = indexOf(body, "\r\n\r\n".toByteArray()) + 4
            val meta = JSONObject(String(body.copyOfRange(metaStart, indexOf(body, "\r\n--brink-".toByteArray(), metaStart)), Charsets.UTF_8))
            assertEquals("application/gzip", meta.getString("mimeType"))
            assertEquals("manual", meta.getJSONObject("appProperties").getString(BrinkDriveClient.SOURCE_PROPERTY))
            val header = "Content-Type: application/gzip\r\n\r\n".toByteArray()
            val start = indexOf(body, header) + header.size
            val end = indexOf(body, "\r\n--brink-".toByteArray(), start)
            val media = body.copyOfRange(start, end)
            assertArrayEquals(compressed.file.readBytes(), media)
            assertArrayEquals(backup.file.readBytes(), java.util.zip.GZIPInputStream(media.inputStream()).readBytes())
        }
    }

    @Test fun compressedDriveDownloadRestagesTheSameLibrary() = runBlocking {
        prepared(50).use { source ->
            val compressed = source.compressed()
            val remote = DriveBackup("backup_1", "2026-11-08T10:00:00Z", compressed.bytes, compressed.checksum)
            val client = BrinkDriveClient("fixture", streamTransport = DriveStreamTransport { _, method, _, _, _, _, response ->
                assertEquals("GET", method); compressed.file.inputStream().use { BrinkBackupJson.copy(it, response) }
            })
            client.downloadPrepared(context, remote).use { downloaded ->
                assertEquals(source.preview.episodes, downloaded.preview.episodes)
                assertEquals(source.checksum, downloaded.checksum)
                assertEquals(source.episode("episode-49").toString(), downloaded.episode("episode-49").toString())
            }
        }
    }
    @Test fun malformedGiantTokenIsRejectedWithoutChangingTheCommittedLibrary() {
        BrinkStorage.write(context, "sentinel", "kept")
        val prefix = ByteArrayInputStream("{\"format\":\"".toByteArray())
        val giant = object : InputStream() {
            var remaining = 4 * 1024 * 1024
            override fun read(): Int = if (remaining-- > 0) 'x'.code else -1
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining <= 0) return -1
                val count = minOf(length, remaining); buffer.fill('x'.code.toByte(), offset, offset + count); remaining -= count; return count
            }
        }
        val stream = java.io.SequenceInputStream(prefix, giant)
        assertTrue(runCatching { stream.use { BrinkPreparedBackup.fromInput(context, it) } }.isFailure)
        assertEquals("kept", BrinkStorage.read(context, "sentinel"))
        assertEquals(0, temporaryCount())
    }

    @Test @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun profilePhotoRoundTripsAndAnOlderBackupClearsIt() = runBlocking {
        val picture = Bitmap.createBitmap(12, 12, Bitmap.Config.ARGB_8888)
        val output = java.io.ByteArrayOutputStream()
        assertTrue(picture.compress(Bitmap.CompressFormat.JPEG, 85, output))
        picture.recycle()
        val photo = java.util.Base64.getEncoder().encodeToString(output.toByteArray())
        val prefs = BrinkStorage.preferences(context, "brink-extras")
        assertTrue(prefs.edit().putString(BrinkProfilePhoto.KEY, photo).commit())

        BrinkBackupSnapshot.afterPendingWrites(context).use { backup ->
            val extras = backup.metadata.getJSONObject("extras")
            assertEquals(photo, extras.getString(BrinkProfilePhoto.KEY))
            assertTrue(prefs.edit().remove(BrinkProfilePhoto.KEY).commit())
            BrinkExtrasBackup.restore(context, extras)
            assertEquals(photo, prefs.getString(BrinkProfilePhoto.KEY, null))

            extras.put(BrinkProfilePhoto.KEY, "data:image/jpeg;base64,invalid")
            val invalid = metadata().put("catalog", JSONArray()).put("extras", extras)
            assertThrows(IllegalArgumentException::class.java) {
                invalid.toString().byteInputStream().use { BrinkPreparedBackup.fromInput(context, it).close() }
            }
            assertEquals(photo, prefs.getString(BrinkProfilePhoto.KEY, null))
            extras.remove(BrinkProfilePhoto.KEY)
            BrinkExtrasBackup.restore(context, extras)
            assertNull(prefs.getString(BrinkProfilePhoto.KEY, null))
        }
    }
    @Test fun cancellationAndInvalidReferencesLeaveNoPreparedFilesOrActiveWrites() {
        var checks = 0
        val result = runCatching { ByteArrayInputStream(ByteArray(100_000)).use { input -> BrinkPreparedBackup.fromInput(context, input) {
            if (++checks == 3) throw CancellationException("cancelled fixture")
        } } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(0, temporaryCount())
        val invalid = metadata().put("catalog", JSONArray()).put("queue", JSONArray().put("missing"))
        val failure = runCatching { ByteArrayInputStream(invalid.toString().toByteArray()).use { BrinkPreparedBackup.fromInput(context, it) } }
        assertTrue(failure.isFailure)
        assertEquals(0, temporaryCount())
    }
    @Test fun duplicateCatalogIdsAndUnsafeXmlAreRejectedBeforeAnyRestore() {
        val invalid = metadata().put("catalog", JSONArray().put(JSONObject().put("id", "show").put("title", "Show")
            .put("episodes", JSONArray().put(episode(1)).put(episode(1)))))
        assertTrue(runCatching { ByteArrayInputStream(invalid.toString().toByteArray()).use { BrinkPreparedBackup.fromInput(context, it) } }.isFailure)
        val opml = File(context.cacheDir, "unsafe.opml").apply { writeText("<!DOCTYPE opml [<!ENTITY secret SYSTEM 'file:///etc/passwd'>]><opml/>") }
        assertTrue(runCatching { BrinkImportFiles.opml(opml) }.isFailure)
        opml.delete()
    }
    @Test fun streamingDriveUploadVerifiesChecksumBeforeAnyRetentionDeletion() = runBlocking {
        prepared().use { backup ->
            val methods = arrayListOf<String>()
            val client = BrinkDriveClient("fixture", streamTransport = DriveStreamTransport { _, method, length, body, _, _, response ->
                methods += method
                if (method == "POST") {
                    var bytes = 0L
                    body!!(object : OutputStream() {
                        override fun write(value: Int) { bytes++ }
                        override fun write(buffer: ByteArray, offset: Int, count: Int) { bytes += count }
                    })
                    assertEquals(length, bytes)
                    response.write(JSONObject().put("id", "backup_1").put("createdTime", "2026-11-08T10:00:00Z")
                        .put("size", backup.bytes).put("md5Checksum", "0".repeat(32)).toString().toByteArray())
                } else error("Unverified upload must not list or delete recovery points")
            })
            assertTrue(runCatching { client.upload(backup) }.isFailure)
            assertEquals(listOf("POST"), methods)
        }
    }
    @Test fun streamingDriveDownloadVerifiesRawBytesBeforeStagingAndCleansMismatches() = runBlocking {
        prepared().use { source ->
            val remote = DriveBackup("backup_1", "2026-11-08T10:00:00Z", source.bytes, source.checksum)
            val client = BrinkDriveClient("fixture", streamTransport = DriveStreamTransport { _, method, _, _, _, _, response ->
                assertEquals("GET", method); source.file.inputStream().use { BrinkBackupJson.copy(it, response) }
            })
            client.downloadPrepared(context, remote).use { downloaded -> assertEquals(source.preview.episodes, downloaded.preview.episodes) }
            assertTrue(runCatching { client.downloadPrepared(context, remote.copy(checksum = "0".repeat(32))) }.isFailure)
            assertEquals(1, temporaryCount()) // the fixture source remains owned by this use block
            assertFalse(context.cacheDir.listFiles().orEmpty().any { it.name.startsWith("brink-drive-download-") })
        }
    }
}
