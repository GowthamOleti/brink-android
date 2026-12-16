package club.cred.brink.wear

import org.junit.Assert.*
import org.junit.Test

class BrinkWatchControlsTest {
    @Test fun sharedQueueCannotStartAStreamAfterOfflinePlaybackOrBypassSleep() {
        assertFalse(BrinkWatchQueue.canAdvanceShared(true, false, 0, 100))
        assertFalse(BrinkWatchQueue.canAdvanceShared(false, false, -1, 100))
        assertFalse(BrinkWatchQueue.canAdvanceShared(true, true, 100, 100))
        assertTrue(BrinkWatchQueue.canAdvanceShared(true, true, 0, 100))
        assertTrue(BrinkWatchQueue.canAdvanceShared(false, false, 101, 100))
    }

    @Test fun queueAdvanceHonoursSleepAndRejectsChangedDownloads() {
        val head = BrinkWatchEpisode("a", "Title", "Show", 120_000, "", BrinkWatchDownloadState.Ready)
        assertTrue(BrinkWatchQueue.canAdvance(head, head, 0, 100))
        assertTrue(BrinkWatchQueue.canAdvance(head, head, 101, 100))
        assertFalse(BrinkWatchQueue.canAdvance(head, head, 100, 100))
        assertFalse(BrinkWatchQueue.canAdvance(head, head, -1, 100))
        assertFalse(BrinkWatchQueue.canAdvance(head, null, 0, 100))
        assertFalse(BrinkWatchQueue.canAdvance(head, head.copy(replica = "new"), 0, 100))
        assertFalse(BrinkWatchQueue.canAdvance(head, head.copy(appliedVersion = 1), 0, 100))
        assertFalse(BrinkWatchQueue.canAdvance(head, head.copy(state = BrinkWatchDownloadState.Failed), 0, 100))
    }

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
