package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class BrinkArtworkTonesTest {
    private val covers = listOf(Color.Black, Color.White, Color.Red, Color.Blue,
        Color(0xFF009688), Color(0xFFFFCC33), Color(0xFF8B008B))

    @Test fun artworkBecomesWhitenedPastelWithReadableInkAndIndependentStroke() {
        for (cover in covers) {
            val swatch = BrinkArtworkTones.swatch(cover, emptyList())
            for (channel in listOf(swatch.background.red, swatch.background.green, swatch.background.blue)) {
                assertTrue("Pastel channels should remain pale", channel >= .64f)
            }
            val container = BrinkArtworkTones.controlContainer(swatch.background, swatch.accent)
            for (surface in listOf(swatch.background, swatch.accent, container)) {
                assertTrue(BrinkArtworkTones.contrast(surface, BrinkArtworkTones.ink(surface)) >= 4.5f)
            }
            assertTrue(BrinkArtworkTones.contrast(swatch.background, swatch.stroke) >= 3f)
            assertTrue(BrinkArtworkTones.contrast(swatch.background, swatch.accent) >= 3f)
            assertTrue(BrinkArtworkTones.contrast(container, swatch.accent) > 1.3f)
        }
    }

    @Test fun neutralArtworkAndLoadingFallbackDoNotInventMint() {
        for (cover in listOf(Color.Black, Color.White, Color.Gray)) {
            assertEquals(BrinkArtworkTones.neutral.background, BrinkArtworkTones.swatch(cover, emptyList()).background)
        }
        assertEquals(BrinkArtworkTones.neutral.background.red, BrinkArtworkTones.neutral.background.green, .001f)
    }
    @Test fun artworkRetainsASofterButMoreSaturatedDominantFamily() {
        for (cover in listOf(Color.Red, Color.Green, Color.Blue)) {
            val bg = BrinkArtworkTones.swatch(cover, emptyList()).background
            val high = maxOf(bg.red, bg.green, bg.blue)
            val low = minOf(bg.red, bg.green, bg.blue)
            assertEquals(.32f, (high - low) / high, .005f)
        }
    }
    @Test fun dominantSurfacesKeepFullArtworkColourWithReadableInk() {
        for (cover in covers) {
            val swatch = BrinkArtworkTones.swatch(cover, emptyList())
            val surface = BrinkArtworkTones.showBackground(swatch)
            assertEquals(cover, surface)
            assertTrue(BrinkArtworkTones.contrast(surface, BrinkArtworkTones.ink(surface)) >= 4.5f)
        }
        assertEquals(BrinkArtworkTones.neutral.background, BrinkArtworkTones.showBackground(BrinkArtworkTones.neutral))
        val whiteCover = BrinkArtworkTones.swatch(Color.Red, emptyList()).copy(dominant = Color.White)
        assertEquals(Color.White, BrinkArtworkTones.dominantBackground(whiteCover))
        assertEquals(BrinkArtworkTones.neutral.background, BrinkArtworkTones.dominantBackground(BrinkArtworkTones.neutral))
    }

    @Test fun secondaryControlsStayLighterInsteadOfBecomingDarkAccentButtons() {
        for (cover in covers) {
            val swatch = BrinkArtworkTones.swatch(cover, emptyList())
            val secondary = BrinkArtworkTones.controlContainer(swatch.background, swatch.accent)
            assertTrue(secondary.luminance() >= .28f)
            assertTrue(BrinkArtworkTones.contrast(secondary, BrinkArtworkTones.ink(secondary)) >= 4.5f)
            assertTrue(BrinkArtworkTones.contrast(secondary, swatch.accent) >= 1.3f)
        }
    }

    @Test fun carouselPlayFillAndInkPassContrastAgainstTheActualCard() {
        for (cover in covers + (0 until 360 step 5).map { Color.hsv(it.toFloat(), .8f, .8f) }) {
            val swatch = BrinkArtworkTones.swatch(cover, emptyList())
            val card = BrinkArtworkTones.carouselBackground(swatch)
            val fill = BrinkArtworkTones.actionFill(card, swatch.accent)
            assertTrue(BrinkArtworkTones.contrast(card, fill) >= 3f)
            assertTrue(BrinkArtworkTones.contrast(fill, BrinkArtworkTones.ink(fill)) >= 4.5f)
        }
    }

    @Test fun carouselUsesTheCoverColorWhenWhitePaperDominates() {
        val colored = BrinkArtworkTones.swatch(Color.White, listOf(Color(0xFFB33A72))).copy(dominant = Color(0xFFFAFAFA))
        assertEquals(colored.background, BrinkArtworkTones.carouselBackground(colored))
        assertTrue(colored.background.red > colored.background.green)

        val monochrome = BrinkArtworkTones.swatch(Color.White, listOf(Color.Black)).copy(dominant = Color.White)
        assertEquals(BrinkArtworkTones.neutral.background, BrinkArtworkTones.carouselBackground(monochrome))
        assertEquals(Color.Blue, BrinkArtworkTones.carouselBackground(colored.copy(dominant = Color.Blue)))
    }

    @Test fun contrastingSecondarySwatchesCannotHijackArtworkFamily() {
        for (cover in covers.filter { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) >= .04f }) {
            val plain = BrinkArtworkTones.swatch(cover, emptyList())
            assertEquals(plain, BrinkArtworkTones.swatch(cover, listOf(Color.Red, Color.Cyan, Color.Yellow)))
            // Same family preserves RGB channel ordering across light background, controls and stroke.
            val colors = listOf(plain.background, plain.accent, plain.stroke)
            for (a in 0..2) for (b in 0..2) {
                fun channels(c: Color) = listOf(c.red, c.green, c.blue)
                val reference = channels(colors[0])[a] - channels(colors[0])[b]
                for (color in colors.drop(1)) {
                    assertTrue(reference * (channels(color)[a] - channels(color)[b]) >= 0f)
                }
            }
        }
    }

    @Test fun neutralLetteringDoesNotSuppressTheCoversActualColour() {
        val cover = BrinkArtworkTones.swatch(Color.Gray, listOf(Color(0xFF666666), Color(0xFFD24E39)))
        assertTrue(cover.background.red > cover.background.green)
        assertTrue(cover.background.red > cover.background.blue)
        assertEquals(Color.Gray, BrinkArtworkTones.showBackground(cover))
        assertNotEquals(BrinkArtworkTones.neutral.background, cover.background)
    }

    @Test fun episodePlayFillUsesDominantArtworkAndReadableInkInBothModes() {
        val blueCover = BrinkArtworkTones.swatch(Color.Gray, listOf(Color.Red)).copy(dominant = Color.Blue)
        val neutralCover = BrinkArtworkTones.swatch(Color.Gray, emptyList()).copy(dominant = Color.White)
        val printedCover = BrinkArtworkTones.swatch(Color.White, listOf(Color.Red)).copy(dominant = Color.White)
        for (surface in listOf(Color.White, Color(0xFF171717))) {
            val blue = BrinkArtworkTones.episodePlayFill(blueCover, surface)
            val red = BrinkArtworkTones.episodePlayFill(printedCover, surface)
            val neutral = BrinkArtworkTones.episodePlayFill(neutralCover, surface)
            assertTrue(blue.blue > blue.red && blue.blue > blue.green)
            assertTrue(red.red > red.blue && red.red > red.green)
            assertEquals(neutral.red, neutral.blue, .001f)
            for (fill in listOf(blue, red, neutral)) {
                assertTrue(BrinkArtworkTones.contrast(surface, fill) >= 3f)
                assertTrue(BrinkArtworkTones.contrast(fill, BrinkArtworkTones.ink(fill)) >= 4.5f)
            }
        }
    }

    @Test fun monochromeAppRetainsContrastWithoutAColourCast() {
        for (dark in listOf(false, true)) {
            val colors = monochromeColors(dark)
            for (neutral in listOf(colors.background, colors.surface, colors.primaryContainer, colors.secondaryContainer)) {
                assertEquals(neutral.red, neutral.green, .001f)
                assertEquals(neutral.green, neutral.blue, .001f)
            }
            for ((fill, ink) in listOf(colors.primary to colors.onPrimary,
                colors.secondary to colors.onSecondary, colors.tertiary to colors.onTertiary,
                colors.background to colors.onBackground, colors.primaryContainer to colors.onPrimaryContainer)) {
                assertTrue(BrinkArtworkTones.contrast(fill, ink) >= 4.5f)
            }
        }
    }
}
