package club.cred.brink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkPlayerWaveTest {
    @Test fun waveMovesOnlyDuringForegroundPlaybackWithMotionEnabled() {
        assertTrue(brinkPlayerWaveActive(playing = true, scrubbing = false, foreground = true, motionAllowed = true))
        assertFalse(brinkPlayerWaveActive(playing = false, scrubbing = false, foreground = true, motionAllowed = true))
        assertFalse(brinkPlayerWaveActive(playing = true, scrubbing = true, foreground = true, motionAllowed = true))
        assertFalse(brinkPlayerWaveActive(playing = true, scrubbing = false, foreground = false, motionAllowed = true))
        assertFalse(brinkPlayerWaveActive(playing = true, scrubbing = false, foreground = true, motionAllowed = false))
    }
}
