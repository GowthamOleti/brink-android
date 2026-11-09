package club.cred.brink

import android.app.DownloadManager
import club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.*
import club.cred.brink.thirdparty.PocketCastsQueueRowAction
import org.junit.Assert.*
import org.junit.Test

class BrinkEpisodeRowActionsTest {
    private val episode = Episode("episode", "show", "Episode", "Show", "", "https://example.com/e.mp3", 60, "", 0)
    private val state = BrinkState(loaded = true, connected = true)
    private fun offline(status: Int) = mapOf(episode.id to OfflineDownload(episode.id, 12, status))
    private fun primary(s: BrinkState) = BrinkEpisodeRowPolicy.primary(s, episode)
    @Test fun playbackFailureWinsOnlyForTheFailedCurrentEpisode() {
        val failed = state.copy(current = episode, playing = true, playbackError = "Network unavailable", completed = setOf(episode.id), downloads = offline(DownloadManager.STATUS_SUCCESSFUL))
        assertEquals(RetryPlayback, primary(failed))
        assertEquals(Pause, primary(failed.copy(playbackError = "")))
        assertEquals(MarkUnplayed, primary(failed.copy(current = episode.copy(id = "other"))))
    }
    @Test fun playingAndCompletedHavePriorityOverDownloadDefaults() {
        val download = state.copy(playbackSettings = BrinkPlaybackSettings(episodeRowDefault = BrinkEpisodeRowDefault.Download))
        assertEquals(Pause, primary(download.copy(current = episode, playing = true, completed = setOf(episode.id))))
        assertEquals(MarkUnplayed, primary(download.copy(completed = setOf(episode.id), downloads = offline(DownloadManager.STATUS_SUCCESSFUL))))
        assertEquals(Play, primary(download.copy(downloads = offline(DownloadManager.STATUS_SUCCESSFUL))))
    }
    @Test fun everyTransferStateMapsToTheExpectedExplicitAction() {
        val download = state.copy(playbackSettings = BrinkPlaybackSettings(episodeRowDefault = BrinkEpisodeRowDefault.Download))
        for (status in listOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED)) {
            assertEquals(CancelDownload, primary(download.copy(downloads = offline(status))))
            assertEquals(Play, primary(state.copy(downloads = offline(status))))
        }
        for (status in listOf(0, DownloadManager.STATUS_FAILED)) {
            assertEquals(Download, primary(download.copy(downloads = offline(status))))
            assertEquals(Play, primary(state.copy(downloads = offline(status))))
        }
        assertEquals(Download, primary(download))
    }
    @Test fun importedAndOtherNonDownloadableSourcesAlwaysRemainPlayable() {
        val s = state.copy(playbackSettings = BrinkPlaybackSettings(episodeRowDefault = BrinkEpisodeRowDefault.Download))
        for (source in listOf("content://local/audio", "file:///private/audio.mp3", "http://example.com/audio.mp3", "")) {
            assertEquals(Play, BrinkEpisodeRowPolicy.primary(s, episode.copy(audio = source)))
        }
    }
    @Test fun offlineActionsDoNotRequireAControllerButPlaybackDoes() {
        val disconnected = state.copy(connected = false)
        for (action in listOf(Download, CancelDownload, MarkUnplayed)) assertTrue(BrinkEpisodeRowPolicy.enabled(action, disconnected))
        for (action in listOf(Play, Pause, RetryPlayback)) assertFalse(BrinkEpisodeRowPolicy.enabled(action, disconnected))
        for (blocked in listOf(state.copy(loaded = false), state.copy(restoring = true), state.copy(loadFailed = true), state.copy(bulkWorking = true))) {
            for (action in club.cred.brink.thirdparty.PocketCastsEpisodeRowAction.entries) assertFalse(BrinkEpisodeRowPolicy.enabled(action, blocked))
        }
    }
    @Test fun configuredQueueActionNeverTargetsTheCurrentEpisodeAndQueuedRowsRemove() {
        assertEquals(PocketCastsQueueRowAction.Next, BrinkEpisodeRowPolicy.queue(state, episode.id))
        val last = state.copy(playbackSettings = BrinkPlaybackSettings(queueSwipeDefault = BrinkQueueSwipeDefault.Last))
        assertEquals(PocketCastsQueueRowAction.Last, BrinkEpisodeRowPolicy.queue(last, episode.id))
        assertEquals(PocketCastsQueueRowAction.Remove, BrinkEpisodeRowPolicy.queue(last.copy(queue = listOf(episode.id)), episode.id))
        assertNull(BrinkEpisodeRowPolicy.queue(last.copy(queue = listOf(episode.id), current = episode), episode.id))
    }
    @Test fun bufferingPlayIntentOffersPauseAndAPausedBufferDoesNot() {
        val pending = state.copy(current = episode, buffering = true, playbackRequested = true,
            playbackSettings = BrinkPlaybackSettings(episodeRowDefault = BrinkEpisodeRowDefault.Download))
        assertEquals(Pause, primary(pending))
        assertEquals(Download, primary(pending.copy(playbackRequested = false)))
        assertTrue(BrinkPlaybackActionPolicy.shouldPause(false, true, false))
        assertFalse(BrinkPlaybackActionPolicy.shouldPause(false, false, false))
        assertFalse(BrinkPlaybackActionPolicy.shouldPause(false, true, true))
        assertFalse(BrinkPlaybackActionPolicy.shouldPause(false, true, false, ended = true))
    }

}
