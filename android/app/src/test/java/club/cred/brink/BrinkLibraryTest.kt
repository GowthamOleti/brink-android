package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkLibraryTest {
    @Test fun rssDurationsSupportSecondsAndColonFormats() {
        assertEquals(6326L, durationSeconds("6326"))
        assertEquals(6326L, durationSeconds("1:45:26"))
        assertEquals(2450L, durationSeconds("40:50"))
        assertEquals(0L, durationSeconds(""))
    }
    @Test fun playbackTimeHandlesNegativeValuesAndHours() {
        assertEquals("0:00", timestamp(-1500))
        assertEquals("1:05", timestamp(65_999))
        assertEquals("1:45:26", timestamp(6_326_000))
    }
    @Test fun libraryToggleAddsAndRemovesWithoutChangingOtherEntries() {
        assertEquals(setOf("one", "two"), toggle(setOf("one"), "two"))
        assertEquals(setOf("two"), toggle(setOf("one", "two"), "one"))
    }
}
