package club.cred.brink

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import club.cred.brink.wear.protocol.*
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit

/** Small retryable RPCs let WorkManager own durable retries without keeping a large channel/service alive. */
internal object BrinkWearPeerEndpoint {
    private val executor = Executors.newFixedThreadPool(2)
    private val capacity = Semaphore(4)
    private var files: BrinkWearFileSource? = null
    fun request(context: Context, node: String, path: String, data: ByteArray): Task<ByteArray> {
        if (path != BrinkWearPeerProtocol.PATH || node.isBlank() || node.length > 200 || !capacity.tryAcquire())
            return Tasks.forResult(BrinkWearPeerCodec.response(BrinkPeerResponse.Error(BrinkPeerStatus.Busy)))
        return Tasks.call(executor) {
            try {
                val request = BrinkWearPeerCodec.request(data)
                val response = when (request) {
                    is BrinkPeerRequest.Sync -> if (request.changes.any { it.dirty }) syncThroughService(context, node, data)
                        else BrinkWearSyncStore.exchange(context, node, request, emptySet())
                    else -> {
                        val source = synchronized(this) { files ?: BrinkWearFileSource(context.applicationContext).also { files = it } }
                        source.read(request)
                    }
                }
                BrinkWearPeerCodec.response(response)
            } catch (_: Exception) { BrinkWearPeerCodec.response(BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable)) }
            finally { capacity.release() }
        }
    }
    private fun syncThroughService(context: Context, node: String, data: ByteArray): BrinkPeerResponse {
        val result = CompletableFuture<BrinkPeerResponse>()
        val main = Handler(Looper.getMainLooper())
        main.post {
            val future = MediaController.Builder(context, SessionToken(context, ComponentName(context, BrinkPlaybackService::class.java))).buildAsync()
            var closed = false
            var timeout: Runnable? = null
            fun finish(value: BrinkPeerResponse) {
                if (closed) return
                closed = true; timeout?.let(main::removeCallbacks); MediaController.releaseFuture(future); result.complete(value)
            }
            timeout = Runnable { finish(BrinkPeerResponse.Error(BrinkPeerStatus.Busy)) }.also { main.postDelayed(it, 9_000) }
            future.addListener({
                if (closed) return@addListener
                try {
                    val reply = future.get().sendCustomCommand(BrinkWearSyncCommands.command, Bundle().apply { putString("node", node); putByteArray("request", data) })
                    reply.addListener({
                        val value = runCatching { reply.get().extras.getByteArray("response")?.let(BrinkWearPeerCodec::response) }.getOrNull()
                        finish(value ?: BrinkPeerResponse.Error(BrinkPeerStatus.Busy))
                    }, ContextCompat.getMainExecutor(context))
                } catch (_: Exception) { finish(BrinkPeerResponse.Error(BrinkPeerStatus.Busy)) }
            }, ContextCompat.getMainExecutor(context))
        }
        return result.get(12, TimeUnit.SECONDS)
    }
}
