package club.cred.brink

import club.cred.brink.BrinkHeldSectionPolicy.Release
import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkHeldSectionPolicyTest {
    @Test fun shorterAnswerKeepsTheLoadingHeight() {
        assertEquals(900, BrinkHeldSectionPolicy.height(naturalPx = 700, tallestPx = 900, hold = 1f, released = false))
    }

    @Test fun noShowsKeepsTheWholeSection() {
        assertEquals(900, BrinkHeldSectionPolicy.height(naturalPx = 0, tallestPx = 900, hold = 1f, released = false))
    }

    @Test fun tallerAnswerIsNeverClipped() {
        assertEquals(960, BrinkHeldSectionPolicy.height(naturalPx = 960, tallestPx = 900, hold = 1f, released = false))
    }

    @Test fun collapseGivesUpOnlyTheExtraSpace() {
        assertEquals(800, BrinkHeldSectionPolicy.height(naturalPx = 700, tallestPx = 900, hold = .5f, released = false))
        assertEquals(700, BrinkHeldSectionPolicy.height(naturalPx = 700, tallestPx = 900, hold = 0f, released = false))
    }

    @Test fun springOvershootStaysBetweenContentAndHeldHeight() {
        assertEquals(700, BrinkHeldSectionPolicy.height(naturalPx = 700, tallestPx = 900, hold = -.08f, released = false))
        assertEquals(900, BrinkHeldSectionPolicy.height(naturalPx = 700, tallestPx = 900, hold = 1.1f, released = false))
    }

    @Test fun releasedSectionTakesItsContentHeight() {
        assertEquals(700, BrinkHeldSectionPolicy.height(naturalPx = 700, tallestPx = 900, hold = 1f, released = true))
    }

    @Test fun nothingGoesWhileTheAnswerIsPending() {
        assertEquals(Release.Keep, BrinkHeldSectionPolicy.release(pending = true, onScreen = false, scrolling = true, empty = false))
    }

    @Test fun offScreenSpaceGoesAtOnce() {
        assertEquals(Release.Now, BrinkHeldSectionPolicy.release(pending = false, onScreen = false, scrolling = false, empty = false))
        assertEquals(Release.Now, BrinkHeldSectionPolicy.release(pending = false, onScreen = false, scrolling = false, empty = true))
    }

    @Test fun onScreenSpaceStaysUntilTheListenerScrolls() {
        assertEquals(Release.Keep, BrinkHeldSectionPolicy.release(pending = false, onScreen = true, scrolling = false, empty = false))
        assertEquals(Release.Animate, BrinkHeldSectionPolicy.release(pending = false, onScreen = true, scrolling = true, empty = false))
    }

    @Test fun emptySectionOnScreenWaitsUntilItIsScrolledAway() {
        assertEquals(Release.Keep, BrinkHeldSectionPolicy.release(pending = false, onScreen = true, scrolling = true, empty = true))
    }
}
