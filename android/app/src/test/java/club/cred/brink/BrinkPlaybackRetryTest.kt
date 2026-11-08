package club.cred.brink

import android.app.Application
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException
import club.cred.brink.thirdparty.BrinkPocketCastsLoadErrorHandlingPolicy
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.FileNotFoundException
import java.io.IOException

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkPlaybackRetryTest {
    private val policy = BrinkPocketCastsLoadErrorHandlingPolicy()
    private fun http(status: Int) = InvalidResponseCodeException(status, "failure", null, emptyMap(),
        DataSpec.Builder().setUri("https://example.com/audio").build(), byteArrayOf())
    @Test fun permanentFailuresStopButRateLimitsAndServerFailuresRecover() {
        for (code in listOf(401, 403, 404, 410)) assertEquals(C.TIME_UNSET, policy.retryDelay(http(code), C.DATA_TYPE_MEDIA, 1))
        for (code in listOf(408, 429, 500, 503)) assertEquals(1_000L, policy.retryDelay(http(code), C.DATA_TYPE_MEDIA, 1))
        assertEquals(C.TIME_UNSET, policy.retryDelay(FileNotFoundException(), C.DATA_TYPE_MEDIA, 1))
    }
    @Test fun retryDelaysAreBoundedAndStopAtTheMediaBudget() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 16_000L, 30_000L),
            (1..6).map { policy.retryDelay(IOException(), C.DATA_TYPE_MEDIA, it) })
        assertEquals(C.TIME_UNSET, policy.retryDelay(IOException(), C.DATA_TYPE_MEDIA, 7))
        assertEquals(C.TIME_UNSET, policy.retryDelay(IOException(), C.DATA_TYPE_MANIFEST, 5))
    }
}
