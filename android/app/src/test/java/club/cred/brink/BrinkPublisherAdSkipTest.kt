package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkPublisherAdSkipTest {
    private val chapters = listOf(Chapter(0, "Intro"), Chapter(20_000, "Advertisement"), Chapter(50_000, "Interview"))
    @Test fun exactPublisherAdJumpsOnlyToNextContentAndRequiresMatchingCurrentBoundary() {
        assertEquals(50_000L, BrinkPublisherAdPolicy.target(chapters, 90_000, 90_000, 25_000, 20_000))
        assertNull(BrinkPublisherAdPolicy.target(chapters, 90_000, 90_000, 50_000, 20_000))
        assertNull(BrinkPublisherAdPolicy.target(chapters, 90_000, 91_001, 25_000, 20_000))
        assertNull(BrinkPublisherAdPolicy.target(chapters, 90_000, 90_000, 25_000, 0))
    }

    @Test fun neverInfersAdsFromSponsorDiscussionOrUnknownEnd() {
        assertFalse(BrinkPublisherAdPolicy.marked("How advertisements changed radio"))
        assertFalse(BrinkPublisherAdPolicy.marked("Sponsors"))
        assertNull(BrinkPublisherAdPolicy.target(chapters.take(2), 90_000, 90_000, 25_000, 20_000))
        assertNull(BrinkPublisherAdPolicy.target(chapters.dropLast(1) + Chapter(50_000, "Ad"),
            90_000, 90_000, 25_000, 20_000))
    }

    @Test fun automaticSpansUseTheManualChecks() {
        val episode = chapters + listOf(Chapter(60_000, "Ad"), Chapter(70_000, "Ad break"), Chapter(80_000, "Outro"),
            Chapter(85_000, "Ads"))
        // The ad before another ad and the trailing ad have no content chapter to land on.
        assertEquals(listOf(BrinkAdSpan(20_000, 50_000), BrinkAdSpan(70_000, 80_000)),
            BrinkPublisherAdPolicy.spans(episode, 90_000, 90_000))
        assertEquals(emptyList<BrinkAdSpan>(), BrinkPublisherAdPolicy.spans(episode, 90_000, 120_000))
        assertEquals(emptyList<BrinkAdSpan>(), BrinkPublisherAdPolicy.spans(
            listOf(Chapter(0, "Ad"), Chapter(400_000, "Interview")), 900_000, 900_000))
    }

    @Test fun automaticSkipJumpsEachAdOnceAndLeavesClearedChaptersAlone() {
        val auto = BrinkPublisherAdAutoSkip(listOf(BrinkAdSpan(20_000, 50_000), BrinkAdSpan(70_000, 80_000)))
        assertNull(auto.take(19_999, emptySet()))
        assertEquals(1L, auto.untilNext(19_999, emptySet()))
        assertEquals(BrinkAdSpan(20_000, 50_000), auto.take(20_100, emptySet()))
        // After Undo, or a seek back into it, the same ad plays.
        assertNull(auto.take(20_100, emptySet()))
        assertEquals(20_000L, auto.untilNext(50_000, emptySet()))
        assertNull(auto.take(79_500, emptySet()))
        assertNull(auto.take(72_000, setOf(70_000L)))
        assertNull(auto.untilNext(50_000, setOf(70_000L)))
        assertEquals(BrinkAdSpan(70_000, 80_000), auto.take(72_000, emptySet()))
        assertNull(auto.untilNext(72_000, emptySet()))
    }

    @Test fun oneUseUndoBoundToCurrentTransportSeekAndDeadline() {
        val undo = BrinkPublisherAdUndo()
        val replaced = undo.offer("episode-A/transport-1", 4, 20_000, 50_000, 1)
        val active = undo.offer("episode-B/transport-7", 5, 23_000, 46_000, 2)
        assertNull(undo.consume(replaced, "episode-B/transport-7", 5, 46_001, 3))
        assertEquals(23_000L, undo.consume(active, "episode-B/transport-7", 5, 46_001, 3))
        assertNull(undo.consume(active, "episode-B/transport-7", 5, 46_001, 3))
        assertNull(undo.consume(undo.offer("episode-A", 4, 20_000, 50_000, 1), "episode-A", 5, 50_001, 3))
        assertNull(undo.consume(undo.offer("episode-A", 4, 20_000, 50_000, 1), "episode-B", 4, 50_001, 3))
        assertNull(undo.consume(undo.offer("episode-A", 4, 20_000, 50_000, 0), "episode-A", 4, 29_000, 2))
        assertNull(undo.consume(undo.offer("episode-A", 4, 20_000, 50_000, 0), "episode-A", 4, 50_001, 10_000))
    }
}
