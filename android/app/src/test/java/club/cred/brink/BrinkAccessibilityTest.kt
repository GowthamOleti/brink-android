package club.cred.brink

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class BrinkAccessibilityTest {
    @Test fun preferencesAreOptInAndReachableThroughSearch() {
        val defaults = BrinkExperienceSettings()
        assertFalse(defaults.boldText || defaults.highContrast || defaults.manualTranscript || defaults.extendedUndo)
        for ((term, id) in mapOf(
            "talkback" to R.string.brink_a11y_system,
            "bold text" to R.string.brink_a11y_bold_text,
            "low vision" to R.string.brink_a11y_high_contrast,
            "auto scroll" to R.string.brink_a11y_manual_transcript,
            "time to act" to R.string.brink_a11y_extended_undo,
        )) {
            val matches = BrinkSettingsIndex.matching(term, title = { "" }, page = { it.name })
            assertTrue(term, matches.any { it.category == BrinkSettingsCategory.Appearance && it.title == id })
        }
    }

    @Test fun undoUsesLongestApplicableWindow() {
        assertEquals(10_000L, BrinkAssistiveTiming.windowMs(10_000, false, false, 0))
        assertEquals(20_000L, BrinkAssistiveTiming.windowMs(10_000, true, false, 10_000))
        assertEquals(30_000L, BrinkAssistiveTiming.windowMs(10_000, true, true, 15_000))
        assertEquals(60_000L, BrinkAssistiveTiming.windowMs(10_000, false, true, 60_000))
        assertEquals(90_000L, BrinkAssistiveTiming.windowMs(90_000, true, true, 60_000))
    }

    @Test fun longerUndoWorksAtFastPlaybackAndStillExpires() {
        val undo = BrinkPublisherAdUndo()
        fun offer() = undo.offer("episode", 1, 1_000, 5_000, 0, 30_000)
        assertEquals(1_000L, undo.consume(offer(), "episode", 1, 150_000, 29_000))
        assertNull(undo.consume(offer(), "episode", 1, 150_000, 30_000))
        assertNull(undo.consume(offer(), "episode", 2, 150_000, 29_000))
    }

    @Test fun menuShortcutLeavesOrdinaryKeysAlone() {
        assertTrue(brinkMenuKey(KeyEvent.KEYCODE_MENU, false))
        assertTrue(brinkMenuKey(KeyEvent.KEYCODE_F10, true))
        assertFalse(brinkMenuKey(KeyEvent.KEYCODE_F10, false))
        assertFalse(brinkMenuKey(KeyEvent.KEYCODE_ENTER, true))
    }

    @Test fun appBoldDoesNotStackWithAndroidBold() {
        assertFalse(brinkNeedsBoldTypography(false, 0))
        assertFalse(brinkNeedsBoldTypography(false, 300))
        assertFalse(brinkNeedsBoldTypography(true, 300))
        assertTrue(brinkNeedsBoldTypography(true, 0))
        assertTrue(brinkNeedsBoldTypography(true, -100))
        assertTrue(brinkNeedsBoldTypography(true, android.content.res.Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED))
    }

    @Test fun systemBoldUsesASeparateFontCacheWithoutIncreasingStyleWeight() {
        assertFalse(brinkSystemBold(0))
        assertFalse(brinkSystemBold(-100))
        assertFalse(brinkSystemBold(android.content.res.Configuration.FONT_WEIGHT_ADJUSTMENT_UNDEFINED))
        assertTrue(brinkSystemBold(300))

        val normal = brinkTypography()
        val systemBold = brinkTypography(systemBold = true)
        for ((before, after) in listOf(normal.bodyMedium to systemBold.bodyMedium,
            normal.titleSmallEmphasized to systemBold.titleSmallEmphasized)) {
            assertEquals(before.fontWeight, after.fontWeight)
            assertEquals(before.fontSize, after.fontSize)
            assertEquals(before.lineHeight, after.lineHeight)
            assertNotEquals(before.fontFamily, after.fontFamily)
        }
        assertEquals(normal.bodyMedium.fontFamily, brinkTypography().bodyMedium.fontFamily)
    }

    @Test fun heavierTypePreservesSizeAndLineHeight() {
        val normal = brinkTypography()
        val bold = brinkTypography(bold = true)
        for ((before, after) in listOf(normal.bodyLarge to bold.bodyLarge,
            normal.labelSmall to bold.labelSmall, normal.headlineLargeEmphasized to bold.headlineLargeEmphasized)) {
            assertEquals(before.fontSize, after.fontSize)
            assertEquals(before.lineHeight, after.lineHeight)
            assertTrue(after.fontWeight!!.weight > before.fontWeight!!.weight)
        }
    }
}
