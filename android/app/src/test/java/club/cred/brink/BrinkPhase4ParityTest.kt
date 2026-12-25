package club.cred.brink

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class BrinkPhase4ParityTest {

    @Test
    fun moreSheetColorsStayMonochromeInSimpleMode() {
        val artworkScheme = monochromeColors(dark = true).copy(
            background = Color(0xFF3A1F5D),
            primary = Color(0xFFFF4D6D),
        )
        assertEquals(monochromeColors(dark = true), brinkPlayerMoreSheetColors(artworkScheme, dark = true, simpleMode = true))
        assertEquals(monochromeColors(dark = false), brinkPlayerMoreSheetColors(artworkScheme, dark = false, simpleMode = true))
    }

    @Test
    fun moreSheetColorsMatchDarkAndLightArtworkWithNeutralInkAndSeparatedCards() {
        val darkArt = Color(0xFF231942)
        val saturatedAccent = Color(0xFFFF3366)
        val darkResolved = brinkPlayerMoreSheetColors(
            playerScheme = monochromeColors(dark = true).copy(background = darkArt, primary = saturatedAccent),
            dark = true,
            simpleMode = false,
        )
        assertEquals(darkArt, darkResolved.background)
        assertEquals(darkArt, darkResolved.surface)
        assertNotEquals(darkResolved.surface, darkResolved.surfaceContainerHigh)
        assertEquals(Color.White, darkResolved.onSurface)
        assertEquals(Color.White, darkResolved.primary)
        assertEquals(darkArt, darkResolved.onPrimary)

        val lightArt = Color(0xFFF3E8EE)
        val lightResolved = brinkPlayerMoreSheetColors(
            playerScheme = monochromeColors(dark = false).copy(background = lightArt, primary = saturatedAccent),
            dark = false,
            simpleMode = false,
        )
        assertEquals(lightArt, lightResolved.background)
        assertEquals(lightArt, lightResolved.surface)
        assertNotEquals(lightResolved.surface, lightResolved.surfaceContainerHigh)
        assertEquals(Color.Black, lightResolved.onSurface)
        assertEquals(Color.Black, lightResolved.primary)
        assertEquals(lightArt, lightResolved.onPrimary)
    }
}
