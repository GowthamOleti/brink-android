package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class BrinkTranscriptSearchTest {
    private fun document(vararg cues: TranscriptCue) = BrinkTranscriptPresentation.build(cues.toList())

    @Test fun findsCaseInsensitiveProseWithExactRenderedOffsetsAndPublisherClock() {
        val doc = document(TranscriptCue(100, 200, "Hello world."), TranscriptCue(300, 400, "WORLD again."))
        val result = BrinkTranscriptSearch.find(doc, " world ")
        assertEquals(2, result.matches.size)
        assertEquals(listOf(100L, 300L), result.matches.map { it.startMs })
        for (match in result.matches) {
            val text = doc.paragraphs[match.paragraph].phrases.joinToString(" ") { it.text }
            assertEquals("world", text.substring(match.start, match.endExclusive).lowercase())
        }
    }

    @Test fun phraseBoundaryMatchUsesStartingPublisherCueWithoutInventingTiming() {
        val doc = document(TranscriptCue(1000, 2000, "find this"), TranscriptCue(2000, 3000, "across phrases"))
        val match = BrinkTranscriptSearch.find(doc, "this across").matches.single()
        assertEquals(0, match.cueIndex)
        assertEquals(1000L, match.startMs)
        assertEquals(0, match.paragraph)
    }

    @Test fun longCueSplitIntoParagraphsKeepsCorrectSourceCueIdentity() {
        val doc = document(TranscriptCue(1000, 2000, "before ".repeat(100) + "needle"))
        val match = BrinkTranscriptSearch.find(doc, "needle").matches.single()
        assertTrue(match.paragraph > 0)
        assertEquals(0, match.cueIndex)
        assertEquals(1000L, match.startMs)
    }

    @Test fun untimedTranscriptStillSearchesWithoutFabricatedSeekPosition() {
        val doc = document(TranscriptCue(-1, -1, "A quiet chapter."))
        val match = BrinkTranscriptSearch.find(doc, "quiet").matches.single()
        assertNull(match.startMs)
    }

    @Test fun capsMatchesAndReportsMoreOnlyWhenAnotherMatchExists() {
        val exact = document(TranscriptCue(0, 1, "word ".repeat(1000)))
        val extra = document(TranscriptCue(0, 1, "word ".repeat(1001)))
        assertEquals(1000, BrinkTranscriptSearch.find(exact, "word").matches.size)
        assertFalse(BrinkTranscriptSearch.find(exact, "word").hasMore)
        assertTrue(BrinkTranscriptSearch.find(extra, "word").hasMore)
    }

    @Test fun cancellationStopsLargeSearchBeforeReturningPartialResults() {
        val doc = document(TranscriptCue(0, 1, "word ".repeat(1000)))
        var checks = 0
        try {
            BrinkTranscriptSearch.find(doc, "word") { if (++checks > 5) throw CancellationException() }
            fail("Expected cancellation")
        } catch (_: CancellationException) { assertEquals(6, checks) }
    }

    @Test fun navigationWrapsAndEmptyQueryDoesNotAllocateMatches() {
        val doc = document(TranscriptCue(0, 1, "nothing"))
        assertTrue(BrinkTranscriptSearch.find(doc, "  ").matches.isEmpty())
        assertEquals(2, BrinkTranscriptSearch.next(0, 3, -1))
        assertEquals(0, BrinkTranscriptSearch.next(2, 3, 1))
        assertEquals(0, BrinkTranscriptSearch.next(1, 0, 1))
        assertEquals(120, BrinkTranscriptSearch.query("x".repeat(121)).length)
    }

    @Test fun unicodeMatchOffsetsDoNotShiftFollowingSurrogatePairs() {
        val doc = document(TranscriptCue(0, 10, "🎧 café CAFÉ"))
        val matches = BrinkTranscriptSearch.find(doc, "café").matches
        assertEquals(listOf(3, 8), matches.map { it.start })
        assertEquals(listOf(7, 12), matches.map { it.endExclusive })
    }
}
