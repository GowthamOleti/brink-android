package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import kotlin.math.abs
import org.junit.Assert.*
import org.junit.Test

class BrinkArtworkTonesTest {
    private val covers = listOf(Color.Black, Color.White, Color.Red, Color.Blue,
        Color(0xFF009688), Color(0xFFFFCC33), Color(0xFF8B008B))
    private val pink = Color(0xFFF422A4)

    private fun sample(color: Color) = sample(listOf(color))

    private fun sample(colors: List<Color>): BrinkArtworkSwatch = requireNotNull(
        BrinkArtworkTones.sample(IntArray(colors.size) { colors[it].toArgb() }, colors.size, 1, 1f),
    )

    @Test fun miniPlayerButtonContrastsAgainstTheBarAndKeepsCoverColorWhenPossible() {
        for (surface in covers + Color.Gray) for (cover in covers + pink) {
            val fill = BrinkArtworkTones.miniPlayerFill(surface, cover, pink)
            assertTrue(BrinkArtworkTones.contrast(surface, fill) >= 3f)
            assertTrue(BrinkArtworkTones.readable(fill, BrinkArtworkTones.ink(fill)))
        }
        assertEquals(pink, BrinkArtworkTones.miniPlayerFill(Color.Black, pink, Color.Blue))
        assertEquals(pink, BrinkArtworkTones.miniPlayerFill(Color.Black, Color.White, pink))
    }

    @Test fun darkEpisodeCardsFollowDominantHueAndKeepReadableInk() {
        val base = monochromeColors(true)
        assertEquals(base.surfaceContainerLow, brinkDarkEpisodeCardColors(null, base).background)
        for (cover in covers + pink) {
            val palette = brinkDarkEpisodeCardColors(sample(cover), base)
            val surface = palette.background
            if (cover == Color.Black || cover == Color.White) assertEquals(base.surfaceContainerLow, surface)
            else assertEquals(BrinkArtworkTones.hue(cover), BrinkArtworkTones.hue(surface), 1f)
            assertTrue(BrinkArtworkTones.contrast(surface, palette.onSurface) >= 4.5f)
            assertTrue(BrinkArtworkTones.contrast(surface, palette.onSurfaceVariant) >= 4.5f)
            assertTrue(BrinkArtworkTones.contrast(surface, palette.primary) >= 3f)
            assertTrue(BrinkArtworkTones.readable(palette.primary, palette.onPrimary))
            assertTrue(BrinkArtworkTones.readable(palette.secondaryContainer, palette.onSecondaryContainer))
        }
    }

    @Test fun darkEpisodeCardsRecoverColorFromArtworkWithNeutralMargins() {
        val base = monochromeColors(true)
        for (margin in listOf(Color.Black, Color.White, Color.Gray)) {
            val cover = sample(List(8) { margin } + listOf(pink, pink))
            assertEquals(margin, cover.dominant)
            val palette = brinkDarkEpisodeCardColors(cover, base)
            assertEquals(BrinkArtworkTones.hue(pink), BrinkArtworkTones.hue(palette.background), 1.5f)
            assertTrue(BrinkArtworkTones.contrast(palette.background, palette.onSurfaceVariant) >= 4.5f)
            assertEquals(base.surfaceContainerLow, brinkDarkEpisodeCardColors(sample(margin), base).background)
        }
    }

    @Test fun darkEpisodeCardsPreserveMutedDominantHueOverBrighterAccents() {
        val lavender = Color(0xFFE1DBF0)
        val cover = sample(List(7) { lavender } + List(3) { Color.Red })
        val surface = brinkDarkEpisodeCardColors(cover, monochromeColors(true)).background
        assertEquals(BrinkArtworkTones.hue(lavender), BrinkArtworkTones.hue(surface), 2f)
        assertTrue(surface.blue - surface.green >= .08f)
    }

    @Test fun artworkBecomesWhitenedPastelWithReadableInkAndIndependentStroke() {
        for (cover in covers) {
            val swatch = sample(cover)
            for (channel in listOf(swatch.background.red, swatch.background.green, swatch.background.blue)) {
                assertTrue("Pastel channels should remain pale", channel >= .64f)
            }
            val container = BrinkArtworkTones.controlContainer(swatch.background)
            for (surface in listOf(swatch.background, swatch.accent, container)) {
                assertTrue(BrinkArtworkTones.readable(surface, BrinkArtworkTones.ink(surface)))
            }
            assertTrue(BrinkArtworkTones.contrast(swatch.background, swatch.stroke) >= 3f)
            assertTrue(BrinkArtworkTones.contrast(swatch.background, swatch.accent) >= 3f)
            assertTrue(BrinkArtworkTones.contrast(container, swatch.accent) > 1.3f)
        }
    }

