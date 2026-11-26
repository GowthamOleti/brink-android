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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkDownloadsStateTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        drainBrinkPersistence()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun tearDown() { drainBrinkPersistence(); BrinkStorage.closeForTests() }

    @Test fun missingSystemDownloadRemainsVisibleAsFailedWithoutErasingItsOwnedId() {
        val downloads = BrinkDownloads(context)
        val preferences = BrinkStorage.preferences(context, "brink-downloads")
        preferences.edit().putString("ids", "{\"episode\":999999}").commit()
        val missing = downloads.snapshot().getValue("episode")
        assertEquals(DownloadManager.STATUS_FAILED, missing.status)
        assertNull(missing.localUri)
        assertEquals(999999L, missing.downloadId)
        assertTrue(preferences.getString("ids", "")!!.contains("999999"))
    }
    @Test fun repeatedRequestDoesNotEnqueueADuplicateBackgroundDownload() {
        val downloads = BrinkDownloads(context)
        val episode = Episode("episode", "show", "Episode", "Show", "", "https://example.invalid/audio", 60, "", 0)
        downloads.request(episode)
        val first = BrinkStorage.preferences(context, "brink-downloads").getString("ids", null)
        downloads.request(episode)
        assertEquals(first, BrinkStorage.preferences(context, "brink-downloads").getString("ids", null))
        assertEquals(1, context.getSystemService(DownloadManager::class.java).query(DownloadManager.Query()).use { it.count })
    }
}
