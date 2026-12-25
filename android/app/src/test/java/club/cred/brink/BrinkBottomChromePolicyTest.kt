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

    @Test fun everyTabTravelsContinuouslyIntoTheSameShortcutInEitherLayout() {
        for (besidePlayer in listOf(false, true)) {
            for (start in listOf(32f, 98f, 164f, 230f, 296f)) {
                var last = start
                for (step in 0..100) {
                    val fraction = brinkChromeTabFraction(step / 100f, besidePlayer)
                    val center = brinkChromeTabCenter(start, 64f, fraction)
                    assertTrue(center in 32f..last)
                    assertTrue(last - center < 9f)
                    last = center
                }
                assertEquals(32f, last, 0f)
            }
        }
        assertTrue(brinkChromeTabFraction(.5f) > 0f)
        assertEquals(.5f, brinkChromeTabFraction(.5f, besidePlayer = false), 0f)
    }

    @Test fun playerAndNavigationStaySeparateThroughCollapseAndReversal() {
        val diameter = BrinkChromeHeight.value
        val gap = BrinkSpacing.space100.value
        val inset = BrinkChromeInset.value
        val expanded = diameter + gap * 2 + BrinkSpacing.space50.value
        assertEquals(64f, diameter, 0f)
        assertEquals(1f, brinkChromeTabFraction(0f), 0f)
        assertEquals(0f, brinkChromeTabFraction(1f), 0f)
        assertEquals(0f, brinkChromeSideProgress(0f), 0f)
        assertEquals(1f, brinkChromeSideProgress(1f), 0f)
        assertEquals(expanded, brinkChromePlayerBottom(expanded, gap, 0f), 0f)
        assertEquals(gap, brinkChromePlayerBottom(expanded, gap, 1f), 0f)
        for (width in listOf(280f, 320f, 412f, BrinkLayout.CHROME_MAX.value)) {
            val available = width - 2 * inset
            for (step in 0..100) {
                val t = step / 100f
                // The two pills touch if the distance between the nearest cap centres
                // drops below their shared diameter. A reversal follows the same positions.
                val navigation = (available - diameter) * brinkChromeTabFraction(t)
                val player = (diameter + gap) * brinkChromeSideProgress(t)
                val dx = (player - navigation).coerceAtLeast(0f)
                val dy = brinkChromePlayerBottom(expanded, gap, t) - gap
                assertTrue("width=$width t=$t", dx * dx + dy * dy >= diameter * diameter)
            }
        }
    }

    @Test fun largeAddButtonWaitsForHorizontalSpaceBesideCollapsingTabs() {
        val available = 280f - 2 * BrinkChromeInset.value
        val diameter = BrinkChromeHeight.value
        val tabHeight = diameter + 16f
        for (step in 0..100) {
            val t = step / 100f
            val drop = brinkCreateButtonDrop(t, false, tabHeight, tabHeight, 72f)
            val width = diameter + (available - diameter) * brinkChromeTabFraction(t, besidePlayer = false)
            assertTrue("t=$t", drop <= 16f || available - width >= 96f)
        }
        assertEquals(tabHeight, brinkCreateButtonDrop(1f, false, tabHeight, tabHeight, 72f), 0f)
    }

    @Test fun addButtonFollowsInlinePlayerWithoutJumpWhenScaffoldReleasesRow() {
        for (step in 0..100) {
            val t = step / 100f
            val drop = brinkCreateButtonDrop(t, true, 152f, 80f, 72f)
            assertEquals(72f * t * t * t, drop, .001f)
            // On reversal the scaffold may still report the compact height.
            val compactDrop = brinkCreateButtonDrop(t, true, 80f, 80f, 72f)
            assertEquals(152f - drop, 80f - compactDrop, .001f)
        }
        val before = 152f - brinkCreateButtonDrop(1f, true, 152f, 80f, 72f)
        val after = 80f - brinkCreateButtonDrop(1f, true, 80f, 80f, 72f)
        assertEquals(80f, before, 0f)
        assertEquals(before, after, 0f)
    }

    @Test fun stripUsesPhysicalPixelsAndKeepsAsymmetricAndSquareCorners() {
        val corners = BrinkStripCorners(48, 149).fit(1080)
        assertEquals(48, corners.left)
        assertEquals(149, corners.right)
        assertEquals(149, corners.overdraw)
        assertEquals(BrinkStripCorners(0, 74), BrinkStripCorners(0, 74).fit(1080))
        assertEquals(0, BrinkStripCorners(0, 0).fit(1080).overdraw)
    }

    @Test fun stripAnimationClearsTheLargerDrawnCornerAfterResize() {
        val corners = BrinkStripCorners(149, 48).fit(200)
        assertEquals(BrinkStripCorners(100, 48), corners)
        assertEquals(-100, brinkStripPlacement(96, 24, corners.overdraw, 0f).stripRise)
        assertEquals(96, brinkStripPlacement(96, 24, corners.overdraw, 1f).stripRise)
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
