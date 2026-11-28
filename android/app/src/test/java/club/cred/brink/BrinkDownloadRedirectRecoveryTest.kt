package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import android.content.Context
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowDownloadManager
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE,
    shadows = [BrinkDownloadManagementTest.ReportedDownloadReasons::class])
class BrinkDownloadRedirectRecoveryTest {
    private lateinit var context: Context
    private fun episode(id: String) = Episode(id, "show", id, "Show", "", "https://dts.podtrac.com/redirect.mp3/$id.mp3", 60, "", 0)

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        // Download scheduling uses a process-wide executor that survives between Robolectric tests.
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-downloads").forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
        BrinkDownloadPlaybackProtection.update(emptySet())
    }
    @After fun teardown() {
        BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS)
        BrinkDownloadPlaybackProtection.update(emptySet())
        BrinkStorage.closeForTests()
    }

    private fun failWithTooManyRedirects(downloads: BrinkDownloads, id: String): Long {
        val row = downloads.lookup(id)!!
        val request = Shadows.shadowOf(context.getSystemService(DownloadManager::class.java)).getRequest(row.downloadId)
        Shadow.extract<ShadowDownloadManager.ShadowRequest>(request).setStatus(DownloadManager.STATUS_FAILED)
        return row.downloadId
    }

    private fun requested(downloads: BrinkDownloads, id: String): BrinkDownloads {
        // Real DownloadManager IDs are positive. The shadow allocates 0 for its first row.
        downloads.request(episode("seed")); downloads.remove("seed")
        downloads.request(episode(id))
        return downloads
    }

    @Test fun aChainLongerThanTheDownloadManagerAllowsStillShowsAsDownloading() {
        val downloads = requested(BrinkDownloads(context), "daily")
        val first = failWithTooManyRedirects(downloads, "daily")
        // The listener sees a download in progress while the redirect worker resolves the chain...
        assertEquals(DownloadManager.STATUS_RUNNING, downloads.snapshot().getValue("daily").status)
        // ...while the worker itself still sees the platform failure it has to recover.
        assertNotNull(downloads.redirectPlan(first))
    }

    @Test fun aRecoveryThatGivesUpIsARealFailure() {
        val downloads = requested(BrinkDownloads(context), "toast")
        val first = failWithTooManyRedirects(downloads, "toast")
        downloads.abandonRedirect(first)
        assertEquals(DownloadManager.STATUS_FAILED, downloads.snapshot().getValue("toast").status)
        assertNull(downloads.redirectPlan(first))
        // Marking twice, or an unknown transfer, changes nothing.
        downloads.abandonRedirect(first); downloads.abandonRedirect(999L)
        assertEquals(DownloadManager.STATUS_FAILED, downloads.snapshot().getValue("toast").status)
    }

    @Test fun aRequestAfterAFailureStartsAFreshRecovery() {
        val downloads = requested(BrinkDownloads(context), "tucker")
        downloads.abandonRedirect(failWithTooManyRedirects(downloads, "tucker"))
        downloads.remove("tucker")
        downloads.request(episode("tucker"))
        val retry = failWithTooManyRedirects(downloads, "tucker")
        assertNotNull("a new request clears the earlier give-up", downloads.redirectPlan(retry))
    }

    @Test fun busySlotsAreWaitedOutButUnresolvableChainsFailQuickly() {
        assertTrue(BrinkDownloadRedirectPolicy.keepWaiting(0))
        assertTrue(BrinkDownloadRedirectPolicy.keepWaiting(19))
        assertFalse(BrinkDownloadRedirectPolicy.keepWaiting(20))
        assertTrue(BrinkDownloadRedirectPolicy.retryResolve(1))
        assertFalse(BrinkDownloadRedirectPolicy.retryResolve(2))
    }
}
