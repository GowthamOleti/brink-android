package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkShowPreferencesTest {
    @Test fun defaultsRemainSparseAndOldBackupsNeedNoNewFields() {
        assertEquals(BrinkShowPreferences(), BrinkShowPreferences.decode(JSONObject()))
        assertEquals(0, BrinkShowPreferencesStore.encodeMap(mapOf("a" to BrinkShowPreferences())).length())
    }
    @Test fun allSupportedSettingsRoundTripWithoutLeakingAcrossShows() {
        val custom = BrinkShowPreferences(priority = true, notifications = false, customPlayback = true, speed = 1.75f,
            skipSilence = true, volumeBoost = true, skipBackSeconds = 10, skipForwardSeconds = 90,
            skipIntroSeconds = 45, skipOutroSeconds = 60, resumeRewind = true,
            sortOrder = BrinkShowSortOrder.Oldest, includeCompleted = false, autoDownload = true)
        val decoded = BrinkShowPreferencesStore.decodeMap(BrinkShowPreferencesStore.encodeMap(mapOf("one" to custom)))
        assertEquals(mapOf("one" to custom), decoded)
        assertNull(decoded["two"])
    }
    @Test fun followedShowsAlertUnlessTheBellIsTurnedOffAndTheOptInKeyIsRetired() {
        assertTrue(BrinkShowPreferences().notifications)
        // Records saved while alerts were opt-in: neither value says the listener chose it.
        assertTrue(BrinkShowPreferences.decode(JSONObject().put("notifications", false).put("priority", true)).notifications)
        assertTrue(BrinkShowPreferences.decode(JSONObject().put("notifications", true)).notifications)
        val off = BrinkShowPreferences(notifications = false)
        assertFalse(off.json().has("notifications"))
        assertFalse(BrinkShowPreferences.decode(off.json()).notifications)
        // Turning the bell off is a saved change; turning it back on is the default again.
        assertEquals(1, BrinkShowPreferencesStore.encodeMap(mapOf("a" to off)).length())
        assertEquals(0, BrinkShowPreferencesStore.encodeMap(mapOf("a" to off.copy(notifications = true))).length())
    }
    @Test fun inboxDailyOverrideDistinguishesUseAppDefaultFromUnlimited() {
        assertNull(BrinkShowPreferences.decode(JSONObject()).inboxDailyReleaseLimit)
        val values = mapOf("unlimited" to BrinkShowPreferences(inboxDailyReleaseLimit = BrinkInboxDailyLimit.Unlimited),
            "five" to BrinkShowPreferences(inboxDailyReleaseLimit = BrinkInboxDailyLimit.Five))
        assertEquals(values, BrinkShowPreferencesStore.decodeMap(BrinkShowPreferencesStore.encodeMap(values)))
        assertThrows(IllegalArgumentException::class.java) {
            BrinkShowPreferences.decode(JSONObject().put("inboxDailyReleaseLimit", 6))
        }
    }
    @Test fun customEffectsOverrideOnlyWhenEnabledAndBehaviorRemainsPerShow() {
        val settings = BrinkShowPreferences(speed = 2f, skipSilence = true, volumeBoost = true, skipBackSeconds = 15)
        val inherited = BrinkShowPlaybackPolicy.effective(settings, 1.25f, false, false)
        assertEquals(1.25f, inherited.speed)
        assertFalse(inherited.skipSilence)
        assertEquals(15, inherited.skipBackSeconds)
        assertEquals(settings.copy(customPlayback = true), BrinkShowPlaybackPolicy.effective(settings.copy(customPlayback = true), 1f, false, false))
    }
    @Test fun introNeverReplacesSavedOrExplicitPositionsAndRewindRequiresRealResume() {
        assertEquals(30_000L, BrinkShowPlaybackPolicy.initialPosition(0, 30))
        assertEquals(12_000L, BrinkShowPlaybackPolicy.initialPosition(12_000, 30))
        assertEquals(12_000L, BrinkShowPlaybackPolicy.resumePosition(12_000, 29_999, true))
        assertEquals(7_000L, BrinkShowPlaybackPolicy.resumePosition(12_000, 30_000, true))
        assertEquals(12_000L, BrinkShowPlaybackPolicy.resumePosition(12_000, 60_000, false))
        assertFalse(BrinkShowPlaybackPolicy.reachesOutro(50_000, -1, 10))
        assertFalse(BrinkShowPlaybackPolicy.reachesOutro(5_000, 10_000, 20))
        assertTrue(BrinkShowPlaybackPolicy.reachesOutro(90_000, 100_000, 10))
    }
    @Test fun restoreCompletionNotifiesLiveOwnersAndReleasesDetachedOnes() {
        var observed = 0
        val observer: () -> Unit = { observed++ }
        BrinkShowPreferencesEvents.addRestoreListener(observer)
        try {
            BrinkShowPreferencesEvents.restoreCompleted()
            assertEquals(1, observed)
        } finally { BrinkShowPreferencesEvents.removeRestoreListener(observer) }
        BrinkShowPreferencesEvents.restoreCompleted()
        assertEquals(1, observed)
    }
    @Test fun invalidBackupTypesAndRangesAreRejected() {
        for (json in listOf(JSONObject().put("speed", 5.1), JSONObject().put("speed", "1.5"),
            JSONObject().put("skipIntroSeconds", 601), JSONObject().put("skipBackSeconds", 2),
            JSONObject().put("skipForwardSeconds", 5.5), JSONObject().put("notifications", "true"), JSONObject().put("episodeAlerts", "true"),
            JSONObject().put("sortOrder", "random"))) {
            assertThrows(IllegalArgumentException::class.java) { BrinkShowPreferences.decode(json) }
        }
    }
}
