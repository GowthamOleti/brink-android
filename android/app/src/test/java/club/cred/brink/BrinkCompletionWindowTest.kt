package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkCompletionWindowTest {
    private val hour = 60 * 60_000L

    @Test fun defaultWindowIsThreeMinutesForLongEpisodes() {
        assertEquals(180_000, BrinkCompletionWindow.remainingWindowMs(hour, BrinkCompletionWindow.DEFAULT_SECONDS))
        assertTrue(BrinkCompletionWindow.inWindow(hour - 180_000, hour, 180))
        assertFalse(BrinkCompletionWindow.inWindow(hour - 180_001, hour, 180))
    }

    @Test fun shortEpisodesUseNinetyPercentUnlessAtTheEnd() {
        val six = 6 * 60_000L
        assertEquals(36_000, BrinkCompletionWindow.remainingWindowMs(six, 180))
        assertEquals(2_000, BrinkCompletionWindow.remainingWindowMs(six, 0))
        assertEquals(2_000, BrinkCompletionWindow.remainingWindowMs(hour, 0))
        // A tiny file never asks for more than its own length.
        assertEquals(1_000, BrinkCompletionWindow.remainingWindowMs(1_000, 180))
    }

    @Test fun reachingTheWindowNeedsTwoSecondsHeardThere() {
        val at = hour - 60_000
        assertFalse("a seek into the window is not a listen", BrinkCompletionWindow.reached(at, hour, 0, 180))
        assertFalse(BrinkCompletionWindow.reached(at, hour, 1_999, 180))
        assertTrue(BrinkCompletionWindow.reached(at, hour, 2_000, 180))
        assertFalse("outside the window", BrinkCompletionWindow.reached(hour - 200_000, hour, 10_000, 180))
        assertFalse("unknown length", BrinkCompletionWindow.reached(at, 0, 10_000, 180))
    }

    @Test fun backupsCarryTheNewChoicesAndToleratePlainOrUnknownValues() {
        val chosen = BrinkPlaybackSettings(completionWindowSeconds = 0, resumeRewindShortSeconds = 5,
            resumeRewindLongerSeconds = 60, resumeRewindDaySeconds = 300, oneTapBookmark = true)
        assertEquals(chosen, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(chosen)))
        val older = BrinkPlaybackSettingsBackupCodec.decode(org.json.JSONObject().put("speed", 1.0))
        assertEquals(BrinkCompletionWindow.DEFAULT_SECONDS, older.completionWindowSeconds)
        assertEquals(BrinkResumeRewind.DEFAULT_DAY, older.resumeRewindDaySeconds)
        assertFalse(older.oneTapBookmark)
        val newer = BrinkPlaybackSettingsBackupCodec.decode(org.json.JSONObject().put("completionWindowSeconds", 420)
            .put("resumeRewindShortSeconds", 7))
        assertEquals(BrinkCompletionWindow.DEFAULT_SECONDS, newer.completionWindowSeconds)
        assertEquals(BrinkResumeRewind.DEFAULT_SHORT, newer.resumeRewindShortSeconds)
    }
}
