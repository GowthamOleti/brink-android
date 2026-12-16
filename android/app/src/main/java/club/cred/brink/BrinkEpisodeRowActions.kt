package club.cred.brink

import android.app.DownloadManager
import androidx.compose.runtime.Immutable
import club.cred.brink.thirdparty.PocketCastsEpisodeRowAction
import club.cred.brink.thirdparty.PocketCastsEpisodeRowActions
import club.cred.brink.thirdparty.PocketCastsQueueRowAction

@Immutable
internal data class BrinkEpisodeRowUi(
    val active: Boolean, val playing: Boolean, val editable: Boolean, val connected: Boolean, val loaded: Boolean,
    val primary: PocketCastsEpisodeRowAction, val primaryEnabled: Boolean, val queueSwipe: PocketCastsQueueRowAction?,
    val downloadStatus: Int?, val archived: Boolean, val liked: Boolean, val completed: Boolean, val queued: Boolean,
    val durationMs: Long, val resumePositionMs: Long, val compact: Boolean,
    /** Settings › Up Next › Full swipe left: Mark played sits at the trailing edge. */
    val edgeMarksPlayed: Boolean = false,
) {
    companion object {
        fun from(episode: Episode, state: BrinkState, hasModel: Boolean): BrinkEpisodeRowUi {
            val id = episode.id
            val active = state.current?.id == id
            val playing = active && state.playing
            val editable = !state.bulkWorking && !state.restoring && !state.loadFailed
            val primary = if (hasModel) BrinkEpisodeRowPolicy.primary(state, episode)
                else if (playing) PocketCastsEpisodeRowAction.Pause else PocketCastsEpisodeRowAction.Play
            val duration = if (active && state.durationMs > 0) state.durationMs else episode.durationSeconds * 1000L
            return BrinkEpisodeRowUi(active, playing, editable, state.connected, state.loaded, primary,
                if (hasModel) BrinkEpisodeRowPolicy.enabled(primary, state) else state.connected && editable,
                BrinkEpisodeRowPolicy.queue(state, id), state.downloads[id]?.status, id in state.archived, id in state.liked,
                id in state.completed, id in state.queueSet, duration, if (active) 0 else state.resumes[id]?.positionMs ?: 0L,
                state.librarySettings.inbox.compact, state.playbackSettings.swipeEdgeMarksPlayed)
        }
    }
}

internal object BrinkEpisodeRowPolicy {
    fun primary(state: BrinkState, episode: Episode): PocketCastsEpisodeRowAction {
        val active = state.current?.id == episode.id
        val status = state.downloads[episode.id]?.status
        return PocketCastsEpisodeRowActions.primary(state.playbackSettings.episodeRowDefault == BrinkEpisodeRowDefault.Play,
            active && !state.playbackError.isNullOrBlank(), active && (state.playing || state.playbackRequested), episode.id in state.completed,
            status == DownloadManager.STATUS_SUCCESSFUL,
            status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED,
            episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode))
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
