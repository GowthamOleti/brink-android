package club.cred.brink

import androidx.core.net.toUri

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.util.concurrent.atomic.AtomicBoolean

internal enum class BrinkWidgetAction { PlayPause, Back, Forward, Queue, Resume }
internal object BrinkWidgetIntents {
    const val ACTION = "club.cred.brink.WIDGET_PLAYBACK"
    fun intent(context: Context, widgetId: Int, action: BrinkWidgetAction): Intent = Intent(context, BrinkWidgetActionReceiver::class.java)
        .setAction(ACTION).setData("brink-widget://control/$widgetId/${action.name}".toUri())
    fun action(context: Context, widgetId: Int, action: BrinkWidgetAction): PendingIntent = PendingIntent.getBroadcast(context,
        widgetId, intent(context, widgetId, action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    fun target(context: Context, widgetId: Int, action: BrinkWidgetAction, episodeId: String): PendingIntent {
        val intent = intent(context, widgetId, action).apply {
            data = data!!.buildUpon().appendQueryParameter("target", BrinkFeedParser.stableId(episodeId)).build()
            putExtra("episode", episodeId)
            putExtra("epoch", BrinkStorage.restoreEpoch())
        }
        return PendingIntent.getBroadcast(context, widgetId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }
    @Suppress("UNUSED_PARAMETER")
    fun open(context: Context, widgetId: Int, episodeId: String?): PendingIntent = PendingIntent.getActivity(context,
        widgetId, BrinkLauncherShortcuts.intent(context, BrinkShortcutTarget.Player),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    fun parse(intent: Intent): BrinkWidgetAction? {
        if (intent.action != ACTION || intent.data?.scheme != "brink-widget" || intent.data?.host != "control") return null
        val paths = intent.data?.pathSegments.orEmpty()
        if (paths.size != 2 || paths[0].toIntOrNull()?.let { it >= 0 } != true) return null
        return BrinkWidgetAction.entries.firstOrNull { it.name == paths[1] }
    }
}
internal object BrinkWidgetCommandPolicy {
    fun shouldPause(playWhenReady: Boolean, state: Int, error: Boolean): Boolean = playWhenReady && state != Player.STATE_ENDED && !error
    fun readyAfterPlay(hasItem: Boolean, playWhenReady: Boolean): Boolean = hasItem && playWhenReady
    fun valid(epoch: Long): Boolean = !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch()
}

/** Bound transient controller/timeline copies during rapid launcher taps, while allowing a normal double tap. */
internal class BrinkWidgetCommandGate(private val maximum: Int = 2) {
    private var active = 0
    @Synchronized fun acquire(): Lease? {
        if (active >= maximum) return null
        active++
        return Lease { synchronized(this) { active-- } }
    }
    class Lease(private val release: () -> Unit) {
        private val closed = AtomicBoolean()
        fun close() { if (closed.compareAndSet(false, true)) release() }
    }
}

/** A timeout, disconnect and player acknowledgement can race; controller/receiver ownership ends exactly once. */
internal class BrinkWidgetCommandLifetime(private val onFinish: (Boolean) -> Unit) {
    private val completed = AtomicBoolean()
    val finished: Boolean get() = completed.get()
    fun finish(failed: Boolean) { if (completed.compareAndSet(false, true)) onFinish(failed) }
    fun expire() = finish(true)
}

/** User taps connect to the same MediaSession. No new player, feed refresh or independent queue exists here. */
class BrinkWidgetActionReceiver : BroadcastReceiver() {
    companion object { private val connections = BrinkWidgetCommandGate() }
    override fun onReceive(context: Context, intent: Intent) {
        val action = BrinkWidgetIntents.parse(intent) ?: return
        if (BrinkStorage.restoring) { BrinkPlayerWidgets.refresh(context); return }
        val target = intent.getStringExtra("episode")
        if (action == BrinkWidgetAction.Queue || action == BrinkWidgetAction.Resume) {
            if (target.isNullOrBlank() || intent.getLongExtra("epoch", -1) != BrinkStorage.restoreEpoch()) {
                BrinkPlayerWidgets.refresh(context)
                if (action == BrinkWidgetAction.Queue) {
                    // Launchers retain old queue intents across a post-restore process restart.
                    val pending = goAsync()
                    try { BrinkHomeWidgets.refresh(context) { pending.finish() } }
                    catch (_: RuntimeException) { pending.finish() }
                }
                return
            }
        }
        val lease = connections.acquire() ?: run { BrinkPlayerWidgets.refresh(context); return }
        val pending = try { goAsync() } catch (_: Exception) { lease.close(); return }
        val main = Handler(Looper.getMainLooper())
        val epoch = BrinkStorage.restoreEpoch()
        val future = try {
            MediaController.Builder(context.applicationContext, SessionToken(context, ComponentName(context, BrinkPlaybackService::class.java))).buildAsync()
        } catch (_: Exception) {
            try { pending.finish() } finally { lease.close() }
            BrinkPlayerWidgets.actionFailed(context); return
        }
        var controller: MediaController? = null
        var listener: Player.Listener? = null
        var timeout: Runnable? = null
        val lifetime = BrinkWidgetCommandLifetime { failed ->
            timeout?.let(main::removeCallbacks)
            try {
                listener?.let { controller?.removeListener(it) }
            } finally {
                try { MediaController.releaseFuture(future) } finally {
                    if (failed) BrinkPlayerWidgets.actionFailed(context) else BrinkPlayerWidgets.refresh(context)
                    try { pending.finish() } finally { lease.close() }
                }
            }
        }
        fun finish(failed: Boolean) = lifetime.finish(failed)
        timeout = Runnable { lifetime.expire() }.also { main.postDelayed(it, 8_000) }
        try { future.addListener({
            if (lifetime.finished) return@addListener
            if (!BrinkWidgetCommandPolicy.valid(epoch)) { finish(false); return@addListener }
            try {
                val player = future.get().also { controller = it }
                if (action == BrinkWidgetAction.Queue) {
                    val result = player.sendCustomCommand(BrinkEpisodeCommands.command,
                        BrinkEpisodeCommands.args(BrinkEpisodeCommand.PlayQueued, target, epoch))
                    result.addListener({
                        finish(runCatching { result.get().resultCode < 0 }.getOrDefault(true))
                    }, ContextCompat.getMainExecutor(context))
                    return@addListener
                }
                val pause = BrinkWidgetCommandPolicy.shouldPause(player.playWhenReady, player.playbackState, player.playerError != null)
                val initial = player.currentPosition
                fun acknowledged(): Boolean = when (action) {
                    BrinkWidgetAction.Queue -> false
                    BrinkWidgetAction.Resume -> player.playWhenReady && player.currentMediaItem?.mediaId == target
                    BrinkWidgetAction.PlayPause -> if (pause) !player.playWhenReady
                        else BrinkWidgetCommandPolicy.readyAfterPlay(player.currentMediaItem != null, player.playWhenReady)
                    BrinkWidgetAction.Back -> player.currentPosition != initial || initial == 0L
                    BrinkWidgetAction.Forward -> player.currentPosition != initial || player.duration >= 0 && initial >= player.duration
                }
                listener = object : Player.Listener {
                    override fun onEvents(player: Player, events: Player.Events) {
                        if (!BrinkWidgetCommandPolicy.valid(epoch)) finish(false)
                        else if (player.playerError != null) finish(true)
                        else if (acknowledged()) finish(false)
                    }
                }.also(player::addListener)
                when (action) {
                    BrinkWidgetAction.Queue -> Unit
                    BrinkWidgetAction.Resume -> {
                        if (player.currentMediaItem?.mediaId != target) { finish(false); return@addListener }
                        player.play()
                    }
                    BrinkWidgetAction.PlayPause -> {
                        if (!player.isCommandAvailable(Player.COMMAND_PLAY_PAUSE)) { finish(true); return@addListener }
                        if (pause) player.pause() else {
                            if (player.playbackState == Player.STATE_IDLE || player.playerError != null || player.currentMediaItem == null) player.prepare()
                            player.play()
                        }
                    }
                    BrinkWidgetAction.Back -> if (player.isCommandAvailable(Player.COMMAND_SEEK_BACK)) player.seekBack() else { finish(true); return@addListener }
                    BrinkWidgetAction.Forward -> if (player.isCommandAvailable(Player.COMMAND_SEEK_FORWARD)) player.seekForward() else { finish(true); return@addListener }
                }
                if (acknowledged()) finish(false)
            } catch (_: Exception) { finish(true) }
        }, ContextCompat.getMainExecutor(context)) } catch (_: Exception) { finish(true) }
    }
}
