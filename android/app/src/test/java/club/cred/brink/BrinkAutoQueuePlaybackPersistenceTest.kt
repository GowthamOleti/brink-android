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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAutoQueuePlaybackPersistenceTest {
    private lateinit var context: Context
    private val ioExecutor = Executors.newSingleThreadExecutor()
    private val writerExecutor = Executors.newSingleThreadExecutor()
    private lateinit var writer: BrinkPlaybackPersistence
    private fun <T> io(action: () -> T): T = ioExecutor.submit(Callable(action)).get(10, TimeUnit.SECONDS)
    private fun episode(id: String, published: Long) = Episode(id, "show", "Episode $id", "Show", "", "https://example.com/$id.mp3", 600, "", 0, publishedAt = published)
    private fun offer(id: String, published: Long) = io {
        val state = BrinkAutoQueueStore.state(context)
        BrinkAutoQueueStore.baselineAndEnqueue(context, "show", listOf(episode(id, published)),
            BrinkAutoQueueEligibility(setOf("show"), emptySet(), emptySet(), setOf(id)),
            BrinkStorage.restoreEpoch(), state.generation, state.rulesRevision, 1000)
    }
    private fun receipt() = io { BrinkAutoQueueStore.readBatch(context).let { PlaybackAutoQueueReceipt(it.generation, BrinkStorage.restoreEpoch(), it.commands.map { command -> command.token }) } }
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads", BrinkAutoQueueStore.EVENTS_FAMILY, BrinkAutoQueueStore.RULES_FAMILY).forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.filesDir.resolve("catalog-v2.json").delete()
        io {
            BrinkRepository(context).saveShows(listOf(Show("show", "Show", "Publisher", "", "", 0,
                listOf(episode("A", 100), episode("B", 200), episode("C", 300)))))
            check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("show")).commit())
            BrinkPlaybackStore(context).save(PlaybackSnapshot("A", emptyList(), 111))
            BrinkAutoQueueStore.setMode(context, "show", BrinkAutoQueueMode.Next, BrinkStorage.restoreEpoch())
            val state = BrinkAutoQueueStore.state(context)
            BrinkAutoQueueStore.baselineAndEnqueue(context, "show", listOf(episode("A", 100)),
                BrinkAutoQueueEligibility(setOf("show"), emptySet(), emptySet(), setOf("A")),
                BrinkStorage.restoreEpoch(), state.generation, state.rulesRevision, 1000)
        }
        writer = BrinkPlaybackPersistence(context, writerExecutor)
    }
    @After fun cleanup() {
        writerExecutor.shutdown(); ioExecutor.shutdown()
        assertTrue(writerExecutor.awaitTermination(10, TimeUnit.SECONDS)); assertTrue(ioExecutor.awaitTermination(10, TimeUnit.SECONDS))
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @Test fun checkpointAcknowledgesOnlyTokensCapturedWithItsSnapshot() {
        offer("B", 200); val captured = receipt(); offer("C", 300)
        assertTrue(writer.checkpoint(BrinkStorage.restoreEpoch(), null, PlaybackSnapshot("A", listOf("B"), 123), captured).get(5, TimeUnit.SECONDS))
        assertEquals(listOf("B"), io { BrinkPlaybackStore(context).snapshot().queue })
        assertEquals(listOf("C"), io { BrinkAutoQueueStore.readBatch(context).commands.map { it.episodeId } })
    }
    @Test fun queuedCheckpointCopiesMutableCallerCollectionsBeforeWriterRuns() {
        offer("B", 200); val tokenB = receipt(); offer("C", 300)
        val blocked = CountDownLatch(1); val release = CountDownLatch(1)
        writerExecutor.execute { blocked.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        assertTrue(blocked.await(5, TimeUnit.SECONDS))
        val ids = mutableListOf("B"); val tokens = tokenB.tokens.toMutableList()
        val future = writer.checkpoint(BrinkStorage.restoreEpoch(), null, PlaybackSnapshot("A", ids, 123), tokenB.copy(tokens = tokens))
        ids += "C"; tokens += receipt().tokens.last(); release.countDown()
        assertTrue(future.get(5, TimeUnit.SECONDS))
        assertEquals(listOf("B"), io { BrinkPlaybackStore(context).snapshot().queue })
        assertEquals(listOf("C"), io { BrinkAutoQueueStore.readBatch(context).commands.map { it.episodeId } })
    }
    @Test fun snapshotFailureRollsBackProgressAndDoesNotAcknowledgeMailbox() {
        offer("B", 200); val receipt = receipt()
        val progress = io { BrinkProgress(context).export().toString() }
        val future = writer.checkpoint(BrinkStorage.restoreEpoch(), PlaybackProgressUpdate("A", 500, 200), PlaybackSnapshot("A", listOf("B", "B"), 500), receipt)
        assertThrows(ExecutionException::class.java) { future.get(5, TimeUnit.SECONDS) }
        assertEquals(progress, io { BrinkProgress(context).export().toString() })
        assertEquals(emptyList<String>(), io { BrinkPlaybackStore(context).snapshot().queue })
        assertEquals(listOf("B"), io { BrinkAutoQueueStore.readBatch(context).commands.map { it.episodeId } })
    }
    @Test fun generationRevocationRejectsEntireCheckpointBeforeProgressMutation() {
        offer("B", 200); val captured = receipt()
        val progress = io { BrinkProgress(context).export().toString() }
        io { BrinkAutoQueueStore.clearForReplacement(context) }
        assertFalse(writer.checkpoint(BrinkStorage.restoreEpoch(), PlaybackProgressUpdate("A", 500, 200), PlaybackSnapshot("A", listOf("B"), 500), captured).get(5, TimeUnit.SECONDS))
        assertEquals(progress, io { BrinkProgress(context).export().toString() })
        assertEquals(emptyList<String>(), io { BrinkPlaybackStore(context).snapshot().queue })
    }
    @Test fun automaticAdvanceAcknowledgesWithMatchingNextQueueAndCompletion() {
        offer("B", 200); offer("C", 300); val captured = receipt()
        io { BrinkProgress(context).record("B", 789, 0) }
        val next = PlaybackSnapshot("B", listOf("C"), writer.committedPosition("B"))
        assertTrue(writer.advance(BrinkStorage.restoreEpoch(), "A", 600_000, 1000, next, captured).get(5, TimeUnit.SECONDS))
        val saved = io { BrinkPlaybackStore(context).snapshot() }
        assertEquals(PlaybackSnapshot("B", listOf("C"), 789), saved)
        assertTrue(io { "A" in BrinkProgress(context).snapshot().completed })
        assertTrue(io { BrinkAutoQueueStore.readBatch(context).commands.isEmpty() })
    }
    @Test fun defaultRestorePlanIsReadOnlyWhileStartupDrainKeepsLargeQueueDetached() {
        io {
            BrinkPlaybackStore(context).save(PlaybackSnapshot(null, List(151) { "manual-$it" }))
            BrinkAutoQueueStore.setLimit(context, 500, BrinkStorage.restoreEpoch())
        }
        offer("B", 200)
        assertNull(writer.restorePlan().get(5, TimeUnit.SECONDS))
        assertEquals(listOf("B"), io { BrinkAutoQueueStore.readBatch(context).commands.map { it.episodeId } })
        assertNull(writer.restorePlan(drainAutoQueue = true).get(5, TimeUnit.SECONDS))
        val saved = io { BrinkPlaybackStore(context).snapshot() }
        assertNull(saved.currentId); assertEquals(0L, saved.positionMs)
        assertEquals(listOf("B") + List(151) { "manual-$it" }, saved.queue)
        assertTrue(io { BrinkAutoQueueStore.readBatch(context).commands.isEmpty() })
    }
    @Test fun coldOwnershipRevocationAfterWritesRollsBackSnapshotAndAcknowledgement() {
        io { BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf("manual"))) }
        offer("B", 200); val before = io { BrinkAutoQueueStore.readBatch(context) }
        val revision = BrinkStorage.playbackRevision().playback; val checks = AtomicInteger()
        assertNull(writer.drainAutoQueueCold(BrinkStorage.restoreEpoch(), revision) { checks.incrementAndGet() == 1 }.get(5, TimeUnit.SECONDS))
        assertEquals(listOf("manual"), io { BrinkPlaybackStore(context).snapshot().queue })
        assertEquals(before, io { BrinkAutoQueueStore.readBatch(context) })
    }
    @Test fun startupDrainAlsoRollsBackWhenItsOwnerChangesDuringTheTransaction() {
        io { BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf("manual"))) }
        offer("B", 200); val before = io { BrinkAutoQueueStore.readBatch(context) }; val checks = AtomicInteger()
        assertNull(writer.restorePlan(drainAutoQueue = true) { checks.incrementAndGet() == 1 }.get(5, TimeUnit.SECONDS))
        assertEquals(listOf("manual"), io { BrinkPlaybackStore(context).snapshot().queue })
        assertEquals(before, io { BrinkAutoQueueStore.readBatch(context) })
    }
    @Test fun staleDetachedRevisionCannotOverwriteANewerManualQueueEdit() {
        io { BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf("manual"))) }
        offer("B", 200); val revision = BrinkStorage.playbackRevision().playback
        io { BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf("latest"))) }
        assertNull(writer.drainAutoQueueCold(BrinkStorage.restoreEpoch(), revision) { true }.get(5, TimeUnit.SECONDS))
        assertEquals(listOf("latest"), io { BrinkPlaybackStore(context).snapshot().queue })
        assertEquals(listOf("B"), io { BrinkAutoQueueStore.readBatch(context).commands.map { it.episodeId } })
    }
    @Test fun explicitPlayerActionAtomicallyAdvancesAndAcknowledgesOnlyItsCapturedQueueTokens() {
        offer("B", 200); val captured = receipt(); offer("C", 300)
        val next = io { BrinkPlayerMenuStore.commit(context,
            BrinkPlayerMenuMutation(BrinkStorage.restoreEpoch(), BrinkPlayerMenuAction.MarkPlayed, "A", 1000, 600_000, 200, listOf("B")),
            captured, { true }) }
        assertEquals(PlaybackSnapshot("B", emptyList(), 0), next)
        io {
            assertEquals(next, BrinkPlaybackStore(context).snapshot())
            assertTrue("A" in BrinkProgress(context).snapshot().completed)
            assertEquals(listOf("C"), BrinkAutoQueueStore.readBatch(context).commands.map { it.episodeId })
        }
    }
    @Test fun explicitPlayerActionOwnerRevocationRollsBackMailboxAndCompletionTogether() {
        offer("B", 200); val captured = receipt()
        io {
            val before = BrinkAutoQueueStore.readBatch(context); val saved = BrinkPlaybackStore(context).snapshot()
            var calls = 0
            assertThrows(IllegalStateException::class.java) { BrinkPlayerMenuStore.commit(context,
                BrinkPlayerMenuMutation(BrinkStorage.restoreEpoch(), BrinkPlayerMenuAction.MarkPlayed, "A", 1000, 600_000, 200, listOf("B")),
                captured, { ++calls == 1 }) }
            assertEquals(before, BrinkAutoQueueStore.readBatch(context)); assertEquals(saved, BrinkPlaybackStore(context).snapshot())
            assertFalse("A" in BrinkProgress(context).snapshot().completed)
        }
    }
    @Test fun explicitPlayerActionCannotAcceptAReceiptFromADifferentRestoreEpoch() {
        offer("B", 200); val captured = receipt()
        io {
            assertThrows(IllegalArgumentException::class.java) { BrinkPlayerMenuStore.commit(context,
                BrinkPlayerMenuMutation(BrinkStorage.restoreEpoch(), BrinkPlayerMenuAction.NextEpisode, "A", 1000, 600_000, 0, listOf("B")),
                captured.copy(restoreEpoch = captured.restoreEpoch + 1), { true }) }
            assertEquals(listOf("B"), BrinkAutoQueueStore.readBatch(context).commands.map { it.episodeId })
            assertEquals("A", BrinkPlaybackStore(context).snapshot().currentId)
        }
    }

}
