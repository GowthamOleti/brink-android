package club.cred.brink

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class BrinkHomeBackdropPolicyTest {
    @Test fun titleContrastCanDifferFromStatusIconsOnDarkArtwork() {
        fun darkInk(y: Float, dark: Boolean) = BrinkHomeBackdropPolicy.darkInk(
            BrinkHomeBackdropPolicy.topColor(Color(0xFF658B72), dark, if (dark) Color.Black else Color.White,
                y, 800f, 140f))
        assertTrue(darkInk(0f, true))
        assertFalse(darkInk(100f, true))
        assertTrue(darkInk(100f, false))
    }

    private val first = Color(0xFF3366CC)
    private val second = Color(0xFFCC3366)
    private val standIn = Color(0xFF66CC33)

    @Test fun placeholdersAndShowCoverStandInsNeverReplaceACardsOwnSampleInLightOrDark() {
        val own = BrinkHomeBackdropPolicy.merge(null, first, ownCover = true)
        assertEquals(BrinkHomeBackdropPolicy.HeroColor(first, true), own)
        // A recomposed or re-entered card starts from the theme's placeholder, then its show cover.
        assertEquals(own, BrinkHomeBackdropPolicy.merge(own, BrinkArtworkTones.neutral.background, ownCover = false))
        assertEquals(own, BrinkHomeBackdropPolicy.merge(own, BrinkArtworkTones.neutralDark.background, ownCover = false))
        assertEquals(own, BrinkHomeBackdropPolicy.merge(own, standIn, ownCover = false))
        // Nothing known yet: a placeholder adds nothing, a stand-in is provisional, the own sample replaces it.
        assertNull(BrinkHomeBackdropPolicy.merge(null, BrinkArtworkTones.neutralDark.background, ownCover = false))
        val provisional = BrinkHomeBackdropPolicy.merge(null, standIn, ownCover = false)
        assertEquals(BrinkHomeBackdropPolicy.HeroColor(standIn, false), provisional)
        assertEquals(BrinkHomeBackdropPolicy.HeroColor(second, true), BrinkHomeBackdropPolicy.merge(provisional, second, ownCover = true))
        // A monochrome cover is known too, and keeps the canvas.
        assertEquals(BrinkHomeBackdropPolicy.HeroColor(Color.Transparent, true),
            BrinkHomeBackdropPolicy.merge(provisional, Color(0xFF202020), ownCover = true))
    }
    @Test fun settledCardKeepsThePreviousColourUntilItsOwnIsKnownThenItsStandInOrTheCanvas() {
        fun target(card: BrinkHomeBackdropPolicy.HeroColor?, holding: Boolean) = BrinkHomeBackdropPolicy.target(card, first, holding)
        assertEquals(first, target(null, holding = true))
        assertEquals(first, target(BrinkHomeBackdropPolicy.HeroColor(standIn, false), holding = true))
        assertEquals(second, target(BrinkHomeBackdropPolicy.HeroColor(second, true), holding = true))
        assertEquals(Color.Transparent, target(BrinkHomeBackdropPolicy.HeroColor(Color.Transparent, true), holding = true))
        assertEquals(standIn, target(BrinkHomeBackdropPolicy.HeroColor(standIn, false), holding = false))
        assertEquals(Color.Transparent, target(null, holding = false))
        assertEquals(Color.Transparent, BrinkHomeBackdropPolicy.conditioned(Color.Transparent))
        assertEquals(BrinkHomeBackdropPolicy.balanced(Color.Blue), BrinkHomeBackdropPolicy.conditioned(Color.Blue))
    }
    @Test fun aFirstSeenCardMovesTheBackdropOnceAndSideCardsNeverMoveIt() {
        val state = BrinkHomeBackdropState()
        state.selectHero("a"); state.publishHeroColor("a", first, ownCover = true)
        assertEquals(first, state.targetColor)
        val targets = mutableListOf<Color>()
        state.selectHero("b"); targets += state.targetColor
        state.publishHeroColor("b", BrinkArtworkTones.neutralDark.background, ownCover = false); targets += state.targetColor
        state.publishHeroColor("b", standIn, ownCover = false); targets += state.targetColor
        state.publishHeroColor("b", second, ownCover = true); targets += state.targetColor
        assertEquals(listOf(first, first, first, second), targets)
        // The card beside it recomposing or loading again leaves the settled colour alone.
        state.publishHeroColor("a", BrinkArtworkTones.neutral.background, ownCover = false)
        state.publishHeroColor("c", standIn, ownCover = false)
        assertEquals(second, state.targetColor)
        // Swiping back is immediate, settling on the same card again changes nothing.
        state.selectHero("a"); assertEquals(first, state.targetColor)
        state.selectHero("a"); assertEquals(first, state.targetColor)
        // An emptied carousel holds, then leaves the canvas.
        state.selectHero(null); assertEquals(first, state.targetColor)
        state.stopHolding(null); assertEquals(Color.Transparent, state.targetColor)
    }
    @Test fun aCoverThatNeverLoadsShowsItsStandInOnlyAfterItsOwnHold() {
        val state = BrinkHomeBackdropState()
        state.selectHero("a"); state.publishHeroColor("a", first, ownCover = true)
        state.selectHero("b"); state.publishHeroColor("b", standIn, ownCover = false)
        assertEquals(first, state.targetColor)
        state.stopHolding("a")
        assertEquals(first, state.targetColor)
        state.stopHolding("b")
        assertEquals(standIn, state.targetColor)
        state.publishHeroColor("b", second, ownCover = true)
        assertEquals(second, state.targetColor)
    }
    @Test fun expansionSupportsSingleCardAndClampsInvalidGeometry() {
        assertEquals(0f, BrinkHomeBackdropPolicy.expansion(10f, 10f, 100f), 0f)
        assertEquals(.5f, BrinkHomeBackdropPolicy.expansion(55f, 10f, 100f), 0f)
        assertEquals(1f, BrinkHomeBackdropPolicy.expansion(100f, 100f, 100f), 0f)
        assertEquals(0f, BrinkHomeBackdropPolicy.expansion(Float.NaN, 0f, 100f), 0f)
    }
    @Test fun darkConditioningMatchesIosSaturationAndBrightnessLimits() {
        val red = BrinkHomeBackdropPolicy.balanced(Color.Red)
        assertEquals(.72f, red.red, .005f)
        assertEquals(.0864f, red.green, .005f); assertEquals(.0864f, red.blue, .005f)
        val black = BrinkHomeBackdropPolicy.balanced(Color.Black)
        assertEquals(.24f, black.red, .005f)
        assertEquals(.1632f, black.green, .005f)
        val grey = BrinkHomeBackdropPolicy.balanced(Color(.5f, .5f, .5f))
        assertEquals(.51f, grey.red, .01f)
        assertTrue(grey.green < grey.red)
    }
    @Test fun darkGradientUsesExactIosRampLocationsAndFadesToCanvasWithoutASeam() {
        val base = BrinkHomeBackdropPolicy.balanced(Color.Blue)
        val palette = BrinkHomeBackdropPolicy.palette(base, true, Color.Black)
        assertEquals(listOf(0f, .42f, .74f, .98f), palette.main.map { it.position })
        assertEquals(listOf(0f, .48f, .88f), palette.wash.map { it.position })
        assertEquals(0f, palette.main.last().color.alpha, 0f)
        assertEquals(Color.Black, BrinkHomeBackdropPolicy.topColor(base, true, Color.Black, 800f, 800f, 140f))
    }
    @Test fun lightThemeRetainsAVisiblePastelArtworkWashAndReadableBlackInk() {
        val base = BrinkHomeBackdropPolicy.balanced(Color.Blue)
        val top = BrinkHomeBackdropPolicy.topColor(base, false, Color.White, 0f, 800f, 140f)
        assertTrue(top.blue > top.red + .05f); assertTrue(top.red > .7f)
        assertTrue(BrinkHomeBackdropPolicy.darkInk(top))
        assertEquals(1f, top.alpha, 0f)
    }
    @Test fun actualScrolledTopColorDeterminesStatusInkRatherThanArtworkOrThemeAlone() {
        val green = BrinkHomeBackdropPolicy.balanced(Color.Green)
        val atTop = BrinkHomeBackdropPolicy.topColor(green, true, Color.Black, 0f, 800f, 140f)
        val pastDecoration = BrinkHomeBackdropPolicy.topColor(green, true, Color.Black, Float.POSITIVE_INFINITY, 800f, 140f)
        assertTrue(BrinkHomeBackdropPolicy.darkInk(atTop))
        assertFalse(BrinkHomeBackdropPolicy.darkInk(pastDecoration))
    }
    @Test fun pullDownAndDeepRestoredOffsetsKeepFiniteClippedLayerGeometry() {
        assertEquals(-140f, BrinkHomeBackdropPolicy.translation(-50f, 140f, 800f), 0f)
        assertEquals(-240f, BrinkHomeBackdropPolicy.translation(100f, 140f, 800f), 0f)
        assertEquals(-800f, BrinkHomeBackdropPolicy.translation(Float.POSITIVE_INFINITY, 140f, 800f), 0f)
        assertEquals(Color.White, BrinkHomeBackdropPolicy.topColor(Color.Transparent, false, Color.White, 0f, 800f, 140f))
    }
}
