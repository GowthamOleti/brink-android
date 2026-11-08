package club.cred.brink

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource.MediaPeriodId
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkPlaybackBufferingTest {
    private val timeline = SinglePeriodTimeline(60_000_000, true, false, false, null, MediaItem.fromUri("https://example.com/audio.mp3"))
    private fun parameters(bufferedUs: Long, speed: Float = 1f, rebuffering: Boolean = false) =
        LoadControl.Parameters(PlayerId.UNSET, timeline, MediaPeriodId(timeline.getUidOfPeriod(0)), 0,
            bufferedUs, speed, true, rebuffering, C.TIME_UNSET, C.TIME_UNSET)

    @Test fun startsWithAShortPlayableBufferButDoesNotStartEmpty() {
        val control = brinkPlaybackLoadControl()
        control.onPrepared(PlayerId.UNSET)
        assertFalse(control.shouldStartPlayback(parameters(0)))
        assertTrue(control.shouldStartPlayback(parameters(300_000)))
        control.onReleased(PlayerId.UNSET)
    }
    @Test fun recoveryAfterAStallRetainsASafetyBufferAndHonoursPlaybackSpeed() {
        val control = brinkPlaybackLoadControl()
        control.onPrepared(PlayerId.UNSET)
        assertFalse(control.shouldStartPlayback(parameters(500_000, rebuffering = true)))
        assertTrue(control.shouldStartPlayback(parameters(2_500_000, rebuffering = true)))
        assertFalse(control.shouldStartPlayback(parameters(300_000, speed = 2f)))
        assertTrue(control.shouldStartPlayback(parameters(600_000, speed = 2f)))
        control.onReleased(PlayerId.UNSET)
    }
}
