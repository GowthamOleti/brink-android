package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkShowOverridesTest {
    @Test fun oldRewindSwitchReadsAsOnOrDefaultAndOffRoundTrips() {
        assertEquals(BrinkShowOverride.On, BrinkShowPreferences.decode(JSONObject().put("resumeRewind", true)).resumeRewindMode)
        assertEquals(BrinkShowOverride.Default, BrinkShowPreferences.decode(JSONObject().put("resumeRewind", false)).resumeRewindMode)
        val off = BrinkShowPreferences().withResumeRewind(BrinkShowOverride.Off)
        assertEquals(BrinkShowOverride.Off, BrinkShowPreferences.decode(off.json()).resumeRewindMode)
        // A hand-edited record with both keys keeps the older On meaning.
        assertEquals(BrinkShowOverride.On,
            BrinkShowPreferences.decode(JSONObject().put("resumeRewind", true).put("resumeRewindOff", true)).resumeRewindMode)
        assertEquals(BrinkShowPreferences(), off.withResumeRewind(BrinkShowOverride.Default))
    }

    @Test fun headphoneOverridesRoundTripAndUnknownChoicesFallBackToTheAppWideOne() {
        val custom = BrinkShowPreferences(headphonePrevious = BrinkHeadphoneAction.AddBookmark,
            headphoneNext = BrinkHeadphoneAction.SkipBack, removeDownloadAfterFinish = true)
        val decoded = BrinkShowPreferencesStore.decodeMap(BrinkShowPreferencesStore.encodeMap(mapOf("a" to custom)))
        assertEquals(custom, decoded["a"])
        val future = BrinkShowPreferences.decode(JSONObject().put("headphoneNext", "PlayNextChapter"))
        assertNull(future.headphoneNext)
        // Defaults stay sparse, so untouched shows still save nothing.
        assertFalse(BrinkShowPreferences().json().has("headphonePrevious"))
        assertFalse(BrinkShowPreferences().json().has("resumeRewindOff"))
    }

    @Test fun effectiveSettingsApplyTheShowsButtonsAndRewindChoice() {
        val global = BrinkPlaybackSettings(headphonePrevious = BrinkHeadphoneAction.SkipBack,
            headphoneNext = BrinkHeadphoneAction.SkipForward, intelligentResumption = true)
        assertEquals(global, BrinkPlaybackSettingsPolicy.effective(BrinkShowPreferences(), global))
        val show = BrinkShowPreferences(headphoneNext = BrinkHeadphoneAction.AddBookmark).withResumeRewind(BrinkShowOverride.Off)
        val applied = BrinkPlaybackSettingsPolicy.effective(show, global)
        assertEquals(BrinkHeadphoneAction.SkipBack, applied.headphonePrevious)
        assertEquals(BrinkHeadphoneAction.AddBookmark, applied.headphoneNext)
        assertFalse(applied.intelligentResumption)
        val forced = BrinkPlaybackSettingsPolicy.effective(BrinkShowPreferences().withResumeRewind(BrinkShowOverride.On),
            global.copy(intelligentResumption = false))
        assertTrue(forced.intelligentResumption)
    }

    @Test fun sheetMergeCarriesRewindModeAndHeadphoneEdits() {
        val before = BrinkShowPreferences()
        val after = before.withResumeRewind(BrinkShowOverride.Off).copy(headphonePrevious = BrinkHeadphoneAction.AddBookmark)
        val latest = BrinkShowPreferences(priority = true)
        val merged = latest.withPlaybackEdits(before, after)
        assertTrue(merged.priority)
        assertEquals(BrinkShowOverride.Off, merged.resumeRewindMode)
        assertEquals(BrinkHeadphoneAction.AddBookmark, merged.headphonePrevious)
    }
}
