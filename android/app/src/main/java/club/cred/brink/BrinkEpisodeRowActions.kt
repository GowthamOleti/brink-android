package club.cred.brink

import android.app.DownloadManager
import club.cred.brink.thirdparty.PocketCastsEpisodeRowAction
import club.cred.brink.thirdparty.PocketCastsEpisodeRowActions
import club.cred.brink.thirdparty.PocketCastsQueueRowAction

internal object BrinkEpisodeRowPolicy {
    fun primary(state: BrinkState, episode: Episode): PocketCastsEpisodeRowAction {
        val active = state.current?.id == episode.id
        val status = state.downloads[episode.id]?.status
        return PocketCastsEpisodeRowActions.primary(state.playbackSettings.episodeRowDefault == BrinkEpisodeRowDefault.Play,
            active && !state.playbackError.isNullOrBlank(), active && (state.playing || state.playbackRequested), episode.id in state.completed,
            status == DownloadManager.STATUS_SUCCESSFUL,
            status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED,
            episode.audio.startsWith("https://"))
    }
    fun enabled(action: PocketCastsEpisodeRowAction, state: BrinkState): Boolean =
        state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking &&
            (when (action) {
                PocketCastsEpisodeRowAction.Play, PocketCastsEpisodeRowAction.Pause, PocketCastsEpisodeRowAction.RetryPlayback -> state.connected
                else -> true
            })

    fun queue(state: BrinkState, id: String): PocketCastsQueueRowAction? = PocketCastsEpisodeRowActions.queue(
        state.current?.id == id, id in state.queueSet, state.playbackSettings.queueSwipeDefault == BrinkQueueSwipeDefault.Next)

    fun label(action: PocketCastsEpisodeRowAction): String = when (action) {
        PocketCastsEpisodeRowAction.Play -> "Play"
        PocketCastsEpisodeRowAction.Pause -> "Pause"
        PocketCastsEpisodeRowAction.RetryPlayback -> "Retry playback"
        PocketCastsEpisodeRowAction.MarkUnplayed -> "Mark unplayed"
        PocketCastsEpisodeRowAction.Download -> "Download"
        PocketCastsEpisodeRowAction.CancelDownload -> "Cancel download"
    }
    fun queueLabel(action: PocketCastsQueueRowAction): String = when (action) {
        PocketCastsQueueRowAction.Next -> "Play next"
        PocketCastsQueueRowAction.Last -> "Play last"
        PocketCastsQueueRowAction.Remove -> "Remove from Up Next"
    }
}
