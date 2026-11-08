package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkTranscriptWordTimingTest {
    @Test fun nestedWordTimingWinsOverParagraphTimingAndDoesNotDuplicateText() {
        val cues = BrinkRepository.parseTranscript("""{"segments":[{"start":1,"end":4,"text":"Hello world","words":[{"start":1.1,"end":1.4,"word":"Hello"},{"start":2.2,"end":2.7,"punctuated_word":"world!"}]}]}""")
        assertEquals(listOf(TranscriptCue(1100,1400,"Hello"), TranscriptCue(2200,2700,"world!")), cues)
        val doc = BrinkTranscriptPresentation.build(cues)
        assertEquals(0, doc.activeCueAt(1200)); assertEquals(-1, doc.activeCueAt(1500)); assertEquals(1, doc.activeCueAt(2300))
    }
    @Test fun topLevelWordsAndMillisecondCacheRoundtripKeepExactClocks() {
        assertEquals(listOf(TranscriptCue(1234,1456,"Word")), BrinkRepository.parseTranscript("""{"words":[{"startMs":1234,"endMs":1456,"text":"Word"}]}"""))
    }
    @Test fun incompleteWordTimingPreservesReadableParentCue() {
        assertEquals(listOf(TranscriptCue(1000,4000,"Hello world")), BrinkRepository.parseTranscript("""[{"start":1,"end":4,"text":"Hello world","words":[{"word":"Hello"},{"word":"world"}]}]"""))
    }
    @Test fun vttInlineWordMarkersPreserveRealGapsAndTimestamps() {
        val cues = BrinkRepository.parseTranscript("WEBVTT\n\n00:00:01.000 --> 00:00:03.000\nHello <00:00:01.500><c>world</c><00:00:02.000> again\n")
        assertEquals(listOf(TranscriptCue(1000,1500,"Hello"),TranscriptCue(1500,2000,"world"),TranscriptCue(2000,3000,"again")), cues)
    }
    @Test fun phraseOnlySubtitlesNeverInventWordAlignment() {
        assertEquals(listOf(TranscriptCue(1000,3000,"Two words")), BrinkRepository.parseTranscript("00:00:01.000 --> 00:00:03.000\nTwo words\n"))
    }
}
