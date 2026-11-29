package club.cred.brink.wear

import android.content.Context
import androidx.work.*
import club.cred.brink.wear.protocol.*
import com.google.android.gms.wearable.CapabilityClient
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import java.util.concurrent.TimeUnit

internal object BrinkWatchPlaybackPresence {
    data class Value(val id: String?, val playing: Boolean)
    @Volatile var value = Value(null, false)
}

/** Paired transport does not require public internet access. One small, bounded request at a time. */
internal class BrinkWatchPeerClient(context: Context) {
    private val app = context.applicationContext
    suspend fun phone(): String? = withTimeoutOrNull(15_000) {
        val nodes = Wearable.getCapabilityClient(app).getCapability(BrinkWearPeerProtocol.CAPABILITY, CapabilityClient.FILTER_REACHABLE).await().nodes
        (nodes.firstOrNull { it.isNearby } ?: nodes.firstOrNull())?.id
    }
    suspend fun call(node: String, request: BrinkPeerRequest): BrinkPeerResponse = withTimeoutOrNull(25_000) {
        BrinkWearPeerCodec.response(Wearable.getMessageClient(app).sendRequest(node, BrinkWearPeerProtocol.PATH, BrinkWearPeerCodec.request(request)).await())
    } ?: BrinkPeerResponse.Error(BrinkPeerStatus.Unavailable)
}

object BrinkWatchSync {
    private const val IMMEDIATE = "brink-watch-peer-sync"
    private const val PERIODIC = "brink-watch-peer-sync-periodic"
    fun enabled(context: Context) = context.getSharedPreferences("watch-peer", Context.MODE_PRIVATE).getBoolean("enabled", true)
    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences("watch-peer", Context.MODE_PRIVATE).edit().putBoolean("enabled", enabled).apply()
        if (enabled) { install(context); schedule(context, fresh = true) } else {
            WorkManager.getInstance(context).cancelUniqueWork(IMMEDIATE); WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
        }
    }
    fun install(context: Context) {
        if (!enabled(context)) return
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BrinkWatchSyncWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build())
    }
    fun schedule(context: Context, fresh: Boolean = false) {
        if (!enabled(context)) return
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE, if (fresh) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<BrinkWatchSyncWorker>().setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS).build())
    }
    fun syncNow(context: Context) {
        WorkManager.getInstance(context).enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.REPLACE,
            OneTimeWorkRequestBuilder<BrinkWatchSyncWorker>().setInputData(workDataOf("manual" to true)).build())
    }
}

class BrinkWatchSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        if (!BrinkWatchSync.enabled(applicationContext) && !inputData.getBoolean("manual", false)) return@withContext Result.success()
        val library = BrinkWatchApplication.library(applicationContext)
        if (library.entries.value.none { !it.id.startsWith("resume:") }) return@withContext Result.success()
        try {
            val client = BrinkWatchPeerClient(applicationContext)
            val node = client.phone() ?: return@withContext Result.retry()
            var busy = false
            repeat(2) {
                currentCoroutineContext().ensureActive()
                val changes = library.syncChanges().filterNot { it.id.startsWith("resume:") }
                if (changes.isEmpty()) return@withContext Result.success()
                val reply = client.call(node, BrinkPeerRequest.Sync(changes)) as? BrinkPeerResponse.Sync ?: return@withContext Result.retry()
                val playing = BrinkWatchPlaybackPresence.value.takeIf { it.playing }?.id
                reply.entries.forEach { entry -> changes.firstOrNull { it.id == entry.id && it.replica == entry.replica && it.sequence == entry.sequence }?.let { sent ->
                    library.applySync(sent, entry, playing)
                    busy = busy || entry.status == BrinkPeerStatus.Busy
                } }
                if (library.syncChanges().none { it.dirty && !it.id.startsWith("resume:") } || busy) {
                    return@withContext if (busy) Result.retry() else Result.success()
                }
            }
            Result.retry()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { Result.retry() }
    }
}

class BrinkWatchPeerListener : WearableListenerService() {
    override fun onCapabilityChanged(info: com.google.android.gms.wearable.CapabilityInfo) {
        if (info.name == BrinkWearPeerProtocol.CAPABILITY && info.nodes.isNotEmpty()) BrinkWatchSync.schedule(this, fresh = true)
    }
}
