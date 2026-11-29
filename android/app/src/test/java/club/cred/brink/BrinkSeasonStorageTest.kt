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

    @Test fun backupKeepsNotesOnlyForEpisodesTheListenerActedOn() {
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "BrinkSeasonStorageTest-IO") }
        try {
            worker.submit {
                fun episode(id: String) = Episode(id, "show", "Episode $id", "Show", "Summary $id", "https://example.com/$id.mp3", 60, "Date", 0,
                    notesHtml = "<p>Notes $id</p>")
                val show = Show("show", "Show", "", "", "", 0, listOf(episode("liked"), episode("other")), "https://example.com/feed")
                val backup = JSONObject().put("format", "brink-android").put("version", 1)
                    .put("catalog", JSONArray().put(BrinkCatalogCodec.legacyShow(show)))
                    .put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0))
                listOf("liked", "followed", "queue", "bookmarks", "playlists").forEach { backup.put(it, JSONArray()) }
                ByteArrayInputStream(backup.toString().toByteArray()).use { input ->
                    BrinkPreparedBackup.fromInput(context, input).use { prepared -> BrinkStorage.transaction(context) { prepared.replaceCatalog(context) } }
                }
                check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf("liked")).commit())
                BrinkBackupSnapshot.persisted(context).use { snapshot ->
                    assertEquals("<p>Notes liked</p>", snapshot.episode("liked")!!.getString("notesHtml"))
                    assertEquals("Summary liked", snapshot.episode("liked")!!.getString("description"))
                    val other = snapshot.episode("other")!!
                    assertFalse(other.has("notesHtml") || other.has("description"))
                    assertEquals("https://example.com/other.mp3", other.getString("audio"))
                    // A trimmed backup still restores every episode.
                    BrinkStorage.transaction(context) { snapshot.replaceCatalog(context) }
                }
                assertEquals("Episode other", BrinkCatalogStore.episode(context, "other")?.title)
                assertEquals("<p>Notes liked</p>", BrinkCatalogStore.episode(context, "liked")?.notesHtml)
            }.get(30, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            worker.shutdownNow()
            check(worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) { "Season fixture IO worker did not stop" }
        }
    }

    @Test fun backupWritesAFeedFollowedTwiceUnderTheShowThatOwnsItsEpisodes() {
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor { task -> Thread(task, "BrinkSeasonStorageTest-IO") }
        try {
            worker.submit {
                // The same feed followed from search and by URL: two shows, one set of episode IDs.
                fun show(id: String) = Show(id, "Show", "", "", "", 0, listOf("one", "two").map { episode ->
                    Episode(episode, id, "Episode $episode", "Show", "", "https://example.com/$episode.mp3", 60, "Date", 0)
                }, "https://example.com/feed")
                BrinkCatalogStore.save(context, listOf(show("search-copy"), show("url-copy")))
                val owner = BrinkCatalogStore.episode(context, "one")!!.showId
                val other = listOf("search-copy", "url-copy").single { it != owner }
                assertEquals(listOf("one", "two"), BrinkCatalogStore.episodeIds(context, other).toList())
                BrinkBackupSnapshot.persisted(context).use { snapshot ->
                    assertEquals(owner, snapshot.episode("one")!!.getString("showId"))
                    assertEquals(owner, snapshot.episode("two")!!.getString("showId"))
                    BrinkStorage.transaction(context) { snapshot.replaceCatalog(context) }
                }
                // Both follows survive; the episodes come back once, under the show the app already played them from.
                assertEquals(setOf("search-copy", "url-copy"), BrinkCatalogStore.showIds(context).toSet())
                assertEquals(owner, BrinkCatalogStore.episode(context, "one")?.showId)
                assertEquals(listOf("one", "two"), BrinkCatalogStore.episodeIds(context, owner).toList())
            }.get(30, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            worker.shutdownNow()
            check(worker.awaitTermination(5, java.util.concurrent.TimeUnit.SECONDS)) { "Season fixture IO worker did not stop" }
        }
    }
}