    @Test fun monochromeAndNearNeutralCoversKeepNeutralButtons() {
        for (cover in listOf(Color.Black, Color.White, Color.Gray, Color(0xFF89858E))) {
            val swatch = sample(cover)
            assertEquals(BrinkArtworkTones.neutral.background, swatch.background)
            assertNull(swatch.playerAmbient)
            val playFill = brinkPlayerPlayColor(swatch)
            assertEquals(playFill.red, playFill.green, .001f)
            assertEquals(playFill.green, playFill.blue, .001f)
        }
    }
    @Test fun artworkRetainsASofterButMoreSaturatedDominantFamily() {
        for (cover in listOf(Color.Red, Color.Green, Color.Blue)) {
            val bg = sample(cover).background
            val high = maxOf(bg.red, bg.green, bg.blue)
            val low = minOf(bg.red, bg.green, bg.blue)
            assertEquals(.32f, (high - low) / high, .005f)
        }
    }
    @Test fun dominantSurfacesKeepFullArtworkColourWithReadableInk() {
        for (cover in covers) {
            val swatch = sample(cover)
            val surface = BrinkArtworkTones.showBackground(swatch)
            assertEquals(cover, surface)
            assertTrue(BrinkArtworkTones.readable(surface, BrinkArtworkTones.ink(surface)))
        }
        assertEquals(BrinkArtworkTones.neutral.background, BrinkArtworkTones.showBackground(BrinkArtworkTones.neutral))
        val whiteCover = sample(listOf(Color.White, Color.White, Color.Red))
        assertEquals(Color.White, BrinkArtworkTones.dominantBackground(whiteCover))
        assertEquals(BrinkArtworkTones.neutral.background, BrinkArtworkTones.dominantBackground(BrinkArtworkTones.neutral))
    }

    @Test fun secondaryControlsStayLighterInsteadOfBecomingDarkAccentButtons() {
        for (cover in covers) {
            val swatch = sample(cover)
            val secondary = BrinkArtworkTones.controlContainer(swatch.background)
            assertTrue(secondary.luminance() >= .28f)
            assertTrue(BrinkArtworkTones.readable(secondary, BrinkArtworkTones.ink(secondary)))
            assertTrue(BrinkArtworkTones.contrast(secondary, swatch.accent) >= 1.3f)
        }
    }

    @Test fun playFillAndInkPassContrastAgainstCarouselAndPastelCards() {
        for (cover in covers + (0 until 360 step 5).map { Color.hsv(it.toFloat(), .8f, .8f) }) {
            val swatch = sample(cover)
            for (card in listOf(swatch.background, BrinkArtworkTones.carouselBackground(swatch))) {
                val fill = BrinkArtworkTones.actionFill(card, swatch.accent)
                assertTrue(BrinkArtworkTones.contrast(card, fill) >= 3f)
                assertTrue(BrinkArtworkTones.readable(fill, BrinkArtworkTones.ink(fill)))
            }
        }
    }

    @Test fun carouselUsesTheArtworkFamilyWhenWhitePaperDominates() {
        val colored = sample(listOf(Color.White, Color.White, Color(0xFFB33A72)))
        assertEquals(colored.background, BrinkArtworkTones.carouselBackground(colored))
        assertTrue(colored.background.red > colored.background.green)

        val monochrome = sample(listOf(Color.White, Color.White, Color.Black))
        assertEquals(BrinkArtworkTones.neutral.background, BrinkArtworkTones.carouselBackground(monochrome))
        assertEquals(Color.Blue, BrinkArtworkTones.carouselBackground(colored.copy(dominant = Color.Blue)))
    }

