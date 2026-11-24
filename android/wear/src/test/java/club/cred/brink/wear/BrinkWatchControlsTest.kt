package club.cred.brink.wear

import org.junit.Assert.*
import org.junit.Test

class BrinkWatchControlsTest {
    @Test fun timersHaveExplicitOffAndEpisodeModesAndEnforceTheWatchLimit() {
        assertEquals(0L, BrinkWatchControlPolicy.deadline(0, 100))
        assertEquals(-1L, BrinkWatchControlPolicy.deadline(-1, 100))
        assertEquals(900_100L, BrinkWatchControlPolicy.deadline(15, 100))
        assertFalse(BrinkWatchControlPolicy.expired(-1, Long.MAX_VALUE))
        assertFalse(BrinkWatchControlPolicy.expired(1000, 999))
        assertTrue(BrinkWatchControlPolicy.expired(1000, 1000))
        assertFalse(BrinkWatchControlPolicy.validTimer(181)); assertFalse(BrinkWatchControlPolicy.validTimer(-2))
        assertTrue(runCatching { BrinkWatchControlPolicy.deadline(181, 0) }.isFailure)
    }
    @Test fun speedChoicesIncludeNormalAndStayWithinTheSupportedSpeechRange() {
        assertTrue(1f in BrinkWatchControlPolicy.speeds)
        assertTrue(BrinkWatchControlPolicy.speeds.all { it in .5f..3f })
        assertEquals(BrinkWatchControlPolicy.speeds.distinct().sorted(), BrinkWatchControlPolicy.speeds)
    }
    @Test fun fineSpeedControlsUseTenthsAndClampAtEachEnd() {
        assertEquals(1.1f, BrinkWatchControlPolicy.adjustSpeed(1f, 1), 0f)
        assertEquals(1f, BrinkWatchControlPolicy.adjustSpeed(1.1f, -1), 0f)
        assertEquals(.5f, BrinkWatchControlPolicy.adjustSpeed(.5f, -1), 0f)
        assertEquals(3f, BrinkWatchControlPolicy.adjustSpeed(3f, 1), 0f)
    }
}
