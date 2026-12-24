package club.cred.brink

import java.time.Instant
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkClosedBetaTest {
    @Test fun appWithoutBetaDeadlineNeverExpires() {
        assertFalse(BrinkClosedBeta.hasExpired(0L, Long.MAX_VALUE))
    }

    @Test fun betaIsAvailableUntilTheExactDeadline() {
        val cutoff = Instant.parse("2026-12-30T18:30:00Z").toEpochMilli()
        assertFalse(BrinkClosedBeta.hasExpired(cutoff, cutoff - 1))
        assertTrue(BrinkClosedBeta.hasExpired(cutoff, cutoff))
        assertTrue(BrinkClosedBeta.hasExpired(cutoff, cutoff + 1))
    }

    @Test fun expiryDisplayReflectsTheConfiguredInstantInIndia() {
        val liveCutoff = Instant.parse("2026-12-30T18:30:00Z").toEpochMilli()
        val previousDeadline = Instant.parse("2026-12-31T18:30:00Z").toEpochMilli()

        assertEquals("31 Dec 2026, 00:00", BrinkClosedBeta.expiryInIndia(Locale.UK, liveCutoff))
        assertEquals("1 Jan 2027, 00:00", BrinkClosedBeta.expiryInIndia(Locale.UK, previousDeadline))
    }

    @Test fun playBuildsKeepBetaUnlockSeparateFromProductionEntitlement() {
        if (BuildConfig.APPLICATION_ID != "com.brinkpod.app") return
        val cutoff = BuildConfig.CLOSED_BETA_UNTIL_MS
        val beta = cutoff > 0

        assertEquals(!beta, BuildConfig.PLUS_ENTITLEMENTS_REQUIRED)
        assertEquals(beta, BrinkPlusAccessStore(BuildConfig.PLUS_ENTITLEMENTS_REQUIRED).unlocked.value)
        if (beta) {
            assertTrue(BuildConfig.PLAY_BILLING_PUBLIC_KEY.isEmpty())
            assertTrue(BuildConfig.REVENUECAT_GOOGLE_PUBLIC_SDK_KEY.isEmpty())
            assertFalse(BrinkClosedBeta.expired(cutoff - 1))
            assertTrue(BrinkClosedBeta.expired(cutoff))
        }
    }
}
