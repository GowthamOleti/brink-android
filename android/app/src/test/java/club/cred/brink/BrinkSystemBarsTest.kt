package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

/** Android 8–9 navigation icons always contrast with the scrim band behind them. */
class BrinkSystemBarsTest {
    private fun contrasts(scrim: Color, darkIcons: Boolean) = (scrim.copy(alpha = 1f).luminance() > .179f) == darkIcons

    @Test fun lightIconsOnADarkPageGetADarkBand() {
        val scrim = brinkLegacyNavigationScrimColor(Color(0xFF101010), darkIcons = false)
        assertTrue(contrasts(scrim, darkIcons = false))
        assertEquals(.9f, scrim.alpha, .01f)
    }

    @Test fun lightIconsForcedOverALightPageStillGetADarkBand() {
        // The player strip forces light icons even when the page itself is light.
        assertTrue(contrasts(brinkLegacyNavigationScrimColor(Color.White, darkIcons = false), darkIcons = false))
    }

    @Test fun darkIconsOnAnArtworkColouredLightPageKeepThePageColour() {
        val page = Color(0xFFE8D5F5)
        val scrim = brinkLegacyNavigationScrimColor(page, darkIcons = true)
        assertEquals(page.copy(alpha = .9f), scrim)
        assertTrue(contrasts(scrim, darkIcons = true))
    }

    @Test fun darkIconsForcedOverADarkPageGetALightBand() {
        assertTrue(contrasts(brinkLegacyNavigationScrimColor(Color(0xFF202020), darkIcons = true), darkIcons = true))
    }
}
