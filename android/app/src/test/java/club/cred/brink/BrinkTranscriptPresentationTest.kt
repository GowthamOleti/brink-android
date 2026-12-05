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
    /** Word cues 300 ms long with 50 ms gaps, starting at [startMs]. */
    private fun words(startMs: Long, text: String): List<TranscriptCue> =
        text.split(' ').mapIndexed { index, word -> TranscriptCue(startMs + index * 350L, startMs + index * 350L + 300, word) }

    @Test fun wordTimedCuesFollowSentenceLinesAndShortInterjectionsJoinTheNextSentence() {
        val doc = BrinkTranscriptPresentation.build(words(0, "So this is a test. Yeah. And now the second sentence ends."))
        val lines = doc.lines
        assertEquals(2, lines.size)
        val text = doc.paragraphs.single().phrases.joinToString(" ") { it.text }
        assertEquals("So this is a test. Yeah.", text.substring(lines.range(0)))
        assertEquals("And now the second sentence ends.", text.substring(lines.range(1)))
        assertEquals(0, lines.paragraph(1))
        // The word cue is still exact underneath; the reading view lights it through its line instead.
        assertEquals(2, doc.activeCueAt(700))
        assertEquals(-1, doc.highlightedCueAt(700))
        assertEquals(1, lines.lineForCue(6))
    }
    @Test fun activeLineHoldsThroughWordGapsAndThePauseBeforeTheNextLine() {
        val cues = words(1_000, "One two three four five six.") + words(4_000, "Seven eight nine ten eleven twelve.")
        val lines = BrinkTranscriptPresentation.build(cues).lines
        assertEquals(-1, lines.activeAt(999))
        assertEquals(0, lines.activeAt(1_000))
        assertEquals(0, lines.activeAt(1_320)) // between two words
        assertEquals(0, lines.activeAt(3_999)) // pause before the next line
        assertEquals(1, lines.activeAt(4_000))
        val lastEnd = 4_000L + 5 * 350 + 300
        assertEquals(1, lines.activeAt(lastEnd + 2_499))
        assertEquals(-1, lines.activeAt(lastEnd + 2_500))
        assertEquals(-1, lines.activeAt(-1))
    }
    @Test fun spokenWordsSweepWithinTheirOwnClockAndStayLitInGaps() {
        val doc = BrinkTranscriptPresentation.build(words(0, "Alpha beta gamma delta epsilon zeta."))
        val lines = doc.lines
        assertEquals(-1, lines.spokenWord(0, -1))
        assertEquals(2, lines.spokenWord(0, 850))
        assertEquals(.5f, lines.wordProgress(2, 850), .01f)
        assertEquals(2, lines.spokenWord(0, 1_020)) // gap after "gamma"
        assertEquals(1f, lines.wordProgress(2, 1_020), 0f)
        assertEquals(11, lines.wordOffset(2))
        assertEquals(5, lines.wordLength(2))
    }
    @Test fun longPublisherWordClocksDoNotSlowTheSweep() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 5_000, "Well…"), TranscriptCue(5_000, 5_300, "okay.")))
        assertEquals(1f, doc.lines.wordProgress(0, BrinkTranscriptLines.WORD_SWEEP_MAX_MS), 0f)
    }
    @Test fun aRealPauseStartsANewLineEvenMidSentence() {
        val cues = words(0, "We were talking about") + words(2_600, "the weather today and then more words follow.")
        val doc = BrinkTranscriptPresentation.build(cues)
        assertEquals(2, doc.lines.size)
        assertEquals(1, doc.lines.activeAt(2_600))
    }
    @Test fun sentenceTimedTranscriptsKeepLightingEachCueWhole() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(0, 1000, "First sentence here."), TranscriptCue(1000, 2000, "Yes."),
            TranscriptCue(2000, 3000, "Another full sentence.")))
        assertEquals(0, doc.lines.size)
        assertEquals(1, doc.highlightedCueAt(1500))
        assertEquals(-1, doc.lines.activeAt(1500))
    }
    @Test fun highlightTimerWakesForWordsAndForTheEndOfALinesHold() {
        val doc = BrinkTranscriptPresentation.build(words(0, "One two three four five six."))
        assertEquals(300L, doc.nextHighlightChangeAfter(0))
        assertEquals(350L, doc.nextHighlightChangeAfter(300))
        val lastEnd = 5 * 350L + 300
        assertEquals(lastEnd + 2_500, doc.nextHighlightChangeAfter(lastEnd))
        assertNull(doc.nextHighlightChangeAfter(lastEnd + 2_500))
    }
    @Test fun unsortedPublisherTimingsStillHaveCorrectSearchIndexWithoutRewritingProseOrder() {
        val doc = BrinkTranscriptPresentation.build(listOf(TranscriptCue(9000, 10000, "Later prose"), TranscriptCue(1000, 2000, "Earlier timing")))
        assertEquals(1, doc.activeCueAt(1500))
        assertEquals(0, doc.activeCueAt(9500))
        assertEquals("Later prose", doc.paragraphs.first().phrases.first().text)
    }
}
