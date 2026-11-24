package club.cred.brink

import androidx.compose.ui.graphics.Color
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

    @Test fun sideTonesFollowPlayAccentAndMaintainInkContrast() {
        for (base in listOf(Color.White, Color.Black, Color(0xFF8D8D8D))) {
            val red = brinkPlayerButtonPalette(Color(0xFFF15E72), base)
            val blue = brinkPlayerButtonPalette(Color(0xFF286AE8), base)
            assertNotEquals(red.fill, blue.fill)
            assertTrue(red.fill.red > blue.fill.red)
            assertTrue(blue.fill.blue > red.fill.blue)
            assertTrue(BrinkArtworkTones.contrast(red.fill, red.ink) >= 4.5f)
            assertTrue(BrinkArtworkTones.contrast(blue.fill, blue.ink) >= 4.5f)
        }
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
