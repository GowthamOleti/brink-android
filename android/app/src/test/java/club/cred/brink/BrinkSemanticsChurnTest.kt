package club.cred.brink

import androidx.compose.ui.unit.IntOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure helpers behind the empty-state sway drawing and the stepped progress indicators. */
class BrinkSemanticsChurnTest {
    @Test fun progressStepsDownToWholeSteps() {
        assertEquals(.25f, brinkProgressStep(positionMs = 2_599, durationMs = 10_000, steps = 100), 0f)
        assertEquals(.26f, brinkProgressStep(positionMs = 2_600, durationMs = 10_000, steps = 100), 1e-6f)
    }

    @Test fun progressStaysPutAcrossPlaybackTicksOfALongEpisode() {
        val hour = 3_600_000L
        // 500 ms ticks a few seconds apart land on the same step of a 1000-step bar.
        val first = brinkProgressStep(1_800_000, hour, BrinkBarProgressSteps)
        val ticks = (1..7).map { brinkProgressStep(1_800_000L + it * 500L, hour, BrinkBarProgressSteps) }
        assertTrue(ticks.all { it == first })
    }

    @Test fun progressIsClampedAndSafeWithoutDuration() {
        assertEquals(0f, brinkProgressStep(5_000, 0, 1000), 0f)
        assertEquals(0f, brinkProgressStep(-5, 1_000, 1000), 0f)
        assertEquals(1f, brinkProgressStep(2_000, 1_000, 1000), 0f)
        assertEquals(1f, brinkProgressStep(1_000, 1_000, 1000), 0f)
    }

    @Test fun mainShapeIsCentredAsBoxCentresIt() {
        // 168 px box, 120 px shape: (168 - 120) / 2 = 24 on both axes.
        assertEquals(IntOffset(24, 24), brinkEmptyShapeOffset(168, 120, corner = null, rtl = false))
        // An odd remainder rounds half up, like Alignment.Center.
        assertEquals(IntOffset(25, 25), brinkEmptyShapeOffset(169, 120, corner = null, rtl = true))
    }

    @Test fun cornerShapesSitInsideTheirPadding() {
        assertEquals(IntOffset(168 - 38 - 6, 6), brinkEmptyShapeOffset(168, 38, 6, BrinkEmptyCorner.TopEnd, rtl = false))
        assertEquals(IntOffset(10, 168 - 26 - 10), brinkEmptyShapeOffset(168, 26, 10, BrinkEmptyCorner.BottomStart, rtl = false))
    }

    @Test fun cornerShapesMirrorInRightToLeft() {
        assertEquals(IntOffset(6, 6), brinkEmptyShapeOffset(168, 38, 6, BrinkEmptyCorner.TopEnd, rtl = true))
        assertEquals(IntOffset(168 - 26 - 10, 168 - 26 - 10), brinkEmptyShapeOffset(168, 26, 10, BrinkEmptyCorner.BottomStart, rtl = true))
    }
}