    @Test fun contrastingSecondarySwatchesCannotHijackArtworkFamily() {
        for (cover in covers.drop(2)) {
            val plain = sample(cover)
            val withDetails = sample(List(30) { cover } + listOf(Color.Red, Color.Cyan, Color.Yellow))
            val hueDelta = abs(BrinkArtworkTones.hue(plain.accent) - BrinkArtworkTones.hue(withDetails.accent))
            assertTrue(minOf(hueDelta, 360f - hueDelta) < 5f)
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
        val cover = sample(listOf(Color.Gray, Color.Gray, Color(0xFF666666), Color(0xFFD24E39)))
        assertTrue(cover.background.red > cover.background.green)
        assertTrue(cover.background.red > cover.background.blue)
        assertEquals(Color.Gray, BrinkArtworkTones.showBackground(cover))
        assertNotEquals(BrinkArtworkTones.neutral.background, cover.background)
    }

    @Test fun episodePlayFillUsesRepresentativeArtworkAndReadableInkInBothModes() {
        val blueCover = sample(listOf(Color.Blue, Color.Blue, Color.Gray, Color.Red))
        val neutralCover = sample(listOf(Color.White, Color.White, Color.Gray))
        val printedCover = sample(listOf(Color.White, Color.White, Color.Red))
        for (surface in listOf(Color.White, Color(0xFF171717))) {
            val blue = BrinkArtworkTones.episodePlayFill(blueCover, surface)
            val red = BrinkArtworkTones.episodePlayFill(printedCover, surface)
            val neutral = BrinkArtworkTones.episodePlayFill(neutralCover, surface)
            assertTrue(blue.blue > blue.red && blue.blue > blue.green)
            assertTrue(red.red > red.blue && red.red > red.green)
            assertEquals(neutral.red, neutral.blue, .001f)
            for (fill in listOf(blue, red, neutral)) {
                assertTrue(BrinkArtworkTones.contrast(surface, fill) >= 3f)
                assertTrue(BrinkArtworkTones.readable(fill, BrinkArtworkTones.ink(fill)))
            }
        }
    }

    @Test fun aSmallBrightPinkDetailCannotColorGrayOrMutedBlueCovers() {
        val gray = sample(List(96) { Color(0xFF858585) } + List(4) { pink })
        assertNull(gray.playerAmbient)
        assertEquals(BrinkArtworkTones.neutral.accent, gray.accent)

        val blue = sample(List(48) { Color(0xFF71848D) } + List(28) { Color(0xFF82959F) } +
            List(20) { Color.White } + List(4) { pink })
        for (fill in listOf(blue.accent, brinkPlayerPlayColor(blue), BrinkArtworkTones.episodePlayFill(blue, Color.White))) {
            assertTrue(fill.blue > fill.red && fill.blue > fill.green)
        }
    }

    @Test fun adjacentShadesCanProvideAPinkAccentWhenTheyCoverEnoughArtwork() {
        val swatch = sample(List(88) { Color.White } +
            List(6) { Color.hsv(320f, .9f, .95f) } + List(6) { Color.hsv(336f, .9f, .95f) })
        assertTrue(swatch.accent.red > swatch.accent.blue && swatch.accent.blue > swatch.accent.green)
        val control = BrinkArtworkTones.controlContainer(swatch.background)
        assertTrue(control.green >= .70f)
        assertTrue(BrinkArtworkTones.readable(control, BrinkArtworkTones.ink(control)))
    }

    @Test fun aMutedRoseCoverKeepsAMutedAccent() {
        val cover = Color(0xFFBEACBB)
        val swatch = sample(cover)
        val fill = BrinkArtworkTones.episodePlayFill(swatch, Color.White)
        assertTrue(fill.red > fill.blue && fill.blue > fill.green)
        assertTrue(fill.red - fill.green < .09f)
        assertTrue(swatch.accent.red - swatch.accent.green < .09f)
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

    @Test fun cardControlsKeepAVisibleEdgeOnWarmPastelCards() {
        // Measured on a peach cover: card (254,235,223) and its queue/download buttons (254,230,215), 1.04:1.
        val card = Color(0xFFFEEBDF)
        val control = Color(0xFFFEE6D7)
        val separated = BrinkArtworkTones.separated(control, card, accent = Color(0xFF8D5B3E))
        assertTrue(BrinkArtworkTones.contrast(separated, card) >= 1.2f)
        assertTrue("still a light, soft control", separated.luminance() >= .5f)
        assertTrue(BrinkArtworkTones.readable(separated, BrinkArtworkTones.ink(separated)))
        // A control that already stands out is left alone, and a light accent falls back to deepening toward black.
        val distinct = Color(0xFFE0C2AE)
        assertEquals(distinct, BrinkArtworkTones.separated(distinct, card, accent = Color(0xFF8D5B3E)))
        assertTrue(BrinkArtworkTones.contrast(BrinkArtworkTones.separated(control, card, accent = Color.White), card) >= 1.2f)
    }
}
