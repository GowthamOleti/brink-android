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
class BrinkPlayerMenuStoreTest {
    private lateinit var context: Context
    private val executor = Executors.newSingleThreadExecutor()
    private fun <T> io(block: () -> T): T = executor.submit(Callable(block)).get(10, TimeUnit.SECONDS)
    private val original = PlaybackSnapshot("current", listOf("next", "last"), 5000)
    private fun mutation(action: BrinkPlayerMenuAction = BrinkPlayerMenuAction.NextEpisode, pending: List<String> = original.queue) =
        BrinkPlayerMenuMutation(BrinkStorage.restoreEpoch(), action, "current", 7000, 60_000, 2000, pending)
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        context.filesDir.resolve("catalog-v2.json").delete()
        io {
            val episodes = listOf("current", "next", "last").map { Episode(it, "show", it, "Show", "", "https://example.com/$it.mp3", 60, "", 0) }
            BrinkRepository(context).saveShows(listOf(Show("show", "Show", "Publisher", "", "", 0, episodes)))
            BrinkPlaybackStore(context).save(original)
        }
    }
    @After fun cleanup() {
        executor.shutdown(); assertTrue(executor.awaitTermination(10, TimeUnit.SECONDS))
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @Test fun nextSavesPreviousResumeAndLoadsNextResumeWithoutCompletingPrevious() {
        io { BrinkProgress(context).record("next", 12_345, 0) }
        val result = io { BrinkPlayerMenuStore.commit(context, mutation(), null, { true }) }
        assertEquals(PlaybackSnapshot("next", listOf("last"), 12_345), result)
        BrinkStorage.closeForTests()
        io {
            assertEquals(result, BrinkPlaybackStore(context).snapshot())
            val progress = BrinkProgress(context).snapshot()
            assertFalse("current" in progress.completed)
            assertEquals(7000L, progress.resumes.getValue("current").positionMs)
            assertEquals(2000L, progress.totalMs)
        }
    }
    @Test fun markPlayedCompletesPreviousAndReplaysCompletedNextWithItsIntro() {
        io {
            BrinkProgress(context).record("next", 59_000, 0, completed = true)
            BrinkShowPreferencesStore(context).save("show", BrinkShowPreferences(skipIntroSeconds = 10))
        }
        val revision = io { BrinkProgress(context).revision() }
        val result = io { BrinkPlayerMenuStore.commit(context, mutation(BrinkPlayerMenuAction.MarkPlayed), null, { true }) }
        assertEquals(revision + 1, io { BrinkProgress(context).revision() }) // Compound complete/replay writes progress once.
        assertEquals(PlaybackSnapshot("next", listOf("last"), 10_000), result)
        io {
            val progress = BrinkProgress(context).snapshot()
            assertTrue("current" in progress.completed); assertTrue("next" in progress.completed) // Replays stay played.
            assertTrue("next" in BrinkProgress(context).replayingIds())
            assertEquals(60_000L, progress.resumes.getValue("current").positionMs)
        }
    }
    @Test fun finishingLastItemClearsSavedCurrentAndKeepsCompletionAcrossReopen() {
        val result = io { BrinkPlayerMenuStore.commit(context, mutation(BrinkPlayerMenuAction.MarkPlayed, emptyList()), null, { true }) }
        assertEquals(PlaybackSnapshot(), result)
        BrinkStorage.closeForTests()
        io { assertEquals(result, BrinkPlaybackStore(context).snapshot()); assertTrue("current" in BrinkProgress(context).snapshot().completed) }
    }
    @Test fun missingNextDoesNotCompleteOrAdvanceAnything() {
        io {
            assertThrows(IllegalArgumentException::class.java) { BrinkPlayerMenuStore.commit(context, mutation(BrinkPlayerMenuAction.MarkPlayed, listOf("missing")), null, { true }) }
            assertEquals(original, BrinkPlaybackStore(context).snapshot())
            assertTrue(BrinkProgress(context).snapshot().completed.isEmpty())
        }
    }
    @Test fun postWriteOwnershipRevocationRollsBackProgressReplayAndSnapshotTogether() {
        io { BrinkProgress(context).record("next", 59_000, 0, completed = true) }
        io {
            val progress = BrinkProgress(context).export().toString(); var calls = 0
            assertThrows(IllegalStateException::class.java) { BrinkPlayerMenuStore.commit(context, mutation(BrinkPlayerMenuAction.MarkPlayed), null, { ++calls == 1 }) }
            assertEquals(original, BrinkPlaybackStore(context).snapshot())
            assertEquals(progress, BrinkProgress(context).export().toString())
        }
    }
    @Test fun cancellationAfterWritesRollsBackAllChanges() {
        io {
            val before = BrinkProgress(context).export().toString(); var calls = 0
            assertThrows(CancellationException::class.java) { BrinkPlayerMenuStore.commit(context, mutation(), null, { true }) { if (++calls == 2) throw CancellationException() } }
            assertEquals(original, BrinkPlaybackStore(context).snapshot()); assertEquals(before, BrinkProgress(context).export().toString())
        }
    }
    @Test fun staleEpochAndInvalidQueueAreRejectedBeforeProgressChanges() {
        val old = mutation()
        io { BrinkStorage.restore(context) {} }
        io {
            assertThrows(IllegalStateException::class.java) { BrinkPlayerMenuStore.commit(context, old, null, { true }) }
            assertThrows(IllegalArgumentException::class.java) { BrinkPlayerMenuStore.commit(context, mutation(pending = listOf("next", "next")), null, { true }) }
            assertThrows(IllegalArgumentException::class.java) { BrinkPlayerMenuStore.commit(context, mutation(pending = emptyList()), null, { true }) }
            assertEquals(original, BrinkPlaybackStore(context).snapshot()); assertTrue(BrinkProgress(context).snapshot().history.isEmpty())
        }
    }
    @Test fun pendingIdsBeyondVisibleMetadataWindowArePreservedWithoutReadingTheirBodies() {
        val pending = listOf("next") + List(251) { "unresolved-$it" }
        val result = io { BrinkPlayerMenuStore.commit(context, mutation(pending = pending), null, { true }) }
        assertEquals(pending.drop(1), result.queue)
    }
    @Test fun requestWaitingBehindAWriterCannotCommitAfterItsOwnerIsRevoked() {
        val blocked = java.util.concurrent.CountDownLatch(1); val release = java.util.concurrent.CountDownLatch(1)
        val current = java.util.concurrent.atomic.AtomicBoolean(true)
        executor.execute { blocked.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        assertTrue(blocked.await(5, TimeUnit.SECONDS))
        val request = mutation(BrinkPlayerMenuAction.MarkPlayed)
        val future = executor.submit(Callable { BrinkPlayerMenuStore.commit(context, request, null, current::get) })
        current.set(false); release.countDown()
        assertThrows(java.util.concurrent.ExecutionException::class.java) { future.get(5, TimeUnit.SECONDS) }
        io { assertEquals(original, BrinkPlaybackStore(context).snapshot()); assertTrue(BrinkProgress(context).snapshot().completed.isEmpty()) }
    }

}
