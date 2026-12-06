package club.cred.brink

import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkPlaybackSettingsTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }

    @Test fun legacyTrimSwitchUsesMildAndTurningItOffDoesNotEnableAStoredLevel() {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putBoolean("skipSilence", true).putFloat("speed", 1.25f).commit()
        val store = BrinkPlaybackSettingsStore(context)
        assertEquals(BrinkTrimMode.Mild, store.snapshot().trimMode)
        store.save(store.snapshot().copy(trimMode = BrinkTrimMode.Maximum))
        prefs.edit().putBoolean("skipSilence", false).commit()
        assertEquals(BrinkTrimMode.Off, store.snapshot().trimMode)
    }
    @Test fun allGlobalControlsRoundTripWithoutChangingBookmarksOrQueue() {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putString("bookmarks", "[]").putString("queue", "[\"episode\"]").commit()
        val chosen = BrinkPlaybackSettings(4.5f, BrinkTrimMode.Medium, true,
            BrinkHeadphoneAction.AddBookmark, BrinkHeadphoneAction.SkipBack, false)
        val store = BrinkPlaybackSettingsStore(context)
        store.save(chosen)
        assertEquals(chosen, store.snapshot())
        assertEquals("[]", prefs.getString("bookmarks", null))
        assertEquals("[\"episode\"]", prefs.getString("queue", null))
    }
    @Test fun customShowAudioNeverChangesGlobalHeadphoneActions() {
        val global = BrinkPlaybackSettings(1.25f, BrinkTrimMode.Medium, false,
            BrinkHeadphoneAction.AddBookmark, BrinkHeadphoneAction.SkipBack, false)
        val show = BrinkShowPreferences(customPlayback = true, speed = 2.5f, skipSilence = true,
            volumeBoost = true, trimMode = BrinkTrimMode.Maximum)
        val applied = BrinkPlaybackSettingsPolicy.effective(show, global)
        assertEquals(2.5f, applied.speed)
        assertEquals(BrinkTrimMode.Maximum, applied.trimMode)
        assertTrue(applied.volumeBoost)
        assertEquals(global.headphonePrevious, applied.headphonePrevious)
        assertEquals(global.headphoneNext, applied.headphoneNext)
        assertFalse(applied.bookmarkConfirmationSound)
        assertEquals(global, BrinkPlaybackSettingsPolicy.effective(show.copy(customPlayback = false), global))
    }
    @Test fun oldShowBackupsRetainMildAndNewPresetsValidateAndRoundTrip() {
        assertEquals(BrinkTrimMode.Mild, BrinkShowPreferences.decode(JSONObject().put("skipSilence", true)).effectiveTrimMode)
        for (mode in BrinkTrimMode.entries) {
            val value = BrinkShowPreferences(customPlayback = true, speed = 5f, skipSilence = mode != BrinkTrimMode.Off, trimMode = mode)
            assertEquals(value, BrinkShowPreferences.decode(value.json()))
        }
        assertThrows(IllegalArgumentException::class.java) { BrinkShowPreferences.decode(JSONObject().put("trimMode", "unknown")) }
        assertThrows(IllegalArgumentException::class.java) { BrinkPlaybackSettings(speed = Float.NaN).validated() }
        assertThrows(IllegalArgumentException::class.java) { BrinkPlaybackSettings(speed = 5.1f).validated() }
    }
    @Test fun globalSkipIntervalsPersistAndAreInheritedWhenTheShowHasNoOverride() {
        val store = BrinkPlaybackSettingsStore(context)
        val global = BrinkPlaybackSettings(skipBackSeconds = 15, skipForwardSeconds = 45)
        store.save(global)
        assertEquals(global, store.snapshot())
        val effective = BrinkPlaybackSettingsPolicy.effective(BrinkShowPreferences(customPlayback = true), global)
        assertEquals(15, effective.skipBackSeconds)
        assertEquals(45, effective.skipForwardSeconds)
        assertThrows(IllegalArgumentException::class.java) { global.copy(skipBackSeconds = 0).validated() }
        assertThrows(IllegalArgumentException::class.java) { global.copy(skipForwardSeconds = 121).validated() }
    }
    @Test fun explicitDefaultIntervalsAndLegacyNondefaultsOverrideGlobalIndependentlyOfAudio() {
        val global = BrinkPlaybackSettings(speed = 1.5f, trimMode = BrinkTrimMode.Medium, skipBackSeconds = 15, skipForwardSeconds = 45)
        val explicit = BrinkShowPreferences(customSkipIntervals = true)
        val selected = BrinkPlaybackSettingsPolicy.effective(explicit, global)
        assertEquals(30, selected.skipBackSeconds); assertEquals(30, selected.skipForwardSeconds)
        assertEquals(global.speed, selected.speed); assertEquals(global.trimMode, selected.trimMode)
        val oldBackup = BrinkShowPreferences.decode(JSONObject().put("skipBackSeconds", 10).put("skipForwardSeconds", 90))
        assertTrue(oldBackup.hasCustomSkipIntervals)
        val legacy = BrinkPlaybackSettingsPolicy.effective(oldBackup, global)
        assertEquals(10, legacy.skipBackSeconds); assertEquals(90, legacy.skipForwardSeconds)
    }
    @Test fun clearingAShowOverrideRestoresGlobalIntervalsAndItsFlagRoundTrips() {
        val global = BrinkPlaybackSettings(skipBackSeconds = 15, skipForwardSeconds = 45)
        val custom = BrinkShowPreferences(skipBackSeconds = 10, skipForwardSeconds = 60, customSkipIntervals = true)
        assertEquals(custom, BrinkShowPreferences.decode(custom.json()))
        val cleared = custom.copy(customSkipIntervals = false, skipBackSeconds = 30, skipForwardSeconds = 30)
        assertFalse(cleared.hasCustomSkipIntervals)
        assertEquals(global, BrinkPlaybackSettingsPolicy.effective(cleared, global))
    }

    @Test fun savingThePlayerDraftKeepsAppAndPodcastEditsIndependent() {
        val global = BrinkPlaybackSettings()
        val latestGlobal = global.copy(headphoneNext = BrinkHeadphoneAction.AddBookmark, upNextShuffle = true)
        val savedGlobal = latestGlobal.withPlaybackEdits(global, global.copy(speed = 1.5f))
        assertEquals(latestGlobal.copy(speed = 1.5f), savedGlobal)

        val show = BrinkShowPreferences(customPlayback = true, speed = 2f, skipBackSeconds = 15)
        val latestShow = show.copy(skipForwardSeconds = 60, notifications = false)
        val savedShow = latestShow.withPlaybackEdits(show, show.copy(skipIntroSeconds = 15))
        assertEquals(latestShow.copy(skipIntroSeconds = 15), savedShow)
        assertEquals(2f, BrinkPlaybackSettingsPolicy.effective(savedShow, savedGlobal).speed)
    }

    @Test fun clearingLegacyPodcastSkipSettingsClearsBothIntervalsAndPreservesCustomAudio() {
        val show = BrinkShowPreferences(customPlayback = true, speed = 2f, skipBackSeconds = 15)
        val latest = show.copy(skipForwardSeconds = 60, customSkipIntervals = true, volumeBoost = true)
        val saved = latest.withPlaybackEdits(show, show.copy(skipBackSeconds = 30))
        assertFalse(saved.hasCustomSkipIntervals)
        assertTrue(saved.customPlayback)
        assertTrue(saved.volumeBoost)
        assertEquals(2f, saved.speed)
    }

    @Test fun rowDefaultsSurviveReopenAndRemainGlobalWithShowAudioOverrides() {
        val selected = BrinkPlaybackSettings(episodeRowDefault = BrinkEpisodeRowDefault.Download, queueSwipeDefault = BrinkQueueSwipeDefault.Last, upNextTapToPlay = false)
        BrinkPlaybackSettingsStore(context).save(selected)
        BrinkStorage.closeForTests()
        val restored = BrinkPlaybackSettingsStore(context).snapshot()
        assertEquals(selected, restored)
        val effective = BrinkPlaybackSettingsPolicy.effective(BrinkShowPreferences(customPlayback = true, speed = 2f), restored)
        assertEquals(BrinkEpisodeRowDefault.Download, effective.episodeRowDefault)
        assertEquals(BrinkQueueSwipeDefault.Last, effective.queueSwipeDefault)
        assertFalse(effective.upNextTapToPlay)
    }
    @Test fun missingAndUnrecognizedStoredRowDefaultsFallBackWithoutChangingOtherSettings() {
        val prefs = BrinkStorage.preferences(context, "brink-native")
        prefs.edit().putString("episodeRowDefault", "future").putString("queueSwipeDefault", "future").putFloat("speed", 2f).commit()
        val read = BrinkPlaybackSettingsStore(context).snapshot()
        assertEquals(BrinkEpisodeRowDefault.Play, read.episodeRowDefault)
        assertEquals(BrinkQueueSwipeDefault.Next, read.queueSwipeDefault)
        assertEquals(2f, read.speed, 0f)
    }

}
