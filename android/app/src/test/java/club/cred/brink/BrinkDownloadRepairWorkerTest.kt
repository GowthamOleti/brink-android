package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import androidx.work.ListenableWorker
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowDownloadManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    shadows = [BrinkDownloadRepairWorkerTest.EmptyDownloads::class])
class BrinkDownloadRepairWorkerTest {
    private lateinit var context: Context
    private lateinit var initial: BrinkDownloadRepairState
    private val root = "collections-v1/download-repair/session"
    private fun episode(id: String) = Episode(id, "show", id, "Show", "", "https://example.com/$id.mp3", 60, "", 0)
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db"); BrinkStorage.restoring = false
        listOf("brink-native", "brink-downloads", "brink-progress", "brink-extras").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        BrinkDownloads(context)
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "", "", "", 0, listOf(episode("older"), episode("other")))))
        initial = BrinkDownloadRepairState(UUID.randomUUID().toString(), BrinkDownloadRepair.source(context))
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).edit().putString("repair.session", initial.id).commit()
        BrinkStorage.write(context, root, BrinkDownloadRepair.encode(initial).toString())
        EmptyDownloads.onQuery = null; EmptyDownloads.queries = 0
    }
    @After fun cleanup() {
        EmptyDownloads.onQuery = null
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkStorage.closeForTests()
    }
    @Test fun realWorkerRestoresReceiptAndCommitsOneDurableCompletedSummary() = runBlocking {
        val owner = initial.source.owner
        val file = requireNotNull(BrinkDownloadCopyStore.expectedFile(context, "older"))
        file.parentFile!!.mkdirs(); file.writeBytes(ByteArray(100))
        try {
            assertNotNull(BrinkDownloadCopyStore.recordCompleted(context, "older", 7,
                requireNotNull(BrinkDownloadCopyStore.evidence(context, "older")), owner))
            assertEquals(ListenableWorker.Result.success(), BrinkDownloadRepair.run(context, initial.id))
            val summary = requireNotNull(BrinkDownloadRepair.state(context))
            assertEquals(BrinkDownloadRepairStatus.Completed, summary.status)
            assertEquals(2, summary.offset); assertEquals(1, summary.counts.repaired)
            assertTrue(BrinkDownloads(context).lookup("older")!!.recoveredFile)
            assertTrue(file.isFile)
            val queries = EmptyDownloads.queries
            assertEquals(ListenableWorker.Result.success(), BrinkDownloadRepair.run(context, initial.id))
            assertEquals(summary, BrinkDownloadRepair.state(context)); assertEquals(queries, EmptyDownloads.queries)
        } finally { file.delete() }
    }
    @Test fun publicationChangeDuringInventoryInvalidatesInsteadOfLeavingAStuckRunningSession() = runBlocking {
        EmptyDownloads.onQuery = {
            BrinkCatalogStore.save(context, listOf(Show("show", "Changed", "", "", "", 0, listOf(episode("new")))))
        }
        assertEquals(ListenableWorker.Result.success(), BrinkDownloadRepair.run(context, initial.id))
        assertEquals(BrinkDownloadRepairStatus.Invalidated, BrinkDownloadRepair.state(context)?.status)
        assertEquals(0, BrinkDownloadRepair.state(context)?.offset)
    }
    @Test fun systemCancellationWhileWriterIsQueuedPreservesResumableCursor() = runBlocking {
        val writerBlocked = CountDownLatch(1); val queued = CountDownLatch(1); val release = CountDownLatch(1)
        EmptyDownloads.onQuery = {
            BrinkPersistenceExecutor.submit { writerBlocked.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
        }
        val work = async(Dispatchers.Default) { BrinkDownloadRepair.run(context, initial.id) { queued.countDown() } }
        try {
            assertTrue(writerBlocked.await(5, TimeUnit.SECONDS))
            assertTrue(queued.await(5, TimeUnit.SECONDS))
            work.cancel(); release.countDown(); work.join()
            BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
            assertEquals(initial, BrinkDownloadRepair.state(context))
        } finally { release.countDown(); work.cancelAndJoin() }
    }
    @Implements(DownloadManager::class)
    class EmptyDownloads : ShadowDownloadManager() {
        companion object { var onQuery: (() -> Unit)? = null; var queries = 0 }
        @Implementation override fun query(query: DownloadManager.Query): Cursor {
            queries++
            val callback = onQuery; onQuery = null; callback?.invoke()
            return MatrixCursor(arrayOf(DownloadManager.COLUMN_ID, DownloadManager.COLUMN_STATUS,
                DownloadManager.COLUMN_LOCAL_URI, DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR,
                DownloadManager.COLUMN_TOTAL_SIZE_BYTES, DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP,
                DownloadManager.COLUMN_URI, DownloadManager.COLUMN_REASON))
        }
    }
}
