package club.cred.brink

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.common.Player

internal data class BrinkWidgetLiveState(
    val episodeId: String? = null, val title: String = "", val showTitle: String = "",
    val artworkUrl: String = "", val artworkRes: Int = 0,
    val positionMs: Long = 0, val durationMs: Long = 0,
    val playbackState: Int = Player.STATE_IDLE, val playWhenReady: Boolean = false,
    val error: Boolean = false, val restoreEpoch: Long = BrinkStorage.restoreEpoch(),
    val isPlaying: Boolean = playWhenReady && playbackState == Player.STATE_READY,
    val playbackSpeed: Float = 1f,
    val upcoming: List<String> = emptyList(),
)
internal enum class BrinkWidgetPhase { Empty, Paused, Playing, Buffering, Error, Restoring }
internal data class BrinkWidgetEpisode(
    val id: String,
    val title: String,
    val remainingMs: Long,
    val artworkUrl: String = "",
    val artworkRes: Int = 0,
)
internal data class BrinkWidgetState(
    val episodeId: String? = null, val title: String = "Ready when you are", val showTitle: String = "Choose an episode in Brink",
    val artworkUrl: String = "", val artworkRes: Int = 0, val positionMs: Long = 0, val durationMs: Long = 0,
    val phase: BrinkWidgetPhase = BrinkWidgetPhase.Empty, val offline: Boolean = false,
    val upcoming: List<BrinkWidgetEpisode> = emptyList(),
) {
    val enabled: Boolean get() = episodeId != null && phase != BrinkWidgetPhase.Restoring
    val pause: Boolean get() = phase == BrinkWidgetPhase.Playing || phase == BrinkWidgetPhase.Buffering
    val progress: Int get() = if (durationMs <= 0) 0 else (positionMs.coerceIn(0, durationMs).toDouble() / durationMs * 1000).toInt()
    val detail: String get() = when (phase) {
        BrinkWidgetPhase.Restoring -> "Restoring your library"
        BrinkWidgetPhase.Empty -> showTitle
        BrinkWidgetPhase.Buffering -> "Loading audio…"
        BrinkWidgetPhase.Error -> if (offline) "Offline · tap play to retry" else "Playback stopped · tap play to retry"
        else -> if (offline) "Offline · $showTitle" else showTitle
    }
    /** What the widget draws: [title] and [detail] in the app language. The English properties stay for tests. */
    fun title(context: Context): String = when {
        episodeId != null -> title
        title == "Ready when you are" -> context.getString(R.string.brink_ui_ready_when_you_are_aec132)
        title == "Open Brink" -> context.getString(R.string.brink_ui_open_brink_e18465)
        else -> title
    }
    fun detail(context: Context): String = when (phase) {
        BrinkWidgetPhase.Restoring -> context.getString(R.string.brink_ui_restoring_your_library_61bde3)
        BrinkWidgetPhase.Empty -> if (episodeId == null && showTitle == "Choose an episode in Brink")
            context.getString(R.string.brink_ui_choose_an_episode_in_brink_906343) else showTitle
        BrinkWidgetPhase.Buffering -> context.getString(R.string.brink_ui_loading_audio_011ae4)
        BrinkWidgetPhase.Error -> context.getString(if (offline) R.string.brink_ui_offline_tap_play_to_retry_3e2034
            else R.string.brink_ui_playback_stopped_tap_play_to_retry_f62891)
        else -> if (offline) context.getString(R.string.brink_ui_offline_947a0a, showTitle) else showTitle
    }
}
internal object BrinkWidgetStateReader {
    fun phase(episodeId: String?, state: Int, playWhenReady: Boolean, error: Boolean, restoring: Boolean): BrinkWidgetPhase = when {
        restoring -> BrinkWidgetPhase.Restoring
        episodeId == null -> BrinkWidgetPhase.Empty
        error -> BrinkWidgetPhase.Error
        playWhenReady && state == Player.STATE_BUFFERING -> BrinkWidgetPhase.Buffering
        playWhenReady && state == Player.STATE_READY -> BrinkWidgetPhase.Playing
        else -> BrinkWidgetPhase.Paused
    }
    const val LARGE_QUEUE_LIMIT = 9

    fun rows(height: Int) = if (height < 160) 0
        else (((height - 160 - 58) / 66).coerceAtLeast(0) + 1).coerceAtMost(LARGE_QUEUE_LIMIT)

    /** Resolve at most nine extra previews, only for the large player widget. */
    fun read(context: Context, live: BrinkWidgetLiveState?, forceRestoring: Boolean = false, rowCount: Int = 0): BrinkWidgetState = BrinkStorage.transaction(context) {
        if (forceRestoring || BrinkStorage.restoring) return@transaction BrinkWidgetState(title = "Brink", showTitle = "", phase = BrinkWidgetPhase.Restoring)
        val current = live?.takeIf { it.restoreEpoch == BrinkStorage.restoreEpoch() }
        val saved = if (current == null) BrinkPlaybackStore(context).existingSnapshot() else null
        val savedId = saved?.currentId ?: saved?.queue?.firstOrNull()
        val id = current?.episodeId ?: savedId
        val preview = id?.let { BrinkCatalogStore.preview(context, it) }
        if (id == null || preview == null && current?.title.isNullOrBlank()) return@transaction BrinkWidgetState()
        val offline = try {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager.activeNetwork
            network == null || manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true
        } catch (_: SecurityException) { false }
        val upcoming = if (rowCount <= 0) emptyList() else {
            val ids = (current?.upcoming ?: saved?.queue.orEmpty()).asSequence()
                .filter { it != id }.take(rowCount.coerceAtMost(LARGE_QUEUE_LIMIT)).toList()
            val progress = BrinkProgress(context)
            BrinkCatalogStore.previews(context, ids).filterNotNull().map {
                val duration = it.durationSeconds.coerceIn(0, Long.MAX_VALUE / 1000) * 1000
                BrinkWidgetEpisode(it.id, it.title.take(160), (duration - progress.widgetPosition(it.id)).coerceAtLeast(0),
                    it.artworkUrl, it.artwork)
            }
        }
        BrinkWidgetState(id, (current?.title?.ifBlank { null } ?: preview?.title.orEmpty()).take(200),
            (current?.showTitle?.ifBlank { null } ?: preview?.showTitle.orEmpty()).take(160),
            current?.artworkUrl?.ifBlank { null } ?: preview?.artworkUrl.orEmpty(), current?.artworkRes?.takeIf { it != 0 } ?: preview?.artwork ?: 0,
            (current?.positionMs ?: saved?.positionMs ?: 0).coerceAtLeast(0),
            (current?.durationMs?.takeIf { it > 0 } ?: preview?.durationSeconds?.let { it.coerceIn(0, Long.MAX_VALUE / 1000) * 1000 } ?: 0).coerceAtLeast(0),
            phase(id, current?.playbackState ?: Player.STATE_IDLE, current?.playWhenReady == true, current?.error == true, false), offline, upcoming)
    }
}
