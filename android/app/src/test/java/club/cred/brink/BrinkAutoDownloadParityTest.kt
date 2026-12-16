package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkAutoDownloadParityTest {
    private val day = 24L * 60 * 60 * 1000
    private val now = 1_000L * day

    @Test fun ageLimitRemovesOnlyOlderUnprotectedDownloadsWithKnownDates() {
        val records = listOf("old" to now - 20 * day, "fresh" to now - 2 * day, "liked" to now - 40 * day, "unknown" to 0L)
        assertEquals(listOf("old"), BrinkDownloadCleanupPolicy.limitRemovals(records, setOf("liked"), now, afterDays = 14, keepAtMost = 0))
    }

    @Test fun countLimitRemovesOldestFirstAndProtectedStillCount() {
        val records = (1..6).map { "e$it" to now - it * day }
        // e6 is oldest. Protected e5 counts toward the limit but is skipped, so e6 and e4 go.
        assertEquals(listOf("e6", "e4"), BrinkDownloadCleanupPolicy.limitRemovals(records, setOf("e5"), now, afterDays = 0, keepAtMost = 4))
    }

    @Test fun limitsCombineAndAreBoundedPerRun() {
        val records = (1..100).map { "e$it" to now - it * day }
        val removed = BrinkDownloadCleanupPolicy.limitRemovals(records, emptySet(), now, afterDays = 7, keepAtMost = 5, max = 10)
        assertEquals(10, removed.size)
        assertEquals("e100", removed.first())
        assertTrue(BrinkDownloadCleanupPolicy.limitRemovals(records, emptySet(), now, 0, 0).isEmpty())
    }

    @Test fun allFollowedNeedsBrinkPlusAndHonoursOptOutsWhileOwnSwitchStaysFree() {
        val followed = setOf("a", "b", "c")
        val prefs = mapOf("a" to BrinkShowPreferences(autoDownload = true))
        val all = BrinkDownloadAutomationSettings(allFollowedShows = true, allFollowedOptOuts = setOf("c"))
        assertEquals(setOf("a", "b"), BrinkAutoDownloadShows.active(followed, prefs, all, plus = true))
        assertEquals(setOf("a"), BrinkAutoDownloadShows.active(followed, prefs, all, plus = false))
        assertFalse(BrinkAutoDownloadShows.isActive("z", followed, BrinkShowPreferences(autoDownload = true), all, plus = true))
        assertTrue(BrinkAutoDownloadShows.isActive("later", followed + "later", null, all, plus = true))
    }

    @Test fun codecRoundTripsNewSettings() {
        val value = BrinkDownloadAutomationSettings(allFollowedShows = true, allFollowedOptOuts = setOf("x", "y"), followDownloadCount = 5,
            cleanupAfterDays = 30, keepAtMost = 25, storageLimitMb = 0, addDownloadsToUpNext = true)
        assertEquals(value, BrinkDownloadAutomationCodec.decode(JSONObject(BrinkDownloadAutomationCodec.encode(value).toString())))
        val deviceDefault = value.copy(storageLimitMb = null)
        assertNull(BrinkDownloadAutomationCodec.decode(BrinkDownloadAutomationCodec.encode(deviceDefault)).storageLimitMb)
    }

    @Test fun olderAndHandEditedBackupsFallBackToDefaults() {
        val old = BrinkDownloadAutomationCodec.decode(JSONObject("""{"autoDownloadUpNext":true,"perShowLimit":3}"""))
        assertEquals(BrinkDownloadAutomationSettings(autoDownloadUpNext = true), old)
        val odd = BrinkDownloadAutomationCodec.decode(JSONObject("""{"followDownloadCount":7,"keepAtMost":3,"cleanupAfterDays":-1,"storageLimitMb":999,"allFollowedOptOuts":["",4,"ok"]}"""))
        assertEquals(1, odd.followDownloadCount)
        assertEquals(0, odd.keepAtMost)
        assertEquals(0, odd.cleanupAfterDays)
        assertNull(odd.storageLimitMb)
        assertEquals(setOf("ok"), odd.allFollowedOptOuts)
    }

    @Test fun storageBudgetKeepsTheOldDeviceDefaultsAndSupportsNoLimit() {
        assertEquals(512L * 1024 * 1024, BrinkDownloadAutomationSettings().storageBudgetBytes(constrained = true))
        assertEquals(2048L * 1024 * 1024, BrinkDownloadAutomationSettings().storageBudgetBytes(constrained = false))
        assertNull(BrinkDownloadAutomationSettings(storageLimitMb = 0).storageBudgetBytes(true))
        assertEquals(5120L * 1024 * 1024, BrinkDownloadAutomationSettings(storageLimitMb = 5120).storageBudgetBytes(true))
    }

    @Test(expected = IllegalArgumentException::class) fun validationRejectsUnlistedChoices() {
        BrinkDownloadAutomationSettings(keepAtMost = 7).validated()
    }

    @Test fun waitLinePrefersBlockingReasons() {
        val calm = BrinkAutoDownloadLiveConditions(batterySaver = false, backgroundRestricted = false)
        val line = BrinkAutoDownloadWaitLine::line
        assertNull(line(false, BrinkAutoDownloadWait.WaitingForWifi, 3, calm, true, true))
        assertEquals(BrinkAutoDownloadWaitLine.Line.BackgroundRestricted,
            line(true, BrinkAutoDownloadWait.WaitingForWifi, 0, calm.copy(backgroundRestricted = true), true, true))
        assertEquals(BrinkAutoDownloadWaitLine.Line.Recorded(BrinkAutoDownloadWait.StorageLimitFull),
            line(true, BrinkAutoDownloadWait.StorageLimitFull, 0, calm.copy(batterySaver = true), true, true))
        assertEquals(BrinkAutoDownloadWaitLine.Line.BatterySaver, line(true, BrinkAutoDownloadWait.WaitingToCharge, 0, calm.copy(batterySaver = true), true, true))
        assertEquals(BrinkAutoDownloadWaitLine.Line.Retrying(2), line(true, null, 2, calm, true, true))
        assertEquals(BrinkAutoDownloadWaitLine.Line.RefreshOff, line(true, null, 0, calm, false, true))
        assertNull(line(true, null, 0, calm, false, false))
    }
}
