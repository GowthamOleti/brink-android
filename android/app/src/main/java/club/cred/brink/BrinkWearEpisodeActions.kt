package club.cred.brink

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import club.cred.brink.wear.protocol.*
import com.google.android.gms.wearable.Wearable

/** Private receiver keeps a watch request alive until the single playback service acknowledges it. */
class BrinkWearEpisodeActionReceiver : BroadcastReceiver() {
    companion object {
        const val HANDOFF = "club.cred.brink.WEAR_HANDOFF"
        const val ACTION = "club.cred.brink.WEAR_PLAY_EPISODE"
        private val gate = BrinkWidgetCommandGate(2)
        internal fun valid(request: BrinkWearPlayEpisode, current: String?, pending: List<String>): Boolean =
            current.orEmpty() == request.expectedCurrentId && request.episodeId in pending && request.episodeId != current
    }
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action !in setOf(ACTION, HANDOFF)) return
        val handoff = if (intent.action == HANDOFF) runCatching { BrinkWearHandoff(intent.getStringExtra("episode").orEmpty(), intent.getLongExtra("position", -1)) }.getOrNull() ?: return else null
        val request = if (handoff == null) runCatching { BrinkWearPlayEpisode(intent.getStringExtra("episode").orEmpty(), intent.getStringExtra("current").orEmpty()) }.getOrNull() ?: return else null
        val command = when (intent.getStringExtra("path")) {
            BrinkWearProtocol.NEXT_PATH -> BrinkEpisodeCommand.PlayNext
            BrinkWearProtocol.REMOVE_PATH -> BrinkEpisodeCommand.RemoveQueued
            else -> BrinkEpisodeCommand.PlayQueued
        }
        val node = intent.getStringExtra("node")?.takeIf { it.isNotBlank() && it.length <= 200 } ?: return
        val lease = gate.acquire() ?: return
        val pending = goAsync()
        val app = context.applicationContext
        val epoch = BrinkStorage.restoreEpoch()
        val main = Handler(Looper.getMainLooper())
        val future = try { MediaController.Builder(app, SessionToken(app, ComponentName(app, BrinkPlaybackService::class.java))).buildAsync() }
            catch (_: Exception) { pending.finish(); lease.close(); return }
        var finished = false
        var timeout: Runnable? = null
        fun finish(success: Boolean) {
            if (finished) return
            finished = true; timeout?.let(main::removeCallbacks)
            MediaController.releaseFuture(future)
            Wearable.getMessageClient(app).sendMessage(node, BrinkWearProtocol.RESULT_PATH,
                BrinkWearCodec.encodeResult(BrinkWearResult(success, if (success) "" else app.getString(if (handoff != null) R.string.brink_ui2_wear_handoff_failed else R.string.brink_ui2_wear_queue_changed))))
            lease.close(); pending.finish()
        }
        timeout = Runnable { finish(false) }.also { main.postDelayed(it, 8_000) }
        future.addListener({
            if (finished) return@addListener
            try {
                val controller = future.get()
                val queued = (controller.currentMediaItemIndex + 1 until minOf(controller.mediaItemCount, controller.currentMediaItemIndex + 1 + BrinkWearProtocol.MAX_UP_NEXT)).map { controller.getMediaItemAt(it).mediaId }
                val current = controller.currentMediaItem?.mediaId
                // A detached queue lives in storage. PlayQueued and RemoveQueued validate membership
                // on the ordered writer. Never use PlayNext to resurrect a removed detached item.
                val allowed = request == null || if (current == null) {
                    request.expectedCurrentId.isEmpty() && command != BrinkEpisodeCommand.PlayNext
                } else valid(request, current, queued)
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || !allowed) { finish(false); return@addListener }
                val result = controller.sendCustomCommand(BrinkEpisodeCommands.command, if (handoff != null) BrinkEpisodeCommands.args(BrinkEpisodeCommand.PlayFrom, handoff.episodeId, epoch, handoff.positionMs)
                    else BrinkEpisodeCommands.args(command, requireNotNull(request).episodeId, epoch))
                result.addListener({
                    val success = runCatching { result.get().resultCode == SessionResult.RESULT_SUCCESS }.getOrDefault(false)
                    if (success && current == null) BrinkGoogleSync.playbackChanged(app)
                    finish(success)
                }, ContextCompat.getMainExecutor(app))
            } catch (_: Exception) { finish(false) }
        }, ContextCompat.getMainExecutor(app))
    }
}
