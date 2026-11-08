package club.cred.brink

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class BrinkHomeBackdropPolicyTest {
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
