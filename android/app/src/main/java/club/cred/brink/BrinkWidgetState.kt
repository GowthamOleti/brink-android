package club.cred.brink

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import androidx.media3.common.Player
import org.json.JSONObject

internal data class BrinkWidgetLiveState(
    val episodeId: String? = null, val title: String = "", val showTitle: String = "",
    val artworkUrl: String = "", val artworkRes: Int = 0,
    val positionMs: Long = 0, val durationMs: Long = 0,
    val playbackState: Int = Player.STATE_IDLE, val playWhenReady: Boolean = false,
    val error: Boolean = false, val restoreEpoch: Long = BrinkStorage.restoreEpoch(),
    val isPlaying: Boolean = playWhenReady && playbackState == Player.STATE_READY,
    val playbackSpeed: Float = 1f,
)
internal enum class BrinkWidgetPhase { Empty, Paused, Playing, Buffering, Error, Restoring }
internal data class BrinkWidgetState(
    val episodeId: String? = null, val title: String = "Ready when you are", val showTitle: String = "Choose an episode in Brink",
    val artworkUrl: String = "", val artworkRes: Int = 0, val positionMs: Long = 0, val durationMs: Long = 0,
    val phase: BrinkWidgetPhase = BrinkWidgetPhase.Empty, val offline: Boolean = false,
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
    /** Read only the small session record and its one preview, never the legacy whole-library fallback. */
    fun read(context: Context, live: BrinkWidgetLiveState?, forceRestoring: Boolean = false): BrinkWidgetState = BrinkStorage.transaction(context) {
        if (forceRestoring || BrinkStorage.restoring) return@transaction BrinkWidgetState(title = "Brink", showTitle = "", phase = BrinkWidgetPhase.Restoring)
        val current = live?.takeIf { it.restoreEpoch == BrinkStorage.restoreEpoch() }
        val saved = if (current == null) BrinkStorage.read(context, "playback")?.let(::JSONObject) else null
        val savedId = saved?.optString("current")?.takeUnless { it.isBlank() || it == "null" }
            ?: saved?.optJSONArray("queue")?.optString(0)?.takeIf { it.isNotBlank() }
        val id = current?.episodeId ?: savedId
        val preview = id?.let { BrinkCatalogStore.preview(context, it) }
        if (id == null || preview == null && current?.title.isNullOrBlank()) return@transaction BrinkWidgetState()
        val offline = try {
            val manager = context.getSystemService(ConnectivityManager::class.java)
            val network = manager.activeNetwork
            network == null || manager.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) != true
        } catch (_: SecurityException) { false }
        BrinkWidgetState(id, (current?.title?.ifBlank { null } ?: preview?.title.orEmpty()).take(200),
            (current?.showTitle?.ifBlank { null } ?: preview?.showTitle.orEmpty()).take(160),
            current?.artworkUrl?.ifBlank { null } ?: preview?.artworkUrl.orEmpty(), current?.artworkRes?.takeIf { it != 0 } ?: preview?.artwork ?: 0,
            (current?.positionMs ?: saved?.optLong("position", 0) ?: 0).coerceAtLeast(0),
            (current?.durationMs?.takeIf { it > 0 } ?: preview?.durationSeconds?.let { it.coerceIn(0, Long.MAX_VALUE / 1000) * 1000 } ?: 0).coerceAtLeast(0),
            phase(id, current?.playbackState ?: Player.STATE_IDLE, current?.playWhenReady == true, current?.error == true, false), offline)
    }
}
