package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkBackPolicyTest {
    @Test fun backWhileASearchEpisodeIsLoadingOnlyCancelsIt() {
        assertEquals(BrinkBackPolicy.Step.CancelEpisodeOpen,
            BrinkBackPolicy.step(openingEpisode = true, pageAboveShow = false, showId = null, episodeReturn = null))
        // Even over a show reached from an episode, the pending open is dropped first.
        val recorded = BrinkEpisodeReturn("episode", "show")
        assertEquals(BrinkBackPolicy.Step.CancelEpisodeOpen,
            BrinkBackPolicy.step(openingEpisode = true, pageAboveShow = false, showId = "show", episodeReturn = recorded))
    }

    @Test fun backFromAShowOpenedOnAnEpisodePageReturnsToTheEpisode() {
        val recorded = BrinkBackPolicy.opened("episode", before = null, after = "show")
        assertEquals(BrinkEpisodeReturn("episode", "show", null), recorded)
        assertEquals(BrinkBackPolicy.Step.ReturnToEpisode("episode", null),
            BrinkBackPolicy.step(openingEpisode = false, pageAboveShow = false, showId = "show", episodeReturn = recorded))
    }

    @Test fun returningToTheEpisodeRestoresTheShowThatWasUnderIt() {
        val recorded = BrinkBackPolicy.opened("episode", before = "first", after = "second")
        assertEquals(BrinkBackPolicy.Step.ReturnToEpisode("episode", "first"),
            BrinkBackPolicy.step(openingEpisode = false, pageAboveShow = false, showId = "second", episodeReturn = recorded))
    }

    @Test fun openingTheShowAlreadyUnderTheEpisodeRecordsNothing() {
        assertNull(BrinkBackPolicy.opened("episode", before = "show", after = "show"))
        assertNull(BrinkBackPolicy.opened("episode", before = null, after = null))
    }

    @Test fun pagesAboveTheShowCloseFirst() {
        val recorded = BrinkEpisodeReturn("episode", "show")
        assertEquals(BrinkBackPolicy.Step.PopPage,
            BrinkBackPolicy.step(openingEpisode = false, pageAboveShow = true, showId = "show", episodeReturn = recorded))
    }

    @Test fun theReturnIsDroppedOnceItsShowIsNoLongerOpen() {
        val recorded = BrinkEpisodeReturn("episode", "show")
        assertSame(recorded, BrinkBackPolicy.keep(recorded, "show"))
        assertNull(BrinkBackPolicy.keep(recorded, null))
        assertNull(BrinkBackPolicy.keep(recorded, "other"))
        assertEquals(BrinkBackPolicy.Step.PopPage,
            BrinkBackPolicy.step(openingEpisode = false, pageAboveShow = false, showId = "other", episodeReturn = recorded))
        // Tab roots keep their own Back: nothing recorded, nothing pending.
        assertEquals(BrinkBackPolicy.Step.PopPage,
            BrinkBackPolicy.step(openingEpisode = false, pageAboveShow = false, showId = null, episodeReturn = null))
    }
}
