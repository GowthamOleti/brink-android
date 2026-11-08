package club.cred.brink

import android.app.Application
import android.content.Context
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
    @Test fun twentyOneMiBExportFailsWhileWritingAndDeletesOnlyItsTemporaryArtifacts() {
        val before = temporaryCount()
        val result = runCatching { prepared(1500, "metadata ".repeat(2000)) }
        assertTrue(result.exceptionOrNull() is IllegalArgumentException)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("20 MiB"))
        assertEquals(before, temporaryCount())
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
