package club.cred.brink

import android.app.Application
import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.Callable
import java.util.concurrent.CancellationException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkQueueSortStoreTest {
    private lateinit var context: Context
    private val executor = Executors.newSingleThreadExecutor()
    private fun <T> io(action: () -> T): T = executor.submit(Callable(action)).get(10, TimeUnit.SECONDS)
    private val original = PlaybackSnapshot("current", listOf("a", "b", "unknown"), 12_345)
    private fun capture(mode: BrinkQueueSort = BrinkQueueSort.Newest, active: List<String>? = null) =
        io { BrinkQueueSortStore.capture(context, mode, active, BrinkStorage.restoreEpoch()) }
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        context.filesDir.resolve("catalog-v2.json").delete()
        io {
            val episodes = listOf("current", "a", "b").map { id -> Episode(id, "show", id, "Show", "", "https://example.com/$id.mp3", if (id == "a") 100 else 50, "", 0, publishedAt = if (id == "a") 100 else 200) }
            BrinkRepository(context).saveShows(listOf(Show("show", "Show", "Publisher", "", "", 0, episodes)))
            BrinkPlaybackStore(context).save(original)
        }
    }
    @After fun cleanup() {
        executor.shutdown(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @Test fun detachedSortAndUndoCommitTogetherAndPreserveCurrentResume() {
        val snapshot = capture()
        val sorted = io { BrinkQueueSortStore.sorted(context, snapshot) }
        assertEquals(listOf("b", "a", "unknown"), sorted)
        assertTrue(io { BrinkQueueSortStore.commit(context, snapshot, sorted, { true }) })
        BrinkStorage.closeForTests()
        assertEquals(original.copy(queue = sorted), io { BrinkPlaybackStore(context).snapshot() })
        val history = io { BrinkQueueHistoryStore.list(context) }
        assertEquals(1, history.entries.size)
        assertEquals(original.queue, io { BrinkQueueHistoryStore.load(context, history.entries.single().id, history.generation) }!!.pendingIds)
    }
    @Test fun postWriteOwnerRevocationRollsBackQueueAndUndo() {
        val snapshot = capture(); var checks = 0
        io {
            assertThrows(IllegalStateException::class.java) { BrinkQueueSortStore.commit(context, snapshot, snapshot.pending.reversed(), { ++checks == 1 }) }
            assertEquals(original, BrinkPlaybackStore(context).snapshot())
            assertTrue(BrinkQueueHistoryStore.list(context).entries.isEmpty())
        }
    }
    @Test fun postWriteCancellationRollsBackQueueAndUndo() {
        val snapshot = capture(); var checks = 0
        io {
            assertThrows(CancellationException::class.java) { BrinkQueueSortStore.commit(context, snapshot, snapshot.pending.reversed(), { true }) { if (++checks == 2) throw CancellationException() } }
            assertEquals(original, BrinkPlaybackStore(context).snapshot())
            assertTrue(BrinkQueueHistoryStore.list(context).entries.isEmpty())
        }
    }
    @Test fun staleDetachedRevisionDoesNotOverwriteNewerQueue() {
        val snapshot = capture()
        io {
            BrinkPlaybackStore(context).save(original.copy(queue = listOf("new")))
            assertThrows(IllegalStateException::class.java) { BrinkQueueSortStore.commit(context, snapshot, snapshot.pending.reversed(), { true }) }
            assertEquals(listOf("new"), BrinkPlaybackStore(context).snapshot().queue)
            assertTrue(BrinkQueueHistoryStore.list(context).entries.isEmpty())
        }
    }
    @Test fun remainingModeRejectsPendingProgressChangeButIgnoresCurrentTick() {
        io { BrinkProgress(context).record("a", 90_000, 0) }
        val first = capture(BrinkQueueSort.Shortest)
        assertEquals(listOf("a", "b", "unknown"), io { BrinkQueueSortStore.sorted(context, first) })
        io { BrinkProgress(context).record("b", 49_000, 0) }
        io { assertThrows(IllegalStateException::class.java) { BrinkQueueSortStore.commit(context, first, first.pending.reversed(), { true }) } }
        val second = capture(BrinkQueueSort.Shortest)
        io { BrinkProgress(context).record("current", 20_000, 10) }
        assertTrue(io { BrinkQueueSortStore.commit(context, second, BrinkQueueSortStore.sorted(context, second), { true }) })
    }
    @Test fun completedQueuedItemUsesReplayDurationRatherThanFinishedResume() {
        io { BrinkProgress(context).record("a", 99_000, 0, completed = true) }
        val snapshot = capture(BrinkQueueSort.Shortest)
        assertEquals(0L, snapshot.positions["a"])
        assertEquals(listOf("b", "a", "unknown"), io { BrinkQueueSortStore.sorted(context, snapshot) })
    }
    @Test fun activeTimelineHistoryDoesNotRewriteSavedPlayback() {
        val snapshot = capture(active = listOf("b", "a"))
        assertTrue(io { BrinkQueueSortStore.commit(context, snapshot, listOf("a", "b"), { true }) })
        assertEquals(original, io { BrinkPlaybackStore(context).snapshot() })
        assertEquals(1, io { BrinkQueueHistoryStore.list(context).entries.size })
    }
    @Test fun sameOrderDoesNotCreateUndoAndInvalidPermutationFails() {
        val snapshot = capture()
        assertTrue(io { BrinkQueueSortStore.commit(context, snapshot, snapshot.pending, { true }) })
        io {
            assertTrue(BrinkQueueHistoryStore.list(context).entries.isEmpty())
            assertThrows(IllegalArgumentException::class.java) { BrinkQueueSortStore.commit(context, snapshot, listOf("a", "a", "b"), { true }) }
            assertEquals(original, BrinkPlaybackStore(context).snapshot())
        }
    }
    @Test fun replacementInvalidatesCapturedSortBeforeReadingOrWriting() {
        val snapshot = capture()
        io { BrinkStorage.restore(context) { BrinkQueueHistoryStore.clearForReplacement(context) } }
        assertFalse(BrinkQueueSortStore.current(snapshot))
        io {
            assertThrows(IllegalStateException::class.java) { BrinkQueueSortStore.sorted(context, snapshot) }
            assertThrows(IllegalStateException::class.java) { BrinkQueueSortStore.commit(context, snapshot, snapshot.pending.reversed(), { true }) }
            assertEquals(original, BrinkPlaybackStore(context).snapshot())
        }
    }
    @Test fun largeQueueKeepsUnresolvedIdsBeyondFirstPreviewPage() {
        val ids = List(251) { "missing-$it" }
        io { BrinkPlaybackStore(context).save(PlaybackSnapshot(null, ids)) }
        val snapshot = capture()
        assertEquals(ids, io { BrinkQueueSortStore.sorted(context, snapshot) })
        assertTrue(io { BrinkQueueSortStore.commit(context, snapshot, ids.reversed(), { true }) })
        assertEquals(ids.reversed(), io { BrinkPlaybackStore(context).snapshot().queue })
    }
}
