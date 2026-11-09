package club.cred.brink.wear

import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkRemotePhase
import club.cred.brink.wear.protocol.BrinkRemoteState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkWatchPresentationTest {
    @Test fun clockAndDurationLabels() {
        assertEquals("0:00", BrinkWatchFormat.clock(-5))
        assertEquals("4:05", BrinkWatchFormat.clock(245_000))
        assertEquals("1:02:03", BrinkWatchFormat.clock(3_723_000))
        assertEquals("", BrinkWatchFormat.duration(0))
        assertEquals("1 min", BrinkWatchFormat.duration(1_000))
        assertEquals("45 min", BrinkWatchFormat.duration(45 * 60_000L))
        assertEquals("1 hr", BrinkWatchFormat.duration(60 * 60_000L))
        assertEquals("1 hr 30 min", BrinkWatchFormat.duration(90 * 60_000L))
    }

    @Test fun savedAndQueuedStatus() {
        val base = BrinkWatchEpisode("a", "t", "s", 1_800_000, "https://x.example/a.mp3")
        assertEquals("Waiting to save", BrinkWatchFormat.saved(base))
        assertEquals("Saving 50%", BrinkWatchFormat.saved(base.copy(state = BrinkWatchDownloadState.Downloading, downloadedBytes = 5, totalBytes = 10)))
        assertEquals("Ready · 30 min", BrinkWatchFormat.saved(base.copy(state = BrinkWatchDownloadState.Ready)))
        assertEquals("2:00 in · 30 min", BrinkWatchFormat.saved(base.copy(state = BrinkWatchDownloadState.Ready, positionMs = 120_000)))
        assertEquals("Played · 30 min", BrinkWatchFormat.saved(base.copy(state = BrinkWatchDownloadState.Ready, completed = true)))
        assertEquals("Too large for the watch", BrinkWatchFormat.saved(base.copy(state = BrinkWatchDownloadState.Failed, failure = "Too large for the watch")))
        val remote = BrinkRemoteEpisode("b", "t", "s", 600_000, "")
        assertEquals("10 min · Phone only", BrinkWatchFormat.queued(remote, null))
        assertEquals("10 min · Tap to save", BrinkWatchFormat.queued(remote.copy(audioUrl = "https://x.example/b.mp3"), null))
    }

    @Test fun pollingSlowsDownWhenIdleOrDisconnected() {
        assertEquals(BrinkPhonePollPolicy.PLAYING_MS, BrinkPhonePollPolicy.nextDelay(BrinkPhoneLink.Connected, BrinkRemotePhase.Playing))
        assertEquals(BrinkPhonePollPolicy.IDLE_MS, BrinkPhonePollPolicy.nextDelay(BrinkPhoneLink.Connected, BrinkRemotePhase.Paused))
        assertEquals(BrinkPhonePollPolicy.NO_PHONE_MS, BrinkPhonePollPolicy.nextDelay(BrinkPhoneLink.NoPhone, null))
        assertEquals(BrinkPhonePollPolicy.NO_PHONE_MS, BrinkPhonePollPolicy.nextDelay(BrinkPhoneLink.Unreachable, BrinkRemotePhase.Playing))
    }

    @Test fun phoneUiProjectsAndGoesStale() {
        val state = BrinkRemoteState(BrinkRemotePhase.Playing, BrinkRemoteEpisode("a", "t", "s", 0, ""), 1_000, 100_000)
        val ui = BrinkPhoneUi(BrinkPhoneLink.Connected, state, receivedAt = 10_000)
        assertEquals(4_000L, ui.position(13_000))
        assertFalse(ui.stale(10_000 + BrinkPhonePollPolicy.STALE_MS))
        assertTrue(ui.stale(10_001 + BrinkPhonePollPolicy.STALE_MS))
        assertFalse(BrinkPhoneUi().stale(Long.MAX_VALUE))
    }

    @Test fun playbackCheckpoints() {
        assertNull(BrinkWatchPlaybackPolicy.checkpoint(-1, 100))
        assertEquals(100L, BrinkWatchPlaybackPolicy.checkpoint(150, 100))
        assertEquals(150L, BrinkWatchPlaybackPolicy.checkpoint(150, -9223372036854775807L))
    }
}
