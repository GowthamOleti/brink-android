package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BrinkPlaybackSettingsBackupTest {
    @Test fun newSettingsRoundTripWithStrengthHeadphoneChoicesAndGlobalSkipIntervals() {
        val original = BrinkPlaybackSettings(speed = 5f, autoBookmarks = true, flipToPause = true, liveAlerts = true, skipRepeatedAds = true, trimMode = BrinkTrimMode.Maximum, volumeBoost = true,
            headphonePrevious = BrinkHeadphoneAction.AddBookmark, headphoneNext = BrinkHeadphoneAction.SkipBack,
            bookmarkConfirmationSound = false, skipBackSeconds = 15, skipForwardSeconds = 45)
        assertEquals(original, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(original)))
        assertEquals(original, BrinkPlaybackSettingsBackupCodec.fromDocument(JSONObject().put("playbackSettings", BrinkPlaybackSettingsBackupCodec.encode(original))))
    }
    @Test fun legacyBackupsRetainAudioChoicesAndDefaultNewControls() {
        val decoded = BrinkPlaybackSettingsBackupCodec.fromDocument(JSONObject().put("speed", 2f).put("skipSilence", true).put("volumeBoost", true))
        assertEquals(2f, decoded.speed, 0f)
        assertEquals(BrinkTrimMode.Mild, decoded.trimMode)
        assertTrue(decoded.volumeBoost)
        assertEquals(BrinkHeadphoneAction.SkipBack, decoded.headphonePrevious)
        assertEquals(30, decoded.skipForwardSeconds)
        assertEquals(BrinkPlaybackSettings(), BrinkPlaybackSettingsBackupCodec.fromDocument(JSONObject()))
    }
    @Test fun malformedFlagsActionsEnumsAndRangesAreRejectedBeforeRestore() {
        for (bad in listOf(
            JSONObject().put("speed", 5.5), JSONObject().put("speed", "2"),
            JSONObject().put("trimMode", "aggressive"), JSONObject().put("headphoneNext", "SkipEpisode"),
            JSONObject().put("volumeBoost", 1), JSONObject().put("bookmarkConfirmationSound", "true"),
            JSONObject().put("skipBackSeconds", 1), JSONObject().put("skipForwardSeconds", 15.5)
        )) assertThrows(IllegalArgumentException::class.java) { BrinkPlaybackSettingsBackupCodec.decode(bad) }
        assertThrows(IllegalArgumentException::class.java) { BrinkPlaybackSettingsBackupCodec.fromDocument(JSONObject().put("playbackSettings", true)) }
    }
    @Test fun portableBackupAddsSettingsButNeverExportsAnActiveBedtimeSession() {
        val original = BrinkPlaybackSettings(speed = 4f, trimMode = BrinkTrimMode.Medium,
            headphoneNext = BrinkHeadphoneAction.AddBookmark, skipForwardSeconds = 60)
        val document = BrinkBackupSnapshot.create(BrinkState(playbackSettings = original,
            sleepTimer = BrinkSleepTimerState(mode = BrinkSleepMode.Time, deadlineMs = 99_000, durationMs = 60_000, generation = "timer")),
            JSONObject().put("history", org.json.JSONArray()).put("completed", org.json.JSONArray()).put("total", 0), JSONObject())
        BrinkBackup.validateDocument(document, File("/tmp/brink-playback-settings-backup"))
        assertEquals(original, BrinkPlaybackSettingsBackupCodec.fromDocument(document))
        assertFalse(document.has("sleepTimer")); assertFalse(document.has("sleepUntil")); assertFalse(document.has("sleepSettings"))
    }
    @Test fun rowDefaultsArePortableAndMalformedEnumsCannotPartiallyRestore() {
        val original = BrinkPlaybackSettings(episodeRowDefault = BrinkEpisodeRowDefault.Download, queueSwipeDefault = BrinkQueueSwipeDefault.Last)
        assertEquals(original, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(original)))
        val old = BrinkPlaybackSettingsBackupCodec.decode(JSONObject())
        assertEquals(BrinkEpisodeRowDefault.Play, old.episodeRowDefault)
        assertEquals(BrinkQueueSwipeDefault.Next, old.queueSwipeDefault)
        for ((key, bad) in listOf("episodeRowDefault" to "download", "queueSwipeDefault" to "Top", "episodeRowDefault" to 1, "queueSwipeDefault" to true)) {
            assertThrows(IllegalArgumentException::class.java) { BrinkPlaybackSettingsBackupCodec.decode(JSONObject().put(key, bad)) }
        }
    }

}
