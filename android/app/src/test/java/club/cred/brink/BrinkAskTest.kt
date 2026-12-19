package club.cred.brink

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrinkAskTest {
    private val doc = BrinkTranscriptPresentation.build(listOf(
        TranscriptCue(100, 1000, "An introduction."),
        TranscriptCue(1200, 2200, "Solar panels are affordable."),
        TranscriptCue(8000, 9000, "Solar panels store energy in batteries."),
        TranscriptCue(15000, 17000, "The surprise ending."),
    ))

    @Test fun quoteUsesMatchingCueAndDoesNotGuessMissingTimes() {
        val matches = BrinkAsk.select(doc, "What is affordable?", false, null, null, false)
        assertEquals(1200L, matches.single().startMs)
        val plain = BrinkTranscriptPresentation.build(listOf(TranscriptCue(-1, -1, "A different planet.")))
        assertNull(BrinkAsk.select(plain, "planet", false, null, null, false).single().startMs)
    }

    @Test fun spoilerBoundaryAppliesToSummaryAndQuestion() {
        assertTrue(BrinkAsk.select(doc, "batteries", false, null, 1500, false).isEmpty())
        val early = BrinkAsk.select(doc, "Summary", true, null, 1100, false)
        assertEquals("An introduction.", early.single().text)
        assertTrue(BrinkAsk.select(doc, "Summary", true, null, 0, false).isEmpty())
    }

    @Test fun localFallbackAndFollowUp() = runBlocking {
        val first = BrinkAsk.ask(doc, "Solar energy", false, null, null, false, false)
        assertNull(first.answer)
        assertEquals(8000L, first.sources.first().startMs)
        val follow = BrinkAsk.ask(doc, "Why?", false, first, null, false, false)
        assertEquals(first.sources.first(), follow.sources.first())
        assertTrue(BrinkAsk.prompt("Why?", false, first, follow.sources).contains("Solar energy"))
        assertTrue(BrinkAsk.select(doc, "volcano", false, null, null, false).isEmpty())
    }

    @Test fun generatedTextCannotChangeSeekTargetsAndFailureKeepsEvidence() = runBlocking {
        val answer = BrinkAsk.ask(doc, "Solar energy", false, null, null, false, true) { prompt ->
            assertTrue(prompt.contains("batteries"))
            "At 59:59 the speaker discusses batteries."
        }
        assertTrue(answer.answer!!.contains("59:59"))
        assertEquals(8000L, answer.sources.first().startMs)
        val failed = BrinkAsk.ask(doc, "Solar energy", false, null, null, false, true) { error("Busy") }
        assertNull(failed.answer)
        assertEquals(answer.sources, failed.sources)
        assertTrue(BrinkAsk.select(doc, "volcano", false, answer, null, false).isEmpty())
    }

    @Test fun sourcesAreBoundedAndMaskedBeforePrompting() {
        val large = BrinkTranscriptPresentation.build(List(1000) {
            TranscriptCue(it * 5000L, it * 5000L + 1000, "Example shit number $it.")
        })
        val summary = BrinkAsk.select(large, "Summary", true, null, null, true)
        assertEquals(6, summary.size)
        assertTrue(summary.last().startMs!! > 4000000)
        assertFalse(BrinkAsk.prompt("Summary", true, null, summary).contains("shit"))
        assertEquals(4, BrinkAsk.select(large, "Example", false, null, null, false).size)
    }
}
