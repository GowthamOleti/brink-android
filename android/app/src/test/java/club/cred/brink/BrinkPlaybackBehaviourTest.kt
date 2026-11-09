package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONObject

class BrinkPlaybackBehaviourTest {
    @Test fun oldBackupsKeepExistingPlayerBehaviour() {
        val value = BrinkPlaybackSettingsBackupCodec.decode(JSONObject())
        assertTrue(value.autoOpenPlayer); assertFalse(value.keepScreenAwake); assertFalse(value.adjustRemainingTime)
    }
    @Test fun newBehaviourRoundtripsAndRejectsMalformedFlags() {
        val value = BrinkPlaybackSettings(keepScreenAwake = true, autoOpenPlayer = false, adjustRemainingTime = true)
        assertEquals(value, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(value)))
        for (key in listOf("keepScreenAwake", "autoOpenPlayer", "adjustRemainingTime"))
            assertTrue(runCatching { BrinkPlaybackSettingsBackupCodec.decode(JSONObject().put(key, "true")) }.isFailure)
    }
    @Test fun speedAdjustedDisplayDoesNotChangeRawPositionAndHandlesBadClocks() {
        assertEquals(30_000L, BrinkPlaybackTimeDisplay.remaining(30_000, 90_000, 2f, true))
        assertEquals(120_000L, BrinkPlaybackTimeDisplay.remaining(30_000, 90_000, .5f, true))
        assertEquals(60_000L, BrinkPlaybackTimeDisplay.remaining(30_000, 90_000, 2f, false))
        assertEquals(60_000L, BrinkPlaybackTimeDisplay.remaining(30_000, 90_000, Float.NaN, true))
        assertEquals(0L, BrinkPlaybackTimeDisplay.remaining(100_000, 90_000, 2f, true))
    }
    @Test fun upNextTapPreferenceDefaultsToPlayAndStrictlyRoundtripsDetailsMode() {
        assertTrue(BrinkPlaybackSettingsBackupCodec.decode(JSONObject()).upNextTapToPlay)
        val details = BrinkPlaybackSettings(upNextTapToPlay = false)
        assertEquals(details, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(details)))
        for (bad in listOf("false", 0, JSONObject.NULL)) assertThrows(IllegalArgumentException::class.java) {
            BrinkPlaybackSettingsBackupCodec.decode(JSONObject().put("upNextTapToPlay", bad))
        }
    }

}
