package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkDurationTest {
    @Test fun formatsZeroSubMinuteMinutesHoursAndDays() {
        assertEquals("0m", brinkDuration(0))
        assertEquals("0m", brinkDuration(-5))
        assertEquals("<1m", brinkDuration(20_000))
        assertEquals("1m", brinkDuration(60_000))
        assertEquals("2h 5m", brinkDuration(125 * 60_000L))
        assertEquals("1d 2h", brinkDuration(26 * 3_600_000L))
    }
}
