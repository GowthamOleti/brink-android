package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.*
import org.junit.Test

class BrinkPlayerButtonLayoutTest {
    @Test fun transportKeepsPlayBetweenTheSkipButtons() {
        assertEquals(listOf("Back", "Play", "Forward"), BrinkPlayerButtonLayout.transport.map { it.name })
    }

    @Test fun connectedGroupsRoundOnlyTheirOuterEdges() {
        assertEquals(BrinkPlayerGroupPosition.Only, brinkPlayerGroupPosition(0, 1))
        for (count in 2..5) {
            assertEquals(BrinkPlayerGroupPosition.Leading, brinkPlayerGroupPosition(0, count))
            for (index in 1 until count - 1) {
                assertEquals(BrinkPlayerGroupPosition.Middle, brinkPlayerGroupPosition(index, count))
            }
            assertEquals(BrinkPlayerGroupPosition.Trailing, brinkPlayerGroupPosition(count - 1, count))
        }
    }

    @Test fun sideTonesFollowTheCanvasHueIndependentlyOfPlayAccent() {
        val red = brinkPlayerButtonPalette(Color(0xFFF15E72))
        val blue = brinkPlayerButtonPalette(Color(0xFF286AE8))
        assertTrue(red.fill.red > red.fill.blue)
        assertTrue(blue.fill.blue > blue.fill.red)
        val surface = Color(0xFF8D8D8D)
        assertEquals(brinkPlayerControlColors(surface, Color.Red).secondary, brinkPlayerControlColors(surface, Color.Blue).secondary)
    }

    @Test fun playerPillsArrowsAndProgressContrastWithArtworkSurfaces() {
        val surfaces = listOf(Color.Black, Color.White, Color.Yellow, Color(0xFF767676), Color(0xFFFCE1EC),
            Color(0xFF213962), Color(0xFFFFD800), Color(0xFFBBBBBB), Color(0xFFE1C659), Color(0xFF08141C), Color(0xFF606060)) +
            (0 until 360 step 30).map { Color.hsv(it.toFloat(), .8f, .9f) }
        for (surface in surfaces) {
            for (accent in surfaces) {
                val colors = brinkPlayerControlColors(surface, accent)
                val fill = colors.secondary.fill
                val lightness = (maxOf(fill.red, fill.green, fill.blue) + minOf(fill.red, fill.green, fill.blue)) / 2
                if (surface.luminance() < .12f) {
                    assertTrue(fill.luminance() < .18f)
                    assertEquals(Color.White, colors.secondary.ink)
                } else assertTrue(lightness in 0.60f..0.87f)
                assertTrue(BrinkArtworkTones.contrast(surface, fill) >= 1.32f)
                assertTrue(BrinkArtworkTones.readable(colors.secondary.fill, colors.secondary.ink))
                assertTrue(BrinkArtworkTones.contrast(surface, colors.progress) >= 4.5f)
                assertTrue(BrinkArtworkTones.contrast(colors.track, colors.progress) >= 3f)
            }
        }
    }

    @Test fun blueArtworkUsesSoftBluePillsWithDarkInk() {
        val surface = Color(0xFF89A8B2)
        val accent = Color(0xFF032135)
        val colors = brinkPlayerControlColors(surface, accent)
        val fill = colors.secondary.fill
        assertTrue(fill.blue > fill.red)
        assertTrue(fill.luminance() > surface.luminance())
        assertTrue(fill.luminance() in .61f.. .68f)
        assertEquals(Color.Black, colors.secondary.ink)
    }

    @Test fun acquiredYellowKeepsButterYellowPills() {
        val surface = Color(0xFFE1C659)
        val pills = brinkPlayerButtonPalette(surface)
        assertTrue(pills.fill.red > surface.red && pills.fill.green > surface.green)
        assertTrue(pills.fill.green - pills.fill.blue > .15f)
        assertTrue(pills.fill.red - pills.fill.green < .12f)
        assertEquals(Color.Black, pills.ink)
    }

    @Test fun playerCanvasFollowsTheBottomEdgeAndPlayUsesTheArtworkAccent() {
        val darkBlue = Color(0xFF02172B)
        val lightBlue = Color(0xFFBAD8F1)
        val ambient = Color(0xFF72A44F)
        val swatch = BrinkArtworkSwatch(background = lightBlue, accent = Color.Blue, stroke = Color.Black,
            dominant = Color.Yellow, playerEdges = BrinkArtworkEdgeSample.Edges(lightBlue, darkBlue), playerAmbient = ambient)
        assertEquals(darkBlue, brinkPlayerBottomColor(swatch))
        assertEquals(Color.Yellow, brinkPlayerBottomColor(swatch.copy(playerEdges = null)))
        val playFill = brinkPlayerPlayColor(swatch)
        assertTrue(playFill.green > playFill.red && playFill.green > playFill.blue)
        assertTrue(BrinkArtworkTones.contrast(darkBlue, playFill) >= 3f)
        assertTrue(BrinkArtworkTones.contrast(Color.Yellow, brinkPlayerPlayColor(swatch.copy(playerEdges = null))) >= 3f)
        val neutralFill = brinkPlayerPlayColor(BrinkArtworkTones.neutral)
        assertEquals(neutralFill.red, neutralFill.blue, .001f)
        assertTrue(BrinkArtworkTones.contrast(BrinkArtworkTones.neutral.background, neutralFill) >= 3f)
        val secondary = brinkPlayerButtonPalette(darkBlue)
        assertTrue(secondary.fill.blue > secondary.fill.red)
        assertTrue(secondary.fill.luminance() in .07f.. .18f)
        assertEquals(Color.White, secondary.ink)
        assertTrue(BrinkArtworkTones.readable(ambient, BrinkArtworkTones.ink(ambient)))
        assertTrue(BrinkArtworkTones.contrast(secondary.fill, secondary.ink) >= 4.5f)
    }

