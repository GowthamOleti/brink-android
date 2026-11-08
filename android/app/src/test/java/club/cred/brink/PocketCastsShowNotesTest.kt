package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsShowNotes
import club.cred.brink.thirdparty.PocketCastsQueueScroll
import org.junit.Assert.*
import org.junit.Test

class PocketCastsShowNotesTest {
    @Test fun chapterTimesBecomeSeekLinksWithoutNestingExistingLinks() {
        val html = "<p>12:34 Chapter</p><a href=\"https://example.com\">23:45 linked</a>"
        val result = PocketCastsShowNotes.convertTimesToLinks(html)
        assertTrue(result.contains("brink://playerJumpTo/12:34"))
        assertFalse(result.contains("brink://playerJumpTo/23:45"))
        assertEquals(754_000L, PocketCastsShowNotes.seekPosition("brink://playerJumpTo/12:34"))
    }
    @Test fun consecutiveChapterLinesAllReceiveLinks() {
        val result = PocketCastsShowNotes.convertTimesToLinks("00:00 Intro\n01:00 Next\n02:00 End")
        assertEquals(3, "brink://playerJumpTo/".toRegex().findAll(result).count())
        assertTrue(result.contains("</a> Intro\n"))
    }
    @Test fun invalidTimesAndExternalLinksNeverBecomeSeekActions() {
        assertNull(PocketCastsShowNotes.seekPosition("https://example.com/12:34"))
        assertNull(PocketCastsShowNotes.seekPosition("brink://playerJumpTo/1:90"))
        assertEquals(3_723_000L, PocketCastsShowNotes.seekPosition("brink://playerJumpTo/1:02:03"))
    }
    @Test fun dragAutoScrollIsBoundedAndRetainsItsDirection() {
        assertEquals(0f, PocketCastsQueueScroll.amount(100f, 0f, 5000, 2f), 0f)
        assertEquals(10f, PocketCastsQueueScroll.amount(100f, 1f, 0, 2f), 0f)
        assertEquals(-30f, PocketCastsQueueScroll.amount(100f, -1000f, 5000, 2f), 0f)
    }
}
