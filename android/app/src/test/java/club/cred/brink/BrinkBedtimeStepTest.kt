package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkBedtimeStepTest {
    @Test fun minutesStepByOneBelowFiveThenByFive() {
        assertEquals(2, brinkBedtimeMinuteStep(1, 1))
        assertEquals(5, brinkBedtimeMinuteStep(4, 1))
        assertEquals(10, brinkBedtimeMinuteStep(5, 1))
        assertEquals(35, brinkBedtimeMinuteStep(30, 1))
        assertEquals(25, brinkBedtimeMinuteStep(30, -1))
        assertEquals(4, brinkBedtimeMinuteStep(5, -1))
    }

    @Test fun oddCustomValuesSnapToTheNeighbouringMultipleOfFive() {
        assertEquals(30, brinkBedtimeMinuteStep(27, 1))
        assertEquals(25, brinkBedtimeMinuteStep(27, -1))
        assertEquals(5, brinkBedtimeMinuteStep(6, -1))
    }

    @Test fun stepsStayWithinOneTo240() {
        assertEquals(1, brinkBedtimeMinuteStep(1, -1))
        assertEquals(240, brinkBedtimeMinuteStep(240, 1))
        assertEquals(240, brinkBedtimeMinuteStep(238, 1))
    }
}
