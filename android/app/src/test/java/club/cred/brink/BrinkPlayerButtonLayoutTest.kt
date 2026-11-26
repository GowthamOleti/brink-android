package club.cred.brink

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Test

class BrinkPlayerButtonLayoutTest {
    @Test fun playerShortcutsKeepShareAfterSleep() {
        assertEquals(listOf("Close", "Notes", "Queue", "Output", "More"), BrinkPlayerButtonLayout.top.map { it.name })
        assertEquals(listOf("Back", "Play", "Forward"), BrinkPlayerButtonLayout.transport.map { it.name })
        assertEquals(listOf("Like", "Speed", "Bookmark", "Sleep", "Share", "Transcript"),
            BrinkPlayerButtonLayout.availableShortcuts(transcript = true).map { it.name })
    }

    @Test fun shortcutsRespectEpisodeAvailability() {
        val shortcuts = BrinkPlayerButtonLayout.availableShortcuts(transcript = false, share = false)
        assertEquals(listOf("Like", "Speed", "Bookmark", "Sleep"), shortcuts.map { it.name })
        assertEquals(BrinkPlayerButton.Share, BrinkPlayerButtonLayout.availableShortcuts(transcript = false).last())
    }

    @Test fun connectedGroupsRoundOnlyTheirOuterEdges() {
        val groups = listOf(BrinkPlayerButtonLayout.top, BrinkPlayerButtonLayout.transport)
        groups.forEach { group ->
            assertEquals(BrinkPlayerGroupPosition.Leading, brinkPlayerGroupPosition(0, group.size))
            assertEquals(BrinkPlayerGroupPosition.Middle, brinkPlayerGroupPosition(1, group.size))
            assertEquals(BrinkPlayerGroupPosition.Trailing, brinkPlayerGroupPosition(group.lastIndex, group.size))
        }
    }

    @Test fun stripTransportMeetsAtSquareCorners() {
        assertEquals(RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp), brinkStripTransportShape(BrinkPlayerButton.Back))
        assertEquals(RectangleShape, brinkStripTransportShape(BrinkPlayerButton.Play))
        assertEquals(RoundedCornerShape(topEnd = 24.dp, bottomEnd = 24.dp), brinkStripTransportShape(BrinkPlayerButton.Forward))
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
                assertTrue(BrinkArtworkTones.contrast(colors.secondary.fill, colors.secondary.ink) >= 4.5f)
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

    @Test fun playerCanvasFollowsTheBottomEdgeAndKeepsThePreviousPlayColor() {
        val darkBlue = Color(0xFF02172B)
        val lightBlue = Color(0xFFBAD8F1)
        val ambient = Color(0xFF72A44F)
        val swatch = BrinkArtworkSwatch(background = lightBlue, accent = Color.Blue, stroke = Color.Black,
            dominant = Color.Yellow, playerEdges = BrinkArtworkEdgeSample.Edges(lightBlue, darkBlue), playerAmbient = ambient)
        assertEquals(darkBlue, brinkPlayerBottomColor(swatch))
        assertEquals(Color.Yellow, brinkPlayerBottomColor(swatch.copy(playerEdges = null)))
        assertEquals(ambient, brinkPlayerPlayColor(swatch))
        assertEquals(BrinkArtworkTones.actionFill(ambient, ambient), brinkPlayerPlayColor(swatch.copy(playerEdges = null)))
        assertEquals(Color.White, brinkPlayerPlayColor(BrinkArtworkTones.neutral))
        val secondary = brinkPlayerButtonPalette(darkBlue)
        assertTrue(secondary.fill.blue > secondary.fill.red)
        assertTrue(secondary.fill.luminance() in .07f.. .18f)
        assertEquals(Color.White, secondary.ink)
        assertTrue(BrinkArtworkTones.contrast(ambient, BrinkArtworkTones.ink(ambient)) >= 4.5f)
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
        assertTrue(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Bottom, 360, 800, false))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Classic, BrinkNavigation.Bottom, 360, 800, false))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Bottom, 520, 320, false))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Bottom, 360, 800, true))
        assertFalse(brinkUsesPlayerStrip(BrinkBottomPlayerStyle.Strip, BrinkNavigation.Rail, 700, 900, false))
    }

    @Test fun artworkReservesTitleSpaceOnlyWhenTheTitleIsBesideIt() {
        assertEquals(240f, brinkStackedArtworkHeight(400f, 360f, 1f, titleInArtwork = true))
        assertEquals(344f, brinkStackedArtworkHeight(400f, 360f, 1f, titleInArtwork = false))
        assertEquals(180f, brinkStackedArtworkHeight(400f, 360f, 1.5f, titleInArtwork = true))
        assertEquals(72f, brinkStackedArtworkHeight(320f, 180f, 2f, titleInArtwork = true))
    }

    @Test fun skipButtonsGrowButStaySmallerThanPlay() {
        for ((compact, oldWidth) in listOf(true to 212, false to 260)) {
            val size = brinkTransportSizing(compact)
            assertTrue(size.skipWidthDp > (oldWidth - 4) / 3.5f + 5)
            assertTrue(size.playWidthDp > size.skipWidthDp)
            assertTrue(size.skipGlyphDp > 30)
            assertTrue(size.playGlyphDp > size.skipGlyphDp)
        }
    }

    @Test fun portraitAudioReservesArtworkClearanceForControls() {
        val spacing = brinkPlayerVerticalSpacing(compact = false, video = false)
        assertEquals(12, spacing.artworkTrimDp + (12 - spacing.titleGapDp))
        assertEquals(0, brinkPlayerVerticalSpacing(compact = false, video = true).artworkTrimDp)
    }

    @Test fun portraitAudioHasNoGapAfterStatusAndTopChromeButVideoKeepsClearance() {
        assertEquals(0, BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact = false, video = false))
        assertEquals(8, BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact = false, video = true))
        assertEquals(8, BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact = true, video = false))
    }
}
