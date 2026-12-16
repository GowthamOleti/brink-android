package club.cred.brink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkClosedBetaTest {
    @Test fun appWithoutBetaDeadlineNeverExpires() {
        assertFalse(BrinkClosedBeta.hasExpired(0L, Long.MAX_VALUE))
    }

    @Test fun betaIsAvailableUntilTheExactDeadline() {
        val cutoff = java.time.Instant.parse("2026-12-31T18:30:00Z").toEpochMilli()
        assertFalse(BrinkClosedBeta.hasExpired(cutoff, cutoff - 1))
        assertTrue(BrinkClosedBeta.hasExpired(cutoff, cutoff))
        assertTrue(BrinkClosedBeta.hasExpired(cutoff, cutoff + 1))
    }
}
