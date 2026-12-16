package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkSpeedScaleTest {
    @Test fun everyTenthHasOneSnapPosition() {
        assertEquals(46, BrinkSpeedScale.count)
        for (tenths in 5..50) {
            val speed = tenths / 10f
            val page = tenths - 5
            assertEquals(page, BrinkSpeedScale.index(speed))
            assertEquals(speed, BrinkSpeedScale.speed(page), 0f)
        }
    }

    @Test fun requestedSpeedsRoundToNearestTickAndStayInBounds() {
        assertEquals(0, BrinkSpeedScale.index(.25f))
        assertEquals(7, BrinkSpeedScale.index(1.24f))
        assertEquals(8, BrinkSpeedScale.index(1.25f))
        assertEquals(45, BrinkSpeedScale.index(6f))
    }
}
