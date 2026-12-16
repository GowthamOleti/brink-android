package club.cred.brink

import android.app.Application
import android.content.Context
import club.cred.brink.wear.protocol.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkWearSyncTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        val episode = Episode("episode", "show", "Title", "Show", "", "https://example.invalid/audio", 60, "", R.drawable.vergecast)
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", R.drawable.vergecast, listOf(episode))))
    }
    @After fun teardown() { BrinkStorage.closeForTests() }
    private fun exchange(change: BrinkPeerChange, busy: Set<String> = emptySet()) =
        BrinkWearSyncStore.exchange(context, "paired-phone-node", BrinkPeerRequest.Sync(listOf(change)), busy).entries.single()
    private fun clean() = BrinkPeerChange("episode", "replica-1", 0, 0, false, 0, 0)
    private fun baseline() = exchange(clean()).stamp!!
    private fun dirty(base: BrinkPeerStamp, sequence: Long = 1, listened: Long = 1000, acknowledged: Long = 0) =
        clean().copy(sequence = sequence, positionMs = 10000, listenedMs = listened, baseListenedMs = acknowledged, base = base, dirty = true)

    @Test fun replaySendsAResumePointEvenWhileTheLocalPlayedBadgeRemains() {
        val progress = BrinkProgress(context)
        progress.record("episode", 60000, 500, completed = true)
        assertTrue(baseline().completed)
        progress.replay("episode")
        progress.record("episode", 12000, 500)
        assertTrue("episode" in progress.completedIds())
        val stamp = baseline()
        assertFalse(stamp.completed)
        assertEquals(12000L, stamp.positionMs)
        var resume: Long? = null
        progress.forEachLinkedResume { entry, completed ->
            assertFalse(completed)
            resume = entry.positionMs
        }
        assertEquals(12000L, resume)
    }

    @Test fun pairedHandoffPersistsWithTheTailAndRetriesCannotUndoASubsequentSeek() {
        val store = BrinkPlaybackStore(context)
        val initial = PlaybackSnapshot("episode", listOf("pending"), 2500)
        store.save(initial)
        val request = dirty(baseline())
        assertEquals(BrinkPeerStatus.Busy, exchange(request, setOf("episode")).status)
        assertEquals(initial, store.snapshot())
        assertEquals(BrinkPeerStatus.Ok, exchange(request).status)
        assertEquals(initial.copy(positionMs = 10000), store.snapshot())
        store.savePosition("episode", 3000)
        exchange(request)
        assertEquals(initial.copy(positionMs = 3000), store.snapshot())
    }

    @Test fun acknowledgedAndReplayedWritesCountListeningExactlyOnce() {
        val request = dirty(baseline())
        assertEquals(BrinkPeerStatus.Ok, exchange(request).status)
        assertEquals(1000L, BrinkProgress(context).snapshot().totalMs)
        assertEquals(BrinkPeerStatus.Ok, exchange(request).status)
        assertEquals(1000L, BrinkProgress(context).snapshot().totalMs)
        val newer = request.copy(sequence = 2, positionMs = 12000, listenedMs = 2000, baseListenedMs = 1000)
        assertEquals(BrinkPeerStatus.Ok, exchange(newer).status)
        exchange(request)
        assertEquals(2000L, BrinkProgress(context).snapshot().totalMs)
        assertEquals(12000L, BrinkProgress(context).snapshot().resumes.getValue("episode").positionMs)
    }

    @Test fun aLostAcknowledgementStillDeduplicatesTheCumulativeCounter() {
        val first = dirty(baseline())
        exchange(first)
        exchange(first.copy(sequence = 2, positionMs = 20000, listenedMs = 2200))
        assertEquals(2200L, BrinkProgress(context).snapshot().totalMs)
    }

    @Test fun activePhoneDefersWritesAndMissingEpisodesStayMissing() {
        val request = dirty(baseline())
        assertEquals(BrinkPeerStatus.Busy, exchange(request, setOf("episode")).status)
        assertEquals(0L, BrinkProgress(context).snapshot().totalMs)
        assertEquals(BrinkPeerStatus.Missing, exchange(request.copy(id = "removed")).status)
        assertTrue(BrinkProgress(context).snapshot().history.isEmpty())
        assertEquals(BrinkPeerStatus.Ok, exchange(request).status)
    }

    @Test fun aChangedLibraryGenerationRequiresAnExplicitChoice() {
        val request = dirty(baseline())
        BrinkStorage.write(context, "wear-peer-generation", "after-restore")
        assertEquals(BrinkPeerStatus.Conflict, exchange(request).status)
        assertEquals(0L, BrinkProgress(context).snapshot().totalMs)
        assertEquals(BrinkPeerStatus.Ok, exchange(request.copy(force = true)).status)
    }

    @Test fun ownershipFenceFailureRollsBackProgressAndReplayLedgerTogether() {
        val request = dirty(baseline())
        var checks = 0
        assertThrows(IllegalStateException::class.java) {
            BrinkWearSyncStore.exchange(context, "paired-phone-node", BrinkPeerRequest.Sync(listOf(request)), emptySet()) {
                if (++checks == 3) error("Restore started before commit")
            }
        }
        assertEquals(0L, BrinkProgress(context).snapshot().totalMs)
        assertTrue(BrinkProgress(context).snapshot().history.isEmpty())
        assertEquals(BrinkPeerStatus.Ok, exchange(request).status)
        assertEquals(1000L, BrinkProgress(context).snapshot().totalMs)
    }

    @Test fun completionAndRewindWithoutListeningDoNotFabricateHistory() {
        val request = dirty(baseline(), listened = 0).copy(completed = true, positionMs = 0)
        val completed = exchange(request)
        assertTrue(completed.stamp!!.completed)
        assertTrue(BrinkProgress(context).snapshot().history.isEmpty())
        exchange(request.copy(sequence = 2, base = completed.stamp, completed = false, positionMs = 5000))
        val snapshot = BrinkProgress(context).snapshot()
        assertFalse("episode" in snapshot.completed)
        assertEquals(5000L, snapshot.resumes.getValue("episode").positionMs)
        assertEquals(0L, snapshot.totalMs)
        assertTrue(snapshot.history.isEmpty())
    }

    @Test fun pairedCheckpointsPersistRowsWithoutCopyingThePortableProgressDocument() {
        val request = dirty(baseline()).copy(completed = true)
        val prefs = BrinkStorage.preferences(context, "brink-progress")
        val before = prefs.getString("resumes", null)
        exchange(request)
        assertEquals(before, prefs.getString("resumes", null))
        BrinkStorage.closeForTests(); BrinkProgress.clearMemory()
        val reopened = BrinkProgress(context).snapshot()
        assertEquals(1000L, reopened.totalMs)
        assertEquals(10000L, reopened.resumes.getValue("episode").positionMs)
        assertTrue("episode" in reopened.completed)
    }

    @Test fun oldReplicasRemainReplayProtectedAfterManyOtherWatchCopies() {
        val original = dirty(baseline())
        exchange(original)
        repeat(40) { index ->
            val replica = "replacement-$index"
            val base = exchange(clean().copy(replica = replica)).stamp!!
            exchange(dirty(base).copy(replica = replica))
        }
        assertEquals(41000L, BrinkProgress(context).snapshot().totalMs)
        BrinkStorage.closeForTests()
        exchange(original)
        assertEquals(41000L, BrinkProgress(context).snapshot().totalMs)
    }

    @Test fun thePrototypeLedgerMigratesWithoutRecountingAcceptedListening() {
        val request = dirty(baseline())
        BrinkProgress(context).record("episode", request.positionMs, request.listenedMs)
        val key = BrinkWearSyncStore.hash("paired-phone-node\n${request.replica}\n${request.id}")
        val legacy = org.json.JSONObject().put(key, org.json.JSONObject().put("sequence", 1).put("listened", 1000).put("at", 1))
        BrinkStorage.write(context, "wear-peer-ledger", legacy.toString())
        exchange(request)
        assertEquals(1000L, BrinkProgress(context).snapshot().totalMs)
        assertEquals("{}", BrinkStorage.read(context, "wear-peer-ledger"))
        BrinkStorage.closeForTests()
        exchange(request)
        assertEquals(1000L, BrinkProgress(context).snapshot().totalMs)
    }

    @Test fun aSystemRestoredDatabaseCannotReuseTheOldInstallationBaseline() {
        val request = dirty(baseline())
        assertTrue(java.io.File(context.noBackupFilesDir, "wear-peer-installation").delete())
        BrinkStorage.closeForTests()
        assertEquals(BrinkPeerStatus.Conflict, exchange(request).status)
        assertEquals(0L, BrinkProgress(context).snapshot().totalMs)
    }
}
