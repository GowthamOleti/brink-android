package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsPassage
import org.junit.Assert.*
import org.junit.Test

class BrinkBookmarkMomentTest {
    @Test fun clipsFitRemainingWholeSeconds() {
        assertEquals(listOf(0), bookmarkClipChoices(999))
        assertEquals(listOf(0, 12), bookmarkClipChoices(12_800))
        assertEquals(listOf(0, 15), bookmarkClipChoices(15_000))
        assertEquals(listOf(0, 15, 23), bookmarkClipChoices(23_900))
        assertEquals(listOf(0, 15, 30), bookmarkClipChoices(59_999))
        assertEquals(listOf(0, 15, 30, 60, 120, 300), bookmarkClipChoices(Long.MAX_VALUE))
    }

    @Test fun legacyBookmarksKeepThirtySecondsAndNewChoicesRoundTrip() {
        val legacy = Bookmark("episode", 1234).toJson()
        assertFalse(legacy.has("clipSeconds"))
        assertEquals(30, Bookmark.fromJson(legacy).clipSeconds)
        for (seconds in listOf(0, 8, 15, 120, 300)) {
            val row = Bookmark("episode", 1234, "note", "excerpt", "title", clipSeconds = seconds)
            assertEquals(row, Bookmark.fromJson(row.toJson()))
        }
    }

    @Test fun clipCapturesOnlyOverlappingCues() {
        val cues = listOf(TranscriptCue(0, 10000, "Before"), TranscriptCue(10000, 12000, "Start"),
            TranscriptCue(20000, 26000, "End"), TranscriptCue(25000, 26000, "After"))
        assertEquals("Start End", PocketCastsPassage.window(cues, 10000, 15))
        assertEquals("Before Start", PocketCastsPassage.window(cues, 10000))
    }
}
