package club.cred.brink

import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Exercises durable playback ownership without constructing a player, service, activity or UI. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkPlaybackStoreTest {
    private lateinit var context: Context
    private lateinit var show: Show

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        File(context.filesDir, "catalog-v2.json").delete()
        val episodes = listOf("A", "B", "C", "D").map { id ->
            Episode(id, "show", "Episode $id", "Test show", "", "https://example.com/$id.mp3",
                60, "Today", R.drawable.vergecast)
        }
        show = Show("show", "Test show", "Publisher", "Technology", "", R.drawable.vergecast,
            episodes, "https://example.com/feed.xml")
        BrinkRepository(context).saveShows(listOf(show))
    }

    @After fun tearDown() {
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
    }

    @Test fun backgroundAdvancesDurablyConsumeQueueAndCompletePreviousItems() {
        val store = BrinkPlaybackStore(context)
        store.save(PlaybackSnapshot("A", listOf("B", "C", "D"), 50_000))
        store.advance("A", 60_000, 1000, PlaybackSnapshot("B", listOf("C", "D"), 0))
        store.advance("B", 60_000, 2000, PlaybackSnapshot("C", listOf("D"), 500))

        BrinkStorage.closeForTests()
        val restored = BrinkPlaybackStore(context).snapshot()
        assertEquals("C", restored.currentId)
        assertEquals(listOf("D"), restored.queue)
        assertEquals(500L, restored.positionMs)
        val progress = BrinkProgress(context).snapshot()
        assertEquals(setOf("A", "B"), progress.completed)
        assertEquals(60_000L, progress.resumes.getValue("A").positionMs)
        assertEquals(60_000L, progress.resumes.getValue("B").positionMs)
    }

    @Test fun abortedAdvanceRollsBackBothCompletionAndPlaybackSnapshot() {
        val before = PlaybackSnapshot("A", listOf("B", "C", "D"), 40_000)
        val store = BrinkPlaybackStore(context)
        store.save(before)
        BrinkProgress(context).record("A", 40_000, 300)
        val progressBefore = BrinkProgress(context).export().toString()

        val failure = runCatching {
            BrinkStorage.transaction(context) {
                store.advance("A", 60_000, 1000, PlaybackSnapshot("B", listOf("C", "D"), 0))
                throw InterruptedTransition()
            }
        }
        assertTrue(failure.exceptionOrNull() is InterruptedTransition)
        BrinkStorage.closeForTests()
        assertEquals(before, BrinkPlaybackStore(context).snapshot())
        assertEquals(progressBefore, BrinkProgress(context).export().toString())
        assertFalse("A" in BrinkProgress(context).snapshot().completed)
    }

    @Test fun detachedQueuePreservesOrderAcrossReopenAndCannotRewriteActiveSession() {
        val store = BrinkPlaybackStore(context)
        store.detachedQueue(listOf("C", "A", "B"))
        BrinkStorage.closeForTests()
        val reopened = BrinkPlaybackStore(context)
        assertEquals(PlaybackSnapshot(null, listOf("C", "A", "B"), 0), reopened.snapshot())

        val active = PlaybackSnapshot("A", listOf("B", "D"), 2000)
        reopened.save(active)
        assertTrue(runCatching { reopened.detachedQueue(listOf("D", "C")) }.isFailure)
        assertEquals(active, reopened.snapshot())
    }

    @Test fun legacyBackupSelectsLatestKnownRemoteWhenNewestHistoryIsExcludedLocalAudio() {
        val remote = ListeningEntry("B", 7000, 1000, 1)
        val local = ListeningEntry("file-private", 22_000, 2000, 2)
        val progress = ListeningSnapshot(listOf(local, remote), emptySet(), 3000)
        val backup = BrinkBackupSnapshot.create(
            BrinkState(shows = listOf(show), queue = listOf("D", "B")),
            BrinkProgressPolicy.encode(progress), JSONObject(),
        )
        assertFalse(backup.has("playback"))

        BrinkPlaybackStore(context).restore(backup)
        BrinkStorage.closeForTests()
        assertEquals(PlaybackSnapshot("B", listOf("D"), 7000), BrinkPlaybackStore(context).snapshot())
    }

    @Test fun newBackupRetainsCurrentQueueAndPositionThroughRestoreAndReopen() {
        val saved = PlaybackSnapshot("C", listOf("D", "A"), 12_345)
        val backup = BrinkBackupSnapshot.create(
            BrinkState(shows = listOf(show), queue = saved.queue),
            BrinkProgressPolicy.encode(ListeningSnapshot(emptyList(), emptySet(), 0)), JSONObject(), saved,
        )
        assertEquals(saved, PlaybackSnapshot.decode(backup.getJSONObject("playback")))
        BrinkPlaybackStore(context).save(PlaybackSnapshot("B", listOf("A"), 1))

        BrinkPlaybackStore(context).restore(backup)
        BrinkStorage.closeForTests()
        assertEquals(saved, BrinkPlaybackStore(context).snapshot())
    }

    private class InterruptedTransition : RuntimeException()
}
