package club.cred.brink

import android.os.VibrationEffect
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import org.junit.Assert.*
import org.junit.Test

class BrinkHapticEngineTest {
    @Test fun basicPulsesAreShortAndFeltOnMotorsWithoutAmplitudeControl() {
        BrinkHaptic.entries.forEach { event ->
            val pulse = BrinkBasicHaptics.pulse(event, amplitudeControl = false)
            val onTimes = pulse.timings.filterIndexed { i, _ -> pulse.amplitudes[i] != 0 }
            assertTrue("$event must spin up a cheap motor", onTimes.all { it >= 16 })
            assertTrue("$event must stay a tap, not a buzz", onTimes.all { it <= 36 })
            assertTrue(pulse.amplitudes.all { it == 0 || it == VibrationEffect.DEFAULT_AMPLITUDE })
        }
    }

    @Test fun amplitudeMotorsGetScaledLevelsWithinTheVibratorRange() {
        BrinkHaptic.entries.forEach { event ->
            val pulse = BrinkBasicHaptics.pulse(event, amplitudeControl = true)
            assertTrue(pulse.amplitudes.all { it in 0..255 })
            assertTrue(pulse.amplitudes.any { it > 0 })
        }
        // Lighter events stay lighter than confirmations.
        val selection = BrinkBasicHaptics.pulse(BrinkHaptic.Selection, true).amplitudes.max()
        val confirm = BrinkBasicHaptics.pulse(BrinkHaptic.Confirm, true).amplitudes.max()
        assertTrue(selection < confirm)
    }

    @Test fun frequentTicksAreRateLimitedButConfirmationsAlwaysPlay() {
        listOf(BrinkHaptic.Selection, BrinkHaptic.SliderTick, BrinkHaptic.Reorder).forEach {
            assertTrue(BrinkBasicHaptics.pulse(it, true).gapMs >= 70)
            assertTrue(BrinkBasicHaptics.pulse(it, false).gapMs >= 90)
            assertFalse(BrinkBasicHaptics.pulse(it, false).priority)
        }
        listOf(BrinkHaptic.Confirm, BrinkHaptic.Reject, BrinkHaptic.DragStart).forEach {
            assertTrue(BrinkBasicHaptics.pulse(it, false).priority)
        }
    }

    @Test fun rejectIsTwoDistinctPulses() {
        val pulse = BrinkBasicHaptics.pulse(BrinkHaptic.Reject, false)
        assertEquals(2, pulse.amplitudes.count { it != 0 })
        assertTrue(pulse.timings[2] >= 60)
    }

    @Test fun seekTicksFollowTrackDistanceNotEpisodeLength() {
        // A 60-minute episode used to tick every 5 s (720 steps). Now at most 41 steps per track.
        val steps = (0..2000).map { brinkSeekTickStep(it / 2000f, emptyList()) }.toSet()
        assertTrue(steps.size in 40..41)
        assertEquals(brinkSeekTickStep(.101f, emptyList()), brinkSeekTickStep(.102f, emptyList()))
    }

    @Test fun crossingAChapterBoundaryAlwaysTicks() {
        val chapters = listOf(.5f)
        assertNotEquals(brinkSeekTickStep(.499f, chapters), brinkSeekTickStep(.501f, chapters))
        assertNotEquals(brinkSeekTickStep(Float.NaN, chapters), brinkSeekTickStep(1f, chapters))
    }

    @Test fun materialHapticsMapToTheClosestBrinkPulse() {
        assertEquals(BrinkHaptic.DragStart, brinkHapticFor(HapticFeedbackType.LongPress))
        assertEquals(BrinkHaptic.SliderTick, brinkHapticFor(HapticFeedbackType.TextHandleMove))
        assertEquals(BrinkHaptic.ToggleOff, brinkHapticFor(HapticFeedbackType.ToggleOff))
        assertEquals(BrinkHaptic.Press, brinkHapticFor(HapticFeedbackType.ContextClick))
    }
}
