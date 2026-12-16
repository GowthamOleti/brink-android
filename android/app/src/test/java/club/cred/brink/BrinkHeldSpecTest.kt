package club.cred.brink

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import org.junit.Assert.assertEquals
import org.junit.Test

/** A pushed page holds still while it is built, then moves exactly as the spec would have, shifted by the hold. */
class BrinkHeldSpecTest {
    private val start = AnimationVector1D(0f)
    private val end = AnimationVector1D(100f)
    private val still = AnimationVector1D(0f)
    private fun ms(value: Long) = value * 1_000_000L

    @Test fun holdsTheStartThenFollowsTheSpecLate() {
        val held = BrinkHeldSpec(tween<Float>(100, easing = LinearEasing), 50).vectorize(Float.VectorConverter)
        assertEquals(0f, held.getValueFromNanos(0, start, end, still).value, 0f)
        assertEquals(0f, held.getValueFromNanos(ms(49), start, end, still).value, 0f)
        assertEquals(50f, held.getValueFromNanos(ms(100), start, end, still).value, .01f)
        assertEquals(100f, held.getValueFromNanos(ms(150), start, end, still).value, .01f)
        assertEquals(ms(150), held.getDurationNanos(start, end, still))
        assertEquals(0f, held.getVelocityFromNanos(ms(20), start, end, still).value, 0f)
    }

    @Test fun showOpacityAndCoverMoveTogetherWithoutOvershoot() {
        val spec = brinkShowMotion<Float>().vectorize(Float.VectorConverter)
        val alpha = AnimationVector1D(1f)
        val duration = spec.getDurationNanos(start, end, still)
        var previous = 0f
        for (time in ms(PAGE_BUILD_HOLD_MS.toLong() + 16)..duration step ms(16)) {
            val opacity = spec.getValueFromNanos(time, start, alpha, still).value
            val closingCover = spec.getValueFromNanos(time, end, start, still).value
            org.junit.Assert.assertTrue(opacity > 0f && opacity in previous..1f)
            assertEquals(1f - opacity, closingCover / 100f, .001f)
            previous = opacity
        }
        assertEquals(1f, spec.getValueFromNanos(duration, start, alpha, still).value, 0f)
    }

    @Test fun aHeldSpringIsTheSameSpringStartedLater() {
        val plain = spring<Float>(dampingRatio = .8f, stiffness = 380f).vectorize(Float.VectorConverter)
        val held = BrinkHeldSpec(spring<Float>(dampingRatio = .8f, stiffness = 380f), PAGE_BUILD_HOLD_MS).vectorize(Float.VectorConverter)
        for (t in listOf(10L, 80L, 200L, 400L)) {
            assertEquals(plain.getValueFromNanos(ms(t), start, end, still).value,
                held.getValueFromNanos(ms(t + PAGE_BUILD_HOLD_MS), start, end, still).value, .001f)
        }
        assertEquals(plain.getDurationNanos(start, end, still) + ms(PAGE_BUILD_HOLD_MS.toLong()), held.getDurationNanos(start, end, still))
    }
}
