package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkBottomChromePolicyTest {
    private fun policy() = BrinkBottomChromePolicy(56f, 24f)

    @Test fun downScrollAccumulatesConsumedDistanceAndCollapsesOnce() {
        val state = policy()
        assertNull(state.consume(0f, -20f, true))
        assertNull(state.consume(0f, -35f, true))
        assertEquals(true, state.consume(0f, -1f, true))
        repeat(100) { assertNull(state.consume(0f, -10f, true)) }
        assertTrue(state.compact)
    }
    @Test fun upScrollRestoresWithSmallerIndependentHysteresis() {
        val state = policy()
        state.consume(0f, -56f, true)
        assertNull(state.consume(0f, 23f, true))
        assertEquals(false, state.consume(0f, 1f, true))
        assertFalse(state.compact)
    }
    @Test fun reversalDiscardsEarlierDownwardDebt() {
        val state = policy()
        state.consume(0f, -40f, true)
        state.consume(0f, 4f, true)
        assertNull(state.consume(0f, -40f, true))
        assertFalse(state.compact)
        assertEquals(true, state.consume(0f, -16f, true))
    }
    @Test fun reversalWhileCompactDiscardsEarlierUpwardDebt() {
        val state = policy()
        state.consume(0f, -56f, true)
        state.consume(0f, 20f, true)
        state.consume(0f, -4f, true)
        assertNull(state.consume(0f, 20f, true))
        assertTrue(state.compact)
        assertEquals(false, state.consume(0f, 4f, true))
    }
    @Test fun programmaticScrollCannotAccumulateOrChangeMode() {
        val state = policy()
        repeat(100) { assertNull(state.consume(0f, -100f, false)) }
        assertFalse(state.compact)
        assertNull(state.consume(0f, -55f, true))
    }
    @Test fun horizontalAndUnconsumedScrollDoNotCollapseNavigation() {
        val state = policy()
        repeat(100) {
            assertNull(state.consume(-100f, -3f, true))
            assertNull(state.consume(0f, 0f, true))
        }
        assertFalse(state.compact)
    }
    @Test fun tinyJitterAndNonfiniteInputAreIgnored() {
        val state = policy()
        repeat(1000) { assertNull(state.consume(0f, -.1f, true)) }
        assertNull(state.consume(Float.NaN, -100f, true))
        assertNull(state.consume(0f, Float.NEGATIVE_INFINITY, true))
        assertFalse(state.compact)
    }
    @Test fun routeOrAccessibilityResetExpandsAndClearsOldDistance() {
        val state = policy()
        state.consume(0f, -56f, true)
        state.consume(0f, 15f, true)
        state.expand()
        assertFalse(state.compact)
        assertNull(state.consume(0f, -55f, true))
        assertEquals(true, state.consume(0f, -1f, true))
    }
    @Test fun userOriginFlingContinuesIntentButProgrammaticScrollDoesNot() {
        val state = policy()
        val origin = BrinkChromeGestureOrigin()
        origin.userScroll(0f, -10f)
        state.consume(0f, -10f, origin.acceptsConsumed(0f, -10f, userInput = true, sideEffect = false))
        origin.preFling(0f, -1000f)
        assertEquals(true, state.consume(0f, -46f, origin.acceptsConsumed(0f, -46f, userInput = false, sideEffect = true)))
        origin.reset() // onPostFling
        assertNull(state.consume(0f, 1000f, origin.acceptsConsumed(0f, 1000f, userInput = false, sideEffect = true)))
        assertTrue(state.compact)
    }
    @Test fun shortUpFlickRestoresNavigationThroughItsConsumedInertia() {
        val state = policy().apply { consume(0f, -56f, true) }
        val origin = BrinkChromeGestureOrigin()
        state.consume(0f, 10f, origin.acceptsConsumed(0f, 10f, userInput = true, sideEffect = false))
        origin.preFling(0f, 500f)
        assertEquals(false, state.consume(0f, 14f, origin.acceptsConsumed(0f, 14f, userInput = false, sideEffect = true)))
    }
    @Test fun horizontalFlingAndFlingWithoutUserOriginCannotDriveChrome() {
        val origin = BrinkChromeGestureOrigin()
        origin.preFling(0f, -1000f)
        assertFalse(origin.acceptsConsumed(0f, -100f, userInput = false, sideEffect = true))
        origin.userScroll(-100f, -1f)
        origin.preFling(-1000f, -1f)
        assertFalse(origin.acceptsConsumed(0f, -100f, userInput = false, sideEffect = true))
    }
    @Test fun routeOrExplicitExpansionRevokesInertialGestureLease() {
        val origin = BrinkChromeGestureOrigin()
        origin.userScroll(0f, -50f); origin.preFling(0f, -500f)
        assertTrue(origin.acceptsConsumed(0f, -100f, userInput = false, sideEffect = true))
        origin.reset()
        assertFalse(origin.acceptsConsumed(0f, -100f, userInput = false, sideEffect = true))
    }

    @Test fun sourcePlacementTravelsTheMeasuredFooterGapRatherThanAFixedNudge() {
        assertEquals(120f, brinkBottomChromeTravel(184f, 64f), 0f)
        assertEquals(240f, brinkBottomChromeTravel(368f, 128f), 0f)
        assertEquals(0f, brinkBottomChromeTravel(48f, 64f), 0f)
    }

    @Test fun firstStripFrameStartsBelowTheWindowAndStartsLiftingTheExistingNavigation() {
        val hidden = brinkStripPlacement(stripHeight = 96, navigationInset = 24, cornerOverdraw = 36, progress = 0f)
        assertEquals(0, hidden.navigationLift)
        assertEquals(-36, hidden.stripRise)
        val entering = brinkStripPlacement(stripHeight = 96, navigationInset = 24, cornerOverdraw = 36, progress = .5f)
        assertEquals(36, entering.navigationLift)
        assertEquals(30, entering.stripRise)
    }

    @Test fun settledStripMeetsTheNavigationWithTheSystemInsetCountedOnce() {
        for (inset in listOf(0, 24, 48)) {
            val stripHeight = 72 + inset
            val settled = brinkStripPlacement(stripHeight, inset, cornerOverdraw = 39, progress = 1.03f)
            assertEquals(72, settled.navigationLift)
            assertEquals(stripHeight, settled.stripRise)
            assertEquals(settled.stripRise, settled.navigationLift + inset)
        }
    }

}
