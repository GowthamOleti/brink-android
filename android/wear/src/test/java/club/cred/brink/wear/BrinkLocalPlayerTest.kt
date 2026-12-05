package club.cred.brink.wear

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkLocalPlayerTest {
    @Test fun playbackHeldForAnOutputShowsPlay() {
        assertFalse(watchPlaying(true, Player.STATE_READY, false, Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT))
    }

    @Test fun ordinaryPlaybackAndBufferingShowPause() {
        assertTrue(watchPlaying(true, Player.STATE_READY, false, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertTrue(watchPlaying(true, Player.STATE_BUFFERING, false, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        // A brief focus loss (a notification sound) resumes by itself, so Pause stays.
        assertTrue(watchPlaying(true, Player.STATE_READY, false, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS))
    }

    @Test fun endedErroredOrPausedShowPlay() {
        assertFalse(watchPlaying(true, Player.STATE_ENDED, false, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(watchPlaying(true, Player.STATE_READY, true, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(watchPlaying(false, Player.STATE_READY, false, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
    }
}
