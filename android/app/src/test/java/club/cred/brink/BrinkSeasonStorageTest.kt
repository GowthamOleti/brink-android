package club.cred.brink

import android.app.Application
import android.content.Context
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkSeasonStorageTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun tearDown() { BrinkStorage.closeForTests() }

    @Test fun streamingRestoreKeepsSeasonInIncrementalFullAndPreviewRecords() {
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "BrinkSeasonStorageTest-IO") }
        try {
            worker.submit { verifyStreamingRestoreOnIo() }.get(30, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            worker.shutdownNow()
            check(worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) { "Season fixture IO worker did not stop" }
        }
    }

    private fun verifyStreamingRestoreOnIo() {
        val episode = Episode("episode", "show", "Episode", "Show", "Summary", "https://example.com/episode.mp3", 60, "Date", 0,
            notesHtml = "<p>Publisher notes</p>", seasonNumber = 4)
        val show = Show("show", "Show", "", "", "", 0, listOf(episode), "https://example.com/feed")
        val backup = JSONObject().put("format", "brink-android").put("version", 1)
            .put("catalog", JSONArray().put(BrinkCatalogCodec.legacyShow(show)))
            .put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0))
        listOf("liked", "followed", "queue", "bookmarks", "playlists").forEach { backup.put(it, JSONArray()) }
        ByteArrayInputStream(backup.toString().toByteArray()).use { input ->
            BrinkPreparedBackup.fromInput(context, input).use { prepared ->
                BrinkStorage.transaction(context) { prepared.replaceCatalog(context) }
            }
        }
        assertEquals(4, BrinkCatalogStore.episode(context, episode.id)?.seasonNumber)
        assertEquals(4, BrinkCatalogStore.showPreviewPage(context, show.id, 0).episodes.single().seasonNumber)
        assertEquals(episode.id, BrinkCatalogStore.showPreviewPage(context, show.id, 0).episodes.single().id)
        assertEquals("", BrinkCatalogStore.showPreviewPage(context, show.id, 0).episodes.single().notesHtml)
        // Export uses the actual raw records; it must not lose an additive field on restaging.
        BrinkBackupSnapshot.persisted(context).use { snapshot ->
            BrinkStorage.transaction(context) { snapshot.replaceCatalog(context) }
        }
        assertEquals(4, BrinkCatalogStore.episode(context, episode.id)?.seasonNumber)
    }
}
