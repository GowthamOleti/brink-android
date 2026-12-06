package club.cred.brink

import android.app.Application
import android.app.DownloadManager
import androidx.media3.common.C
import androidx.media3.datasource.DataSpec
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Streams hold a Wi-Fi lock and buffer in long bursts; downloads only keep the CPU awake. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkPlaybackWakeModeTest {
    private val remote = DataSpec.Builder().setUri("https://example.com/audio.mp3").setKey("episode").build()

    @Test fun resolverReportsWhetherTheEpisodeOpensFromALocalCopy() {
        val reports = mutableListOf<Pair<String, Boolean>>()
        var copy: OfflineDownload? = null
        val resolver = BrinkMediaSourceResolver({ copy }, onResolved = { id, local -> reports += id to local }) { true }
        resolver.resolveDataSpec(remote)
        copy = OfflineDownload("episode", 1, DownloadManager.STATUS_SUCCESSFUL, localUri = "content://downloads/1")
        resolver.resolveDataSpec(remote)
        resolver.resolveDataSpec(DataSpec.Builder().setUri("file:///sdcard/imported.mp3").setKey("imported").build())
        assertEquals(listOf("episode" to false, "episode" to true, "imported" to true), reports)
    }

    @Test fun aThrowingListenerNeverBreaksSourceResolution() {
        val resolver = BrinkMediaSourceResolver({ null }, onResolved = { _, _ -> error("listener failed") }) { true }
        assertSame(remote, resolver.resolveDataSpec(remote))
    }

    @Test fun unknownAndStreamingItemsHoldTheWifiLockDownloadsDoNot() {
        val kinds = BrinkPlaybackSourceKinds()
        assertEquals(C.WAKE_MODE_NETWORK, kinds.wakeMode(null))
        assertEquals(C.WAKE_MODE_NETWORK, kinds.wakeMode("episode"))
        kinds.record("episode", true)
        assertEquals(C.WAKE_MODE_LOCAL, kinds.wakeMode("episode"))
        kinds.record("episode", false)
        assertEquals(C.WAKE_MODE_NETWORK, kinds.wakeMode("episode"))
    }

    @Test fun sourceKindsStayBoundedOverVeryLongSessions() {
        val kinds = BrinkPlaybackSourceKinds()
        repeat(200) { kinds.record("episode-$it", true) }
        assertEquals(C.WAKE_MODE_LOCAL, kinds.wakeMode("episode-199"))
        assertEquals(C.WAKE_MODE_NETWORK, kinds.wakeMode("episode-0"))
    }

    @Test fun streamingBufferIsAValidLongBurstWindow() {
        assertTrue(STREAMING_MIN_BUFFER_MS >= 60_000 && STREAMING_MAX_BUFFER_MS > STREAMING_MIN_BUFFER_MS)
        // DefaultLoadControl rejects inconsistent windows at build time.
        brinkPlaybackLoadControl(constrained = true)
        brinkPlaybackLoadControl(constrained = false)
    }
}
