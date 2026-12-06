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
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDownloadRepairStateTest {
    private lateinit var context: Context
    private lateinit var initial: BrinkDownloadRepairState
    private val root = "collections-v1/download-repair/session"
    private val effect = "collections-v1/repair-test-effect"
    private val count = 161
    private fun episode(index: Int) = Episode("episode-$index", "show", "Episode $index", "Show", "",
        "https://example.com/$index.mp3", 600, "", 0)
    private fun shows(size: Int) = listOf(Show("show", "Show", "Publisher", "", "", 0, (1..size).map(::episode)))
    private fun nativeNonce(value: String) = check(context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE)
        .edit().putString("repair.session", value).commit())
    private fun raw() = BrinkDownloadRepair.decode(JSONObject(requireNotNull(BrinkStorage.read(context, root))))
    private fun save(state: BrinkDownloadRepairState) = BrinkStorage.write(context, root, BrinkDownloadRepair.encode(state).toString())
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        drainBrinkPersistence()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.filesDir.resolve("catalog-v2.json").delete()
        BrinkDownloads(context)
        BrinkRepository(context).saveShows(shows(count))
        initial = BrinkDownloadRepairState("repair-session", BrinkDownloadRepair.source(context))
        nativeNonce(initial.id); save(initial)
    }
    @After fun cleanup() {
        drainBrinkPersistence(); BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @Test fun all161RowsResumeIn32RowPagesAcrossProcessStorageReopens() {
        val visited = linkedSetOf<String>()
        var pages = 0
        var state = initial
        while (state.status == BrinkDownloadRepairStatus.Running) {
            val beforeSource = BrinkDownloadRepair.source(context)
            val page = BrinkCatalogStore.previewPage(context, state.offset, 32)
            assertTrue(page.episodes.size in 1..32)
            assertTrue(page.episodes.none { it.detailsLoaded })
            assertTrue(page.episodes.all { visited.add(it.id) })
            state = requireNotNull(BrinkDownloadRepair.commitBatch(context, state, BrinkStorage.restoreEpoch(),
                page.nextOffset, page.total, {}) {
                BrinkStorage.write(context, effect, page.nextOffset.toString())
                BrinkDownloadRepairCounts(repaired = page.episodes.size)
            })
            pages++
            // Real SQLite close/reopen resets memory revisions, but keeps source and cursor.
            BrinkStorage.closeForTests()
            assertEquals(beforeSource, BrinkDownloadRepair.source(context))
            assertEquals(state, BrinkDownloadRepair.state(context))
            assertEquals(state.offset.toString(), BrinkStorage.read(context, effect))
        }
        assertEquals(6, pages); assertEquals(count, visited.size)
        assertEquals(count, state.offset); assertEquals(count, state.total)
        assertEquals(count, state.counts.repaired)
        assertEquals(BrinkDownloadRepairStatus.Completed, state.status)
    }
    @Test fun cancellationAfterWritesRollsBackEffectsCursorAndCounts() {
        val checks = AtomicInteger()
        assertThrows(CancellationException::class.java) {
            BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count,
                { if (checks.incrementAndGet() == 2) throw CancellationException("Stopped") }) {
                BrinkStorage.write(context, effect, "must-rollback")
                BrinkDownloadRepairCounts(repaired = 32)
            }
        }
        assertNull(BrinkStorage.read(context, effect)); assertEquals(initial, raw())
        BrinkStorage.closeForTests()
        assertEquals(initial, BrinkDownloadRepair.state(context))
    }
    @Test fun nativeCancellationAfterWritesSurvivesSqlRollbackAndRejectsRetry() {
        assertThrows(IllegalStateException::class.java) {
            BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
                BrinkStorage.write(context, effect, "must-rollback")
                nativeNonce("cancel-tombstone")
                BrinkDownloadRepairCounts(repaired = 32)
            }
        }
        assertNull(BrinkStorage.read(context, effect)); assertEquals(initial, raw())
        assertEquals(BrinkDownloadRepairStatus.Invalidated, BrinkDownloadRepair.state(context)?.status)
        assertNull(BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
            error("Cancelled session must not apply")
        })
    }
    @Test fun staleCapturedCursorCannotReapplyAnAlreadyCommittedBatch() {
        val calls = AtomicInteger()
        val advanced = requireNotNull(BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
            calls.incrementAndGet(); BrinkDownloadRepairCounts(available = 32)
        })
        assertNull(BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
            calls.incrementAndGet(); error("Old cursor must not apply")
        })
        assertEquals(1, calls.get()); assertEquals(advanced, raw())
    }
    @Test fun changedCatalogPublicationRejectsOldCursorBeforeAnyRepairWrites() {
        BrinkRepository(context).saveShows(shows(count + 1))
        assertNotEquals(initial.source, BrinkDownloadRepair.source(context))
        assertNull(BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
            error("A shifted ordinal cursor must never apply")
        })
        assertEquals(initial, raw())
    }
    @Test fun sourceRevocationInsideBatchRollsBackBothPublicationAndEffects() {
        assertThrows(IllegalStateException::class.java) {
            BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
                val catalog = JSONObject(requireNotNull(BrinkStorage.read(context, "catalog-v3/root")))
                BrinkStorage.write(context, "catalog-v3/root", catalog.put("generation", "replacement-source").toString())
                BrinkStorage.write(context, effect, "must-rollback")
                BrinkDownloadRepairCounts(repaired = 32)
            }
        }
        assertEquals(initial.source, BrinkDownloadRepair.source(context))
        assertNull(BrinkStorage.read(context, effect)); assertEquals(initial, raw())
    }
    @Test fun nativeTombstonePreventsSqlRecoveryFromResurrectingRunningSession() {
        BrinkStorage.saveRecoveryPoint(context)
        nativeNonce("replacement-tombstone")
        save(initial.copy(status = BrinkDownloadRepairStatus.Cancelled))
        BrinkStorage.recoverPreviousLibrary(context)
        assertEquals(BrinkDownloadRepairStatus.Running, raw().status)
        assertEquals(BrinkDownloadRepairStatus.Invalidated, BrinkDownloadRepair.state(context)?.status)
        BrinkStorage.closeForTests() // Even after the in-memory restore epoch resets.
        assertEquals(BrinkDownloadRepairStatus.Invalidated, BrinkDownloadRepair.state(context)?.status)
        assertNull(BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
            error("Recovered session must not apply")
        })
    }
    @Test fun oldRestoreEpochRejectsBatchEvenWhenSourceAndNonceStillMatch() {
        val epoch = BrinkStorage.restoreEpoch()
        BrinkStorage.restoring = true; BrinkStorage.restoring = false
        assertNull(BrinkDownloadRepair.commitBatch(context, initial, epoch, 32, count, {}) {
            error("Pre-restore worker must not apply")
        })
        assertEquals(initial, raw())
    }
    @Test fun replacementInstallationRejectsOldSession() {
        check(context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit()
            .putString("installation", "another-installation").commit())
        assertNull(BrinkDownloadRepair.commitBatch(context, initial, BrinkStorage.restoreEpoch(), 32, count, {}) {
            error("Foreign installation must not apply")
        })
    }
    @Test fun countOverflowRollsBackBatchInsteadOfPublishingCorruptProgress() {
        val saturated = initial.copy(counts = BrinkDownloadRepairCounts(repaired = Int.MAX_VALUE))
        save(saturated)
        assertThrows(ArithmeticException::class.java) {
            BrinkDownloadRepair.commitBatch(context, saturated, BrinkStorage.restoreEpoch(), 32, count, {}) {
                BrinkStorage.write(context, effect, "must-rollback")
                BrinkDownloadRepairCounts(repaired = 1)
            }
        }
        assertEquals(saturated, raw()); assertNull(BrinkStorage.read(context, effect))
    }
    @Test fun codecRejectsCoercedFractionalNegativeAndOverflowingCounts() {
        for (key in listOf("offset", "total", "repaired", "available", "missing", "unverified", "skipped")) {
            for (bad in listOf<Any>("0", 0.5, -1, 2147483648L, true)) {
                val encoded = BrinkDownloadRepair.encode(initial).put(key, bad)
                assertThrows("$key=$bad", RuntimeException::class.java) { BrinkDownloadRepair.decode(encoded) }
            }
        }
        assertThrows(RuntimeException::class.java) { BrinkDownloadRepair.decode(BrinkDownloadRepair.encode(initial).put("version", "1")) }
        assertThrows(RuntimeException::class.java) { BrinkDownloadRepair.decode(BrinkDownloadRepair.encode(initial).put("offset", 1)) }
        assertThrows(RuntimeException::class.java) { BrinkDownloadRepair.decode(BrinkDownloadRepair.encode(initial).put("status", "Unknown")) }
    }
    @Test fun terminalSessionCannotApplyAnotherBatch() {
        val complete = initial.copy(status = BrinkDownloadRepairStatus.Completed, offset = count, total = count)
        save(complete)
        assertNull(BrinkDownloadRepair.commitBatch(context, complete, BrinkStorage.restoreEpoch(), count, count, {}) {
            error("Completed session must not apply")
        })
        assertEquals(complete, raw())
    }
}
