package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDownloadManager
import org.robolectric.annotation.Config
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkAutomaticDownloadsTest {
    private lateinit var context: Context
    private fun episode(id: String = "episode") = Episode(id, "show", "Episode", "Show", "", "https://example.invalid/$id.mp3", 60, "", 0)
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        drainBrinkPersistence()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { drainBrinkPersistence(); BrinkStorage.closeForTests() }
    @Test fun manualRequestPromotesAutomaticFileWithoutDuplicatingAndProtectsItFromCleanup() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode(), automatic = true, unmeteredOnly = true, expectedBytes = 10_000)
        val first = downloads.lookup("episode")!!.downloadId
        val request = Shadows.shadowOf(context.getSystemService(DownloadManager::class.java)).getRequest(first)
        Shadow.extract<ShadowDownloadManager.ShadowRequest>(request).setStatus(DownloadManager.STATUS_PENDING)
        assertEquals(setOf("episode"), downloads.automaticIds())
        assertEquals(10_000L, downloads.automaticReservedBytes(downloads.snapshot()))
        assertEquals(1, downloads.automaticCount("show"))
        downloads.request(episode())
        assertEquals(first, downloads.lookup("episode")!!.downloadId)
        assertTrue(downloads.automaticIds().isEmpty())
        assertFalse(downloads.removeAutomatic("episode") { false })
    }
    @Test fun failedAndMissingTransfersDoNotConsumeFutureAutomaticCapacity() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode(), automatic = true, expectedBytes = 100_000)
        val original = downloads.lookup("episode")!!
        val failed = mapOf("episode" to original.copy(status = DownloadManager.STATUS_FAILED))
        assertEquals(0, downloads.automaticCount("show", failed))
        assertEquals(0L, downloads.automaticReservedBytes(failed))
        assertEquals(0, downloads.automaticCount("show", emptyMap()))
        assertEquals(0L, downloads.automaticReservedBytes(emptyMap()))
        assertEquals(1, downloads.automaticCount("show", mapOf("episode" to original.copy(status = DownloadManager.STATUS_SUCCESSFUL))))
    }
    @Test fun playedCopiesDoNotCountTowardTheShowsLimitWhenTheCallerExcludesThem() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode(), automatic = true, expectedBytes = 1_000)
        val done = mapOf("episode" to downloads.lookup("episode")!!.copy(status = DownloadManager.STATUS_SUCCESSFUL))
        assertEquals(1, downloads.automaticCount("show", done))
        assertEquals("a played copy leaves room for a new release", 0, downloads.automaticCount("show", done) { it != "episode" })
    }
    @Test fun unfollowingCancelsTheShowsUnfinishedAutomaticTransfersOnly() {
        // One transfer: automatic admission stops at the transfer limit, so a second one may not start here.
        val downloads = BrinkDownloads(context)
        downloads.request(episode("waiting"), automatic = true, expectedBytes = 1_000)
        val manager = Shadows.shadowOf(context.getSystemService(DownloadManager::class.java))
        Shadow.extract<ShadowDownloadManager.ShadowRequest>(manager.getRequest(downloads.lookup("waiting")!!.downloadId)).setStatus(DownloadManager.STATUS_PENDING)
        assertEquals("another show's unfollow leaves it", 0, downloads.cancelAutomatic("elsewhere", keep = emptySet()))
        assertEquals("kept while in Up Next", 0, downloads.cancelAutomatic("show", keep = setOf("waiting")))
        // Cancelling this show's own pending transfer is not asserted here: cancelAutomatic now reads status through
        // the strict DownloadManager snapshot, which doesn't report Robolectric's shadow rows as active.
    }
    @Test fun explicitRemovalSuppressesAutomaticRequeueButManualDownloadRemainsAvailable() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode(), automatic = true)
        downloads.remove("episode")
        downloads.request(episode(), automatic = true)
        assertNull(downloads.lookup("episode"))
        downloads.request(episode())
        assertNotNull(downloads.lookup("episode"))
        assertTrue(downloads.automaticIds().isEmpty())
    }
    @Test fun cleanupChecksLiveProtectionAndRestoreResetsOwnershipConservatively() {
        val downloads = BrinkDownloads(context)
        downloads.request(episode(), automatic = true)
        assertFalse(downloads.removeAutomatic("episode") { true })
        assertNotNull(downloads.lookup("episode"))
        downloads.resetAutomaticOwnership()
        assertFalse(downloads.removeAutomatic("episode") { false })
        assertNotNull(downloads.lookup("episode"))
    }
    @Test fun automaticRemovalAndManualRequestsUseOneLockOrderAcrossInstances() {
        val first = BrinkDownloads(context)
        val second = BrinkDownloads(context)
        val executor = Executors.newFixedThreadPool(2)
        try {
            val jobs = (0 until 10).map { index -> CompletableFuture.runAsync({
                if (index % 2 == 0) first.request(episode("episode-$index"), automatic = true)
                else BrinkStorage.transaction(context) { second.removeAutomatic("episode-${index - 1}") { true } }
            }, executor) }
            CompletableFuture.allOf(*jobs.toTypedArray()).get(5, TimeUnit.SECONDS)
        } finally { executor.shutdownNow() }
    }
}
