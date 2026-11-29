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

/** Removing, deleting and archiving leave nothing behind that keeps counting, and can be undone where offered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkLibraryCleanupTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun tearDown() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db") }

    @Test fun undoingRemoveFromContinueListeningPutsThePlaceBackUnlessItWasPlayedSince() {
        val progress = BrinkProgress(context)
        progress.record("a", 40 * 60_000L, 1_000)
        progress.forgetPosition("a")
        assertEquals(0L, progress.snapshot().resumes["a"]!!.positionMs)
        progress.restorePosition("a", 40 * 60_000L)
        assertEquals(40 * 60_000L, progress.snapshot().resumes["a"]!!.positionMs)

        progress.forgetPosition("a")
        progress.record("a", 5_000, 1_000)
        progress.restorePosition("a", 40 * 60_000L)
        assertEquals("a newer listen wins over the undo", 5_000L, progress.snapshot().resumes["a"]!!.positionMs)
    }

    @Test fun deletedFilesLeavePlaylistsLikesBookmarksAndHistory() {
        val native = BrinkStorage.preferences(context, "brink-native")
        check(native.edit().putStringSet("liked", setOf("file", "kept"))
            .putString("playlists", JSONArray().put(JSONObject().put("id", "p").put("name", "Mix")
                .put("episodes", JSONArray(listOf("file", "kept")))).toString()).commit())
        BrinkBookmarksStore(context).add(Bookmark("file", 1_000, "note"))
        BrinkProgress(context).record("file", 2_000, 1_000, completed = true)
        BrinkProgress(context).record("kept", 3_000, 1_000)

        BrinkLocalFileCleanup.forgetReferences(context, setOf("file"))

        assertEquals(setOf("kept"), native.getStringSet("liked", emptySet()))
        val episodes = JSONArray(native.getString("playlists", "[]")).getJSONObject(0).getJSONArray("episodes")
        assertEquals(listOf("kept"), List(episodes.length()) { episodes.getString(it) })
        assertTrue(BrinkBookmarksStore(context).snapshot().none { it.episodeId == "file" })
        val snapshot = BrinkProgress(context).snapshot()
        assertEquals(listOf("kept"), snapshot.history.map { it.episodeId })
        assertFalse("file" in snapshot.completed || "file" in snapshot.resumes)
    }

    @Test fun clearingHistoryKeepsPlacesPlayedMarksAndTheListeningTotal() {
        val progress = BrinkProgress(context)
        progress.record("a", 40_000, 5_000)
        progress.record("b", 60_000, 7_000, completed = true)
        val total = progress.snapshot().totalMs
        progress.clearHistory()
        val after = progress.snapshot()
        assertTrue(after.history.isEmpty())
        assertEquals(40_000L, after.resumes["a"]!!.positionMs)
        assertTrue("b" in after.completed)
        assertEquals(total, after.totalMs)
    }

    @Test fun archivesWaitingOnUndoAreRememberedUntilReleased() {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        BrinkArchiveRelease.add(prefs, 100L, listOf("a", "b"))
        BrinkArchiveRelease.add(prefs, 200L, listOf("c"))
        assertEquals(listOf(100L to listOf("a", "b"), 200L to listOf("c")), BrinkArchiveRelease.read(prefs))
        BrinkArchiveRelease.remove(prefs, 100L)
        assertEquals(listOf(200L to listOf("c")), BrinkArchiveRelease.read(prefs))
        repeat(40) { BrinkArchiveRelease.add(prefs, 1_000L + it, listOf("x$it")) }
        assertEquals("bounded", 16, BrinkArchiveRelease.read(prefs).size)
    }
}
