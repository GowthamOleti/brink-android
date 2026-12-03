package club.cred.brink

import android.app.Application
import android.content.Context
import android.util.JsonToken
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkIphoneLibraryBackupTest {
    private lateinit var context: Context
    private val feed = "https://example.invalid/podcast.xml"
    private val audio = "https://example.invalid/episode.mp3?token=abc"

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        BrinkCatalogStore.save(context, emptyList())
    }

    @After fun tearDown() { BrinkStorage.closeForTests() }

    @Test fun importPreservesExistingIdentityAndMergesLibraryOnRetry() {
        val local = Episode("android-episode", "android-show", "Saved locally", "Show", "Notes", audio, 120, "", 0)
        BrinkCatalogStore.save(context, listOf(Show("android-show", "My Android show", "Publisher", "News", "", 0,
            listOf(local), feed)))
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putFloat("speed", 1.25f).putStringSet("liked", setOf("android-like")).commit()
        BrinkPlaybackStore(context).save(PlaybackSnapshot("android-episode", positionMs = 8_000))
        BrinkProgress(context).record("android-episode", 8_000, 900)

        val bytes = backup()
        repeat(2) {
            bytes.inputStream().use { input ->
                BrinkIphoneLibraryBackup.prepare(context, input) {}.use { staged ->
                    assertTrue(staged.preview.fromIphone)
                    assertEquals(1, staged.preview.shows)
                    assertEquals(3, staged.preview.episodes)
                    assertEquals(1_778_307_200_000L, staged.preview.createdAt)
                    BrinkStorage.transaction(context) { staged.merge(context) }
                }
            }
        }

        assertEquals(listOf("android-show"), BrinkCatalogStore.showIds(context))
        val ids = BrinkCatalogStore.episodeIds(context, "android-show").toList()
        assertEquals(3, ids.size)
        assertEquals("android-episode", ids.first())
        assertEquals("Notes", BrinkCatalogStore.episode(context, "android-episode")?.description)
        val imported = ids.single { BrinkCatalogStore.episode(context, it)?.title == "New episode" }
        val completed = ids.single { BrinkCatalogStore.episode(context, it)?.title == "Finished episode" }
        assertEquals(setOf("android-show"), prefs.getStringSet("followed", emptySet()))
        assertEquals(setOf("android-like", "android-episode"), prefs.getStringSet("liked", emptySet()))
        assertEquals(1.25f, prefs.getFloat("speed", 1f))
        assertEquals(20, prefs.getInt("skipBackSeconds", 0))
        assertEquals(listOf(imported), BrinkPlaybackStore(context).snapshot().queue)
        assertEquals(8_000L, BrinkPlaybackStore(context).snapshot().positionMs)
        assertEquals(8_000L, BrinkProgress(context).position("android-episode"))
        assertEquals(12_000L, BrinkProgress(context).position(imported))
        assertTrue(completed in BrinkProgress(context).snapshot().completed)
        assertEquals(120_000L, BrinkProgress(context).snapshot().totalMs)
        assertEquals(listOf("android-show"), BrinkCollectionsStore(context).snapshot().folders.single().showIds)
        val playlist = JSONArray(prefs.getString("playlists", "[]")).getJSONObject(0)
        assertEquals(imported, playlist.getJSONArray("episodes").getString(0))
        val bookmarks = JSONArray(prefs.getString("bookmarks", "[]"))
        assertEquals(1, bookmarks.length())
        assertEquals("Published moment\nKeep this\n\nSecond note at the same timestamp", bookmarks.getJSONObject(0).getString("note"))
    }

    @Test fun corruptAndTruncatedFramesNeverPreviewOrChangeTheLibrary() {
        BrinkStorage.write(context, "sentinel", "kept")
        val frame = backup()
        for (invalid in listOf(frame.copyOf(7), frame + byteArrayOf(1), frame.copyOfRange(4, frame.size))) {
            assertTrue(runCatching {
                ByteArrayInputStream(invalid).use { BrinkIphoneLibraryBackup.prepare(context, it) {}.close() }
            }.isFailure)
        }
        val truncated = runCatching {
            ByteArrayInputStream(frame.copyOf(frame.size - 48)).use { BrinkIphoneLibraryBackup.prepare(context, it) {}.close() }
        }.exceptionOrNull()
        assertTrue(truncated?.userMessage(context).orEmpty().contains("Export a new copy from Brink on iPhone"))
        assertEquals("kept", BrinkStorage.read(context, "sentinel"))
        assertFalse(context.cacheDir.listFiles().orEmpty().any { it.name.startsWith("brink-iphone-backup-") })
    }

    @Test fun recognizesRawDeflateProducedByAppleFoundation() {
        // "BRKB" + NSData.compressed(using: .zlib) of {"schemaVersion":1}.
        val frame = "42524b42ab562a4ece48cd4d0c4b2d2acecccf53b232ac0500"
            .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        BrinkIphoneLibraryBackup.expand(frame.inputStream(), {}) { reader ->
            reader.beginObject()
            assertEquals("schemaVersion", reader.nextName())
            assertEquals(1, reader.nextInt())
            reader.endObject()
            assertEquals(JsonToken.END_DOCUMENT, reader.peek())
        }
    }

    @Test fun importReceiptsCommitWithLibraryAndSurviveLaterTransfers() {
        val first = "a".repeat(64)
        val second = "b".repeat(64)
        BrinkIphoneLibraryBackup.prepare(context, backup().inputStream()) {}.use { staged ->
            assertFalse(BrinkAppleImportPolicy.wasImported(context, first))
            assertThrows(IllegalStateException::class.java) {
                BrinkStorage.transaction(context) {
                    staged.merge(context)
                    BrinkAppleImportPolicy.recordImport(context, first)
                    error("Apple account changed before commit")
                }
            }
        }
        assertTrue(BrinkCatalogStore.showIds(context).isEmpty())
        assertFalse(BrinkAppleImportPolicy.wasImported(context, first))
        for (digest in listOf(first, second)) {
            BrinkIphoneLibraryBackup.prepare(context, backup().inputStream()) {}.use { staged ->
                BrinkStorage.transaction(context) {
                    staged.merge(context)
                    BrinkAppleImportPolicy.recordImport(context, digest)
                }
            }
        }
        BrinkStorage.closeForTests()
        assertTrue(BrinkAppleImportPolicy.wasImported(context, first))
        assertTrue(BrinkAppleImportPolicy.wasImported(context, second))
        assertFalse(BrinkAppleImportPolicy.wasImported(context, "c".repeat(64)))
        assertEquals(1, BrinkCatalogStore.showIds(context).size)
    }

    @Test fun importsThousandsOfEpisodeReferencesIncrementallyAndStopsWhenCancelled() {
        val count = 4_096
        val library = JSONObject().put("schemaVersion", 1).put("podcasts", JSONArray()).put("upNext", JSONArray().apply {
            repeat(count) { i -> put(episode("Episode $i", "https://example.invalid/$i.mp3")) }
        })
        val bytes = iphoneBackupFixture(library)
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            BrinkIphoneLibraryBackup.prepare(context, bytes.inputStream()) {
                if (++checks == 300) error("Transfer cancelled")
            }
        }
        assertFalse(context.cacheDir.listFiles().orEmpty().any { it.name.startsWith("brink-iphone-backup-") })
        assertTrue(BrinkCatalogStore.showIds(context).isEmpty())
        BrinkIphoneLibraryBackup.prepare(context, bytes.inputStream()) {}.use { staged ->
            assertEquals(count, staged.preview.episodes)
            BrinkStorage.transaction(context) { staged.merge(context) }
        }
        val queue = BrinkPlaybackStore(context).snapshot().queue
        assertEquals(count, queue.size)
        assertEquals(count, queue.toSet().size)
        assertEquals("Episode 0", BrinkCatalogStore.episode(context, queue.first())?.title)
        assertEquals("Episode ${count - 1}", BrinkCatalogStore.episode(context, queue.last())?.title)
    }

    private fun backup(): ByteArray {
        val original = episode("Original", audio.replaceFirst("https://", "http://"))
        val incoming = episode("New episode", "https://example.invalid/new.mp3")
        val finished = episode("Finished episode", "https://example.invalid/finished.mp3")
        val library = JSONObject().put("schemaVersion", 1)
            .put("playlists", JSONArray().put(JSONObject().put("episodes", JSONArray().put(incoming)).put("name", "Later").put("id", "playlist-1")))
            .put("folders", JSONArray().put(JSONObject().put("id", "folder-1").put("name", "News").put("podcastFeedURLs", JSONArray().put(feed))))
            .put("upNext", JSONArray().put(incoming))
            .put("starred", JSONArray().put(original))
            .put("inProgress", JSONArray()
                .put(JSONObject().put("episode", incoming).put("currentTime", 12).put("lastPlayed", 800_000_000))
                .put(JSONObject().put("episode", original).put("currentTime", 40).put("lastPlayed", 800_000_000)))
            .put("history", JSONArray().put(JSONObject().put("episode", finished).put("completedAt", 799_999_000)))
            .put("bookmarks", JSONArray()
                .put(JSONObject().put("episode", original).put("timestampSeconds", 5.5)
                    .put("title", "Published moment").put("note", "Keep this"))
                .put(JSONObject().put("episode", original).put("timestampSeconds", 5.5)
                    .put("note", "Second note at the same timestamp")))
            .put("listeningStats", JSONObject().put("totalSeconds", 120))
            .put("preferences", JSONObject().put("playbackRate", 1.5).put("skipBackSeconds", 20))
            .put("podcasts", JSONArray().put(JSONObject().put("name", "From iPhone").put("artistName", "Publisher")
                .put("feedURL", feed).put("artworkURL", "").put("genres", JSONArray().put("News"))))
        return iphoneBackupFixture(library)
    }

    private fun episode(title: String, url: String): JSONObject = JSONObject()
        .put("title", title).put("audioURL", url).put("feedURL", feed).put("duration", 120)
        .put("podcastTitle", "From iPhone").put("episodeDescription", "Description")
}

internal fun iphoneBackupFixture(library: JSONObject): ByteArray {
    val raw = JSONObject().put("schemaVersion", 1).put("generatedAt", 800_000_000).put("library", library)
    val output = ByteArrayOutputStream().apply { write("BRKB".toByteArray()) }
    val deflater = Deflater(Deflater.DEFAULT_COMPRESSION, true)
    try {
        DeflaterOutputStream(output, deflater).use { it.write(raw.toString().toByteArray()) }
    } finally { deflater.end() }
    return output.toByteArray()
}