    @Test fun playPauseIconsUseWhiteOnDarkAndMidToneFillsAndBlackOnPastels() {
        assertEquals(Color.White, brinkPlayerPlayInk(Color(0xFF02172B)))
        assertEquals(Color.White, brinkPlayerPlayInk(Color(0xFF808080)))
        assertEquals(Color.Black, brinkPlayerPlayInk(Color(0xFFBAD8F1)))
        for (value in 0..255) {
            val fill = Color(value, value, value)
            assertTrue(BrinkArtworkTones.contrast(fill, brinkPlayerPlayInk(fill)) >= 3.5f)
        }
    }

    @Test fun playPauseFillBrightensAndKeepsTheArtworkHue() {
        val picked = Color(0xFF236630)
        val fill = brinkPlayerTransportFill(picked)
        assertTrue(fill.luminance() > picked.luminance())
        assertTrue(fill.green - fill.red > picked.green - picked.red)
        assertEquals(BrinkArtworkTones.hue(picked), BrinkArtworkTones.hue(fill), 2f)
        assertTrue(BrinkArtworkTones.contrast(fill, brinkPlayerPlayInk(fill)) >= 3.5f)
    }

    @Test fun stripUsesCompactPhoneChromeAndClassicRemainsAvailable() {
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Bottom, 360, 800, false, gestureNavigation = false))
        assertTrue(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Bottom, 360, 800, false, gestureNavigation = true))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Classic, BrinkNavigation.Bottom, 360, 800, false, gestureNavigation = true))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Bottom, 520, 320, false, gestureNavigation = true))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Bottom, 360, 800, true, gestureNavigation = true))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Rail, 700, 900, false, gestureNavigation = true))
    }

    @Test fun artworkReservesTitleSpaceOnlyWhenTheTitleIsBesideIt() {
        assertEquals(240f, brinkStackedArtworkHeight(400f, 360f, 1f, titleInArtwork = true))
        assertEquals(344f, brinkStackedArtworkHeight(400f, 360f, 1f, titleInArtwork = false))
        assertEquals(180f, brinkStackedArtworkHeight(400f, 360f, 1.5f, titleInArtwork = true))
        assertEquals(72f, brinkStackedArtworkHeight(320f, 180f, 2f, titleInArtwork = true))
    }

    @Test fun restoredToolbarAndPillsKeepTheirOriginalOrderAndAvailability() {
        assertEquals(listOf("Close", "Notes", "Queue", "Output", "More"),
            BrinkPlayerButtonLayout.top(castAvailable = true).map { it.name })
        assertEquals(listOf("Close", "Notes", "Queue", "More"),
            BrinkPlayerButtonLayout.top(castAvailable = false).map { it.name })
        assertEquals(listOf("Like", "Speed", "Bookmark", "Sleep", "Share", "Transcript"),
            BrinkPlayerButtonLayout.availableShortcuts(transcript = true, share = true).map { it.name })
        assertEquals(listOf("Like", "Speed", "Bookmark", "Sleep"),
            BrinkPlayerButtonLayout.availableShortcuts(transcript = false, share = false).map { it.name })
    }

    @Test fun connectedTransportHasHistoricalGeometryAndAccessibleNarrowTargets() {
        for (compact in listOf(true, false)) {
            val sizing = brinkTransportSizing(compact)
            val gap = BrinkSpacing.space25
            assertEquals(if (compact) 252 else 336, sizing.widthDp)
            assertEquals(if (compact) 62 else 82, sizing.heightDp)
            assertEquals(if (compact) 36 else 42, sizing.skipGlyphDp)
            for (width in 148..600) {
                val segments = sizing.segments(width.dp, gap)
                assertTrue(segments.play >= 48.dp)
                assertTrue(segments.skip >= 48.dp)
                assertTrue(segments.play + segments.skip * 2 + gap * 2 <= (width + .01f).dp)
                assertTrue(segments.skip - segments.compression >= 48.dp)
            }
            val roomy = sizing.segments(360.dp, gap)
            assertEquals(1.42f, roomy.play.value / roomy.skip.value, .01f)
        }
    }

    @Test fun artworkExtensionStartsAtTheBottomOfTheDisplayedCrop() {
        assertEquals(599, brinkArtworkBottomRow(600, 600))
        assertEquals(499, brinkArtworkBottomRow(600, 400))
    }

    @Test fun portraitAudioReservesArtworkClearanceForControls() {
        val spacing = brinkPlayerVerticalSpacing(compact = false, video = false)
        assertEquals(8, spacing.artworkTrimDp)
        assertEquals(8, spacing.titleGapDp)
        assertEquals(8, brinkPlayerVerticalSpacing(false, true).titleGapDp)
        assertEquals(0, brinkPlayerVerticalSpacing(compact = false, video = true).artworkTrimDp)
    }

    @Test fun portraitAudioHasNoGapAfterStatusAndTopChromeButVideoKeepsClearance() {
        assertEquals(0, BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact = false, video = false))
        assertEquals(8, BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact = false, video = true))
        assertEquals(8, BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact = true, video = false))
    }
}
