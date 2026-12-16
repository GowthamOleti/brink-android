package club.cred.brink.wear

import android.content.ComponentName
import android.content.Context
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class BrinkLocalState(
    val id: String,
    val title: String,
    val showTitle: String,
    val playing: Boolean,
    val positionMs: Long,
    val durationMs: Long,
    val speed: Float = 1f,
    val sleepUntil: Long = 0,
    val trimSilence: Boolean = false,
    val volumeBoost: Boolean = false,
    val seekable: Boolean = false,
    val playbackError: Boolean = false,
)

/**
 * Whether the watch player should show Pause. While the Wear OS output guard holds playback (no headphones or speaker
 * picked yet), Media3 keeps playWhenReady on but plays nothing, so the watch shows Play until audio can start.
 */
internal fun watchPlaying(playWhenReady: Boolean, playbackState: Int, error: Boolean, suppression: Int) =
    playWhenReady && playbackState != Player.STATE_ENDED && !error &&
        suppression != Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT

/** Activity-scoped controller for the watch's own playback service; released when the activity stops. */
class BrinkLocalPlayer(context: Context) {
    private val app = context.applicationContext
    private var future: ListenableFuture<MediaController>? = null
    private var controller: MediaController? = null
    private var ticker: Job? = null
    private val local = MutableStateFlow<BrinkLocalState?>(null)
    val state: StateFlow<BrinkLocalState?> = local.asStateFlow()
    private var pending: ((MediaController) -> Unit)? = null

    private val listener = object : Player.Listener {
        override fun onEvents(player: Player, events: Player.Events) { publish() }
    }

    fun connect(scope: CoroutineScope) {
        if (future != null) return
        val token = SessionToken(app, ComponentName(app, BrinkWatchPlaybackService::class.java))
        val building = MediaController.Builder(app, token).buildAsync()
        future = building
        building.addListener({
            if (future !== building) return@addListener
            val ready = try { building.get() } catch (_: Exception) { return@addListener }
            controller = ready
            ready.addListener(listener)
            pending?.invoke(ready); pending = null
            publish()
        }, ContextCompat.getMainExecutor(app))
        ticker = scope.launch {
            while (isActive) { delay(1_000); if (controller?.isPlaying == true || BrinkWatchControls.timer(app) != 0L) publish() }
        }
    }

    fun release() {
        ticker?.cancel(); ticker = null
        controller?.removeListener(listener)
        future?.let(MediaController::releaseFuture)
        future = null; controller = null; pending = null
    }

    fun play(episode: BrinkWatchEpisode) = play(episode.id, episode.resumeMs, episode.replica)

    fun play(id: String, positionMs: Long, replica: String? = null, exact: Boolean = false) = withController { player ->
        val current = player.currentMediaItem
        if (current?.mediaId != id || current.mediaMetadata.extras?.getString("brink.watch.replica") != replica) {
            player.setMediaItem(MediaItem.Builder().setMediaId(id).build(), positionMs)
            player.prepare()
        } else {
            if (exact) player.seekTo(positionMs)
            else if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
        player.play()
    }

    fun toggle() = withController {
        if (it.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_UNSUITABLE_AUDIO_OUTPUT) {
            // Held for an output: Play asks again, which reopens the system output switcher.
            it.pause(); it.play()
        } else if ((it.isPlaying || it.playWhenReady) && it.playerError == null) it.pause() else {
            if (it.playbackState == Player.STATE_ENDED) it.seekTo(0)
            if (it.playbackState == Player.STATE_IDLE) it.prepare()
            it.play()
        }
    }
    fun back() = withController { it.seekBack() }
    fun forward() = withController { it.seekForward() }
    fun seekTo(id: String, positionMs: Long) {
        val player = controller ?: return
        if (player.currentMediaItem?.mediaId == id && player.isCurrentMediaItemSeekable && player.duration > 0) {
            player.seekTo(positionMs.coerceIn(0, player.duration))
        }
    }
    fun pauseForHandoff(id: String, fallback: Long): Long {
        val player = controller ?: return fallback
        if (player.currentMediaItem?.mediaId != id) return fallback
        player.pause()
        return player.currentPosition.coerceAtLeast(0)
    }
    fun speed(value: Float) = withController { if (value.isFinite() && value in .5f..3f) it.setPlaybackSpeed(value) }
    fun effects(trim: Boolean, boost: Boolean) = withController { controller ->
        controller.sendCustomCommand(BrinkWatchControls.effectsCommand, BrinkWatchControls.effectsArgs(trim, boost))
            .addListener({ publish() }, ContextCompat.getMainExecutor(app))
    }
    fun resolveConflict(episode: BrinkWatchEpisode, keepWatch: Boolean) = withController { controller ->
        controller.sendCustomCommand(BrinkWatchControls.resolveCommand, BrinkWatchControls.resolveArgs(episode, keepWatch))
            .addListener({ publish() }, ContextCompat.getMainExecutor(app))
    }
    fun volume(up: Boolean) {
        app.getSystemService(android.media.AudioManager::class.java).adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
            if (up) android.media.AudioManager.ADJUST_RAISE else android.media.AudioManager.ADJUST_LOWER,
            android.media.AudioManager.FLAG_SHOW_UI)
    }
    fun sleep(minutes: Int) = withController { controller ->
        controller.sendCustomCommand(BrinkWatchControls.command, BrinkWatchControls.timerArgs(minutes))
            .addListener({ publish() }, ContextCompat.getMainExecutor(app))
    }

    /** Stops playback before its file is deleted. */
    fun forget(id: String) = withController { if (it.currentMediaItem?.mediaId == id) { it.stop(); it.clearMediaItems() } }

    private fun withController(action: (MediaController) -> Unit) {
        controller?.let(action) ?: run { pending = action }
    }

    private fun publish() {
        val player = controller ?: return
        val item = player.currentMediaItem
        local.value = item?.let {
            BrinkLocalState(it.mediaId, it.mediaMetadata.title?.toString().orEmpty(), it.mediaMetadata.artist?.toString().orEmpty(),
                watchPlaying(player.playWhenReady, player.playbackState, player.playerError != null, player.playbackSuppressionReason),
                player.currentPosition.coerceAtLeast(0),
                player.duration.coerceAtLeast(0), player.playbackParameters.speed, BrinkWatchControls.timer(app),
                BrinkWatchControls.trim(app), BrinkWatchControls.boost(app), player.isCurrentMediaItemSeekable, player.playerError != null)
        }
    }
}
