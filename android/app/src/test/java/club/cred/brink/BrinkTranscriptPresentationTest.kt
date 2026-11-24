package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkTranscriptPresentationTest {
    @Test fun activeCueUsesPublisherMillisecondsAndEndExclusiveBoundaries() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(1250, 2500, "First sentence."), TranscriptCue(2500, 3800, "Next sentence.")))
        assertEquals(-1, doc.activeCueAt(1249))
        assertEquals(0, doc.activeCueAt(1250))
        assertEquals(0, doc.activeCueAt(2499))
        assertEquals(1, doc.activeCueAt(2500))
        assertEquals(-1, doc.activeCueAt(3800))
        assertEquals(-1, doc.activeCueAt(-1))
    }
    @Test fun gapsHaveNoActiveTextAndOverlapFallsBackToStillActiveEarlierCue() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 10000, "Long cue"), TranscriptCue(2000, 3000, "Short overlap"), TranscriptCue(12000, 13000, "After gap")))
        assertEquals(0, doc.activeCueAt(1999))
        assertEquals(1, doc.activeCueAt(2000))
        assertEquals(0, doc.activeCueAt(3000))
        assertEquals(-1, doc.activeCueAt(10000))
        assertEquals(2, doc.activeCueAt(12000))
    }
    @Test fun sameStartTimesPreferStableLaterPublisherCueWithoutLosingEarlierTail() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 5000, "Earlier source cue"), TranscriptCue(0, 1000, "Later source cue")))
        assertEquals(1, doc.activeCueAt(0))
        assertEquals(0, doc.activeCueAt(1000))
    }
    @Test fun untimedAndMalformedCuesRemainReadableWithoutInventedSeekingOrHighlight() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 0, "Plain publisher text."), TranscriptCue(-1, 1000, "Invalid start"), TranscriptCue(5000, 4000, "Invalid end")))
        assertFalse(doc.timed)
        assertEquals(-1, doc.activeCueAt(100))
        assertTrue(doc.paragraphs.flatMap { it.phrases }.all { it.startMs == null })
        assertEquals(3, doc.paragraphs.flatMap { it.phrases }.size)
    }
    @Test fun proseGroupsShortCuesAndHonoursParagraphBreaksAndLongPauses() {
        val cues = listOf(TranscriptCue(0, 1000, "A sentence begins"), TranscriptCue(1000, 2000, "and continues here."),
            TranscriptCue(2000, 3000, "First explicit paragraph.\n\nSecond explicit paragraph."),
            TranscriptCue(7000, 8000, "A new section after a pause."))
        val doc = BrinkTranscriptPresentation.build(cues)
        assertEquals(3, doc.paragraphs.size)
        assertEquals(listOf(0, 1, 2), doc.paragraphs.first().phrases.map { it.cueIndex })
        assertEquals("Second explicit paragraph.", doc.paragraphs[1].phrases.single().text)
        assertEquals(2, doc.paragraphForCue(3))
        assertEquals(0, doc.paragraphForCue(2))
    }
    @Test fun longUntimedProseSplitsAtWordBoundariesWithoutDiscardingText() {
        val text = (1..500).joinToString(" ") { "word$it" }
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 0, text)))
        assertTrue(doc.paragraphs.size > 1)
        assertTrue(doc.paragraphs.all { it.phrases.joinToString(" ") { phrase -> phrase.text }.length <= 600 })
        assertEquals(text, doc.paragraphs.flatMap { it.phrases }.joinToString(" ") { it.text })
    }
    @Test fun unspacedPublisherTextIsBoundedAndRetainsItsOriginalCue() {
        val text = "あ".repeat(599) + "𠮷" + "日本語".repeat(430)
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(1100, 9000, text), TranscriptCue(9000, 9200, "अबअगला")))
        val fragments = doc.paragraphs.flatMap { it.phrases }.filter { it.cueIndex == 0 }
        assertTrue(fragments.size > 1)
        assertTrue(fragments.all { it.text.length <= 600 && !it.text.last().isHighSurrogate() && !it.text.first().isLowSurrogate() && it.startMs == 1100L })
        assertEquals(text, fragments.joinToString("") { it.text })
        assertEquals(0, doc.activeCueAt(8999))
        assertEquals(1, doc.activeCueAt(9000))
        assertEquals(0, doc.paragraphForCue(0))
    }
    @Test fun phraseCharacterRangesMatchBlogTextIncludingInterCueSpaces() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 1000, "One two"), TranscriptCue(1000, 2000, "Three four")))
        val paragraph = doc.paragraphs.single()
        assertEquals(0..6, paragraph.phraseRange(0))
        assertEquals(8..17, paragraph.phraseRange(1))
        assertNull(paragraph.phraseRange(-1))
    }
    @Test fun emptyAndBlankTranscriptsHaveNoPhantomParagraphsOrActiveCues() {
        val empty = BrinkTranscriptPresentation.build(emptyList())
        assertTrue(empty.paragraphs.isEmpty())
        assertEquals(-1, empty.activeCueAt(0))
        val blank = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 1000, " \n ")))
        assertTrue(blank.paragraphs.isEmpty())
        assertFalse(blank.timed)
    }
    @Test fun unsortedPublisherTimingsStillHaveCorrectSearchIndexWithoutRewritingProseOrder() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(9000, 10000, "Later prose"), TranscriptCue(1000, 2000, "Earlier timing")))
        assertEquals(1, doc.activeCueAt(1500))
        assertEquals(0, doc.activeCueAt(9500))
        assertEquals("Later prose", doc.paragraphs.first().phrases.first().text)
    }
}
