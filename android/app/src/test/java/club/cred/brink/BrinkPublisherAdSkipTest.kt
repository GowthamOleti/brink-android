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
