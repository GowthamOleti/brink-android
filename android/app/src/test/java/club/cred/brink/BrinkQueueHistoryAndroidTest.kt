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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkQueueHistoryAndroidTest {
    private lateinit var context: Context
    private val executor = Executors.newSingleThreadExecutor()
    private fun <T> io(action: () -> T): T = executor.submit(Callable(action)).get(5, TimeUnit.SECONDS)
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.filesDir.resolve("catalog-v2.json").delete()
    }
    @After fun cleanup() {
        executor.shutdown(); assertTrue(executor.awaitTermination(5, TimeUnit.SECONDS))
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @Test fun actualDatabaseReopensWithEveryQueueIdAndDeviceLocalMetadata() {
        val ids = List(251) { "episode-$it" }
        val header = io { (BrinkQueueHistoryStore.capture(context, "Before replacing queue", ids, BrinkStorage.restoreEpoch()) as BrinkQueueHistoryCapture.Saved).header }
        BrinkStorage.closeForTests()
        val restored = io {
            val page = BrinkQueueHistoryStore.list(context)
            BrinkQueueHistoryStore.load(context, header.id, page.generation)
        }
        assertEquals(ids, restored!!.pendingIds)
        assertEquals(251, restored.header.count)
    }
    @Test fun replacementTransactionClearsHistoryAndRejectsPriorEpoch() {
        val epoch = BrinkStorage.restoreEpoch()
        io { BrinkQueueHistoryStore.capture(context, "Before clear", listOf("a", "b"), epoch) }
        val generation = io { BrinkQueueHistoryStore.list(context).generation }
        io { BrinkStorage.restore(context) { BrinkQueueHistoryStore.clearForReplacement(context) } }
        assertEquals(BrinkQueueHistoryCapture.Stale, io { BrinkQueueHistoryStore.capture(context, "Stale", listOf("b"), epoch) })
        assertFalse(io { BrinkQueueHistoryStore.isCurrent(context, generation, epoch) })
        assertTrue(io { BrinkQueueHistoryStore.list(context).entries.isEmpty() })
    }
    @Test fun corruptOptionalHistoryCannotPreventReplacementLibraryRestore() {
        io {
            BrinkStorage.write(context, "playback", "preserved session")
            BrinkStorage.write(context, "collections-v1/queue-history/root", "not json")
            BrinkStorage.restore(context) { BrinkQueueHistoryStore.clearForReplacement(context) }
            assertEquals("preserved session", BrinkStorage.read(context, "playback"))
            assertTrue(BrinkQueueHistoryStore.list(context).entries.isEmpty())
        }
    }
    @Test fun storageFailureInsideOuterTransactionRollsHistoryBackWithLibrary() {
        val epoch = BrinkStorage.restoreEpoch()
        io { BrinkQueueHistoryStore.capture(context, "Original", listOf("a"), epoch) }
        val before = io { BrinkQueueHistoryStore.list(context) }
        io {
            runCatching { BrinkStorage.transaction(context) {
                BrinkQueueHistoryStore.capture(context, "Uncommitted", listOf("b"), epoch)
                error("Library commit failed")
            } }
        }
        assertEquals(before, io { BrinkQueueHistoryStore.list(context) })
    }
    @Test fun mainThreadCannotReadOrWriteHistory() {
        assertThrows(IllegalStateException::class.java) { BrinkQueueHistoryStore.list(context) }
        assertEquals(BrinkQueueHistoryCapture.Failed, BrinkQueueHistoryStore.capture(context, "Not on main", listOf("a"), BrinkStorage.restoreEpoch()))
    }
}
