package club.cred.brink

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class BrinkInkContrastTest {
    @Test fun saturatedMidTonesTakeWhiteInk() {
        // Radiolab-like orange, a brick red and a magenta: black passed WCAG here but read poorly.
        listOf(Color(0xFFF15A22), Color(0xFFFF5A00), Color(0xFFD7263D), Color(0xFFC2185B)).forEach { surface ->
            assertEquals(surface.toString(), Color.White, BrinkArtworkTones.ink(surface))
            assertTrue(BrinkArtworkTones.perceptualContrast(Color.White, surface) > BrinkArtworkTones.perceptualContrast(Color.Black, surface))
            assertTrue(BrinkArtworkTones.readable(surface, Color.White))
        }
    }

    @Test fun lightAndBrightSurfacesKeepBlackInk() {
        listOf(Color.White, Color(0xFFF1F1F1), Color(0xFFFFD600), Color(0xFFFFE0CC), Color(0xFFB0B0B0), Color(0xFF8BD3E6))
            .forEach { assertEquals(it.toString(), Color.Black, BrinkArtworkTones.ink(it)) }
    }

    @Test fun darkSurfacesKeepWhiteInk() {
        listOf(Color.Black, Color(0xFF101010), Color(0xFF1A237E), Color(0xFF3E2723))
            .forEach { assertEquals(it.toString(), Color.White, BrinkArtworkTones.ink(it)) }
    }

    @Test fun everyInkIsReadable() {
        for (r in 0..255 step 17) for (g in 0..255 step 17) for (b in 0..255 step 17) {
            val surface = Color(r, g, b)
            val ink = BrinkArtworkTones.ink(surface)
            assertTrue("$r,$g,$b", BrinkArtworkTones.readable(surface, ink))
            // Black is only kept where it clears 4.5:1; anything less is a case for white.
            if (ink == Color.Black) assertTrue("$r,$g,$b", BrinkArtworkTones.contrast(surface, ink) >= 4.5f)
        }
    }

    @Test fun perceptualContrastMatchesApcaReferencePoints() {
        // Published APCA 0.0.98G values: black on white Lc 106, white on black Lc 108.
        assertEquals(106f, BrinkArtworkTones.perceptualContrast(Color.Black, Color.White), 1f)
        assertEquals(108f, BrinkArtworkTones.perceptualContrast(Color.White, Color.Black), 1f)
        assertEquals(0f, BrinkArtworkTones.perceptualContrast(Color(0xFF777777), Color(0xFF787878)), 0f)
    }
}
