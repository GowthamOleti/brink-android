package club.cred.brink.wear

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkWearText
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume

object BrinkWatchDownloads {
    private const val WORK = "brink-watch-downloads"

    fun save(context: Context, episode: BrinkRemoteEpisode, positionMs: Long = 0, phoneTransfer: Boolean = false): BrinkWatchStoragePolicy.Admission {
        val admission = BrinkWatchApplication.library(context).add(episode, System.currentTimeMillis(), positionMs, phoneTransfer)
        if (admission == BrinkWatchStoragePolicy.Admission.Added) schedule(context)
        return admission
    }

    fun retry(context: Context, id: String) {
        BrinkWatchApplication.library(context).retry(id)
        schedule(context)
    }

    /** One serial worker drains the queue, so the watch never runs several large transfers at once. */
    fun schedule(context: Context) {
        val request = OneTimeWorkRequestBuilder<BrinkWatchDownloadWorker>()
            .setConstraints(Constraints.Builder().setRequiresStorageNotLow(true).build())
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

/** Retry decisions kept pure for host tests. */
object BrinkWatchDownloadPolicy {
    const val MAX_ATTEMPTS = 5
    const val NETWORK_TIMEOUT_MS = 30_000

    fun failureText(outcome: BrinkWatchTransferOutcome): String? = when (outcome) {
        BrinkWatchTransferOutcome.TooLarge -> "Too large for the watch"
        BrinkWatchTransferOutcome.NoSpace -> "Not enough space on the watch"
        BrinkWatchTransferOutcome.StreamOnly -> "This episode is only available to stream on your phone"
        is BrinkWatchTransferOutcome.Failed -> outcome.reason
        else -> null
    }

    /** Too-large and no-space never fix themselves by retrying; transient failures retry a bounded number of times. */
    fun retryable(outcome: BrinkWatchTransferOutcome, attempt: Int): Boolean = when (outcome) {
        BrinkWatchTransferOutcome.Stopped -> true
        is BrinkWatchTransferOutcome.Failed -> attempt + 1 < MAX_ATTEMPTS
        else -> false
    }
}

class BrinkWatchDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    private val library = BrinkWatchApplication.library(context)

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        while (!isStopped) {
            val next = library.pending().firstOrNull() ?: return@withContext Result.success()
            val privateResult = if (next.phoneTransfer) try {
                val client = BrinkWatchPeerClient(applicationContext)
                client.phone()?.let { node -> BrinkWatchPrivateTransfer(library).run(next) { request -> client.call(node, request) } }
                    ?: BrinkWatchPrivateResult.Unavailable
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
              catch (_: Exception) { BrinkWatchPrivateResult.Finished(BrinkWatchTransferOutcome.Failed("Reconnect your phone to resume the copy")) }
                else BrinkWatchPrivateResult.Unavailable
            when (privateResult) {
                BrinkWatchPrivateResult.Continue -> { BrinkWatchDownloads.schedule(applicationContext); return@withContext Result.success() }
                is BrinkWatchPrivateResult.Finished -> {
                    if (privateResult.outcome is BrinkWatchTransferOutcome.Complete) {
                        if (publish(next, privateResult.outcome.bytes)) BrinkWatchSync.schedule(applicationContext)
                        continue
                    }
                    if (privateResult.outcome == BrinkWatchTransferOutcome.Stopped) { library.partFileFor(next).delete(); continue }
                    val text = BrinkWatchDownloadPolicy.failureText(privateResult.outcome).orEmpty()
                    if (BrinkWatchDownloadPolicy.retryable(privateResult.outcome, runAttemptCount)) {
                        library.updateDownload(next) { it.copy(state = BrinkWatchDownloadState.Queued, failure = text) }
                        return@withContext Result.retry()
                    }
                    library.updateDownload(next) { it.copy(state = BrinkWatchDownloadState.Failed, failure = text) }; continue
                }
                BrinkWatchPrivateResult.Unavailable -> {
                    if (!BrinkWearText.isHttpsUrl(next.audioUrl)) {
                        library.updateDownload(next) { it.copy(state = if (runAttemptCount < 4) BrinkWatchDownloadState.Queued else BrinkWatchDownloadState.Failed,
                            failure = "Keep the phone connected and download this episode on the phone first") }
                        return@withContext if (runAttemptCount < 4) Result.retry() else Result.success()
                    }
                    // A private part is never appended to an independently fetched publisher enclosure.
                    if (next.transferDigest.isNotEmpty()) {
                        library.partFileFor(next).delete()
                        library.updateDownload(next) { it.copy(transferDigest = "", transferSize = 0, downloadedBytes = 0) }
                    }
                }
            }
            val handle = BrinkWatchNetwork.highBandwidth(applicationContext, BrinkWatchDownloadPolicy.NETWORK_TIMEOUT_MS)
            if (handle == null) {
                // Wear routes small traffic over the phone's Bluetooth proxy; podcast audio waits for Wi-Fi or LTE.
                library.updateDownload(next) { it.copy(state = BrinkWatchDownloadState.Queued, failure = "Waiting for Wi-Fi") }
                return@withContext if (runAttemptCount + 1 < BrinkWatchDownloadPolicy.MAX_ATTEMPTS) Result.retry() else {
                    library.updateDownload(next) { it.copy(state = BrinkWatchDownloadState.Failed, failure = "Connect your watch to Wi-Fi and retry") }
                    Result.success()
                }
            }
            val outcome = try { handle.use { download(next, it.network) } }
                catch (_: IOException) { BrinkWatchTransferOutcome.Failed("Connection lost") }
            when (outcome) {
                is BrinkWatchTransferOutcome.Complete -> {
                    if (publish(next, outcome.bytes)) BrinkWatchSync.schedule(applicationContext)
                }
                BrinkWatchTransferOutcome.Stopped -> {
                    if (library.find(next.id) == null) { library.partFileFor(next).delete(); continue }
                    return@withContext Result.retry()
                }
                else -> {
                    val text = BrinkWatchDownloadPolicy.failureText(outcome).orEmpty()
                    if (BrinkWatchDownloadPolicy.retryable(outcome, runAttemptCount)) {
                        library.updateDownload(next) { it.copy(state = BrinkWatchDownloadState.Queued, failure = text) }
                        return@withContext Result.retry()
                    }
                    library.updateDownload(next) { it.copy(state = BrinkWatchDownloadState.Failed, failure = text) }
                }
            }
        }
        Result.retry()
    }

    private fun publish(episode: BrinkWatchEpisode, bytes: Long): Boolean {
        val saved = library.publishDownloaded(episode, bytes)
        if (!saved) library.updateDownload(episode) { if (it.replica == episode.replica) it.copy(state = BrinkWatchDownloadState.Failed, failure = "Could not save the file") else it }
        return saved
    }

    private fun download(episode: BrinkWatchEpisode, network: Network): BrinkWatchTransferOutcome {
        library.updateDownload(episode) { it.copy(state = BrinkWatchDownloadState.Downloading, failure = "") }
        val directory = library.partFileFor(episode).parentFile
        val transfer = BrinkWatchTransfer(
            stopped = { isStopped || library.find(episode.id)?.replica != episode.replica },
            hasSpace = { incoming -> BrinkWatchStoragePolicy.allows(incoming, library.savedBytes(episode.id), directory?.watchFreeBytes() ?: 0) },
            progress = { done, total -> library.updateDownload(episode) { if (it.replica == episode.replica) it.copy(downloadedBytes = done, totalBytes = total) else it } },
        )
        return transfer.run(library.partFileFor(episode)) { from -> open(network, episode.audioUrl, from) }
    }

    private fun open(network: Network, url: String, fromByte: Long): BrinkWatchResponse {
        var connection = network.openConnection(URL(url)) as HttpURLConnection
        var redirects = 0
        while (true) {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 20_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("User-Agent", "Brink-Wear/0.1")
            if (fromByte > 0) connection.setRequestProperty("Range", "bytes=$fromByte-")
            val code = connection.responseCode
            if (code !in 300..399) break
            // Podcast hosts chain tracking redirects; follow a bounded number, HTTPS only.
            val location = connection.getHeaderField("Location")
            connection.disconnect()
            val target = location?.let { URL(URL(url), it) }
            if (target == null || target.protocol != "https" || ++redirects > 8) throw IOException("Unsafe or endless redirect")
            connection = network.openConnection(target) as HttpURLConnection
        }
        val active = connection
        val body = if (active.responseCode in 200..299) active.inputStream else (active.errorStream ?: java.io.ByteArrayInputStream(ByteArray(0)))
        return BrinkWatchResponse(active.responseCode, active.contentLengthLong,
            BrinkWatchResponse.rangeStart(active.getHeaderField("Content-Range")), body,
            contentType = active.contentType) { active.disconnect() }
    }
}

/** Requests Wi-Fi or cellular for the duration of one transfer and releases it afterwards. */
internal class BrinkWatchNetwork private constructor(
    private val manager: ConnectivityManager,
    private val callback: ConnectivityManager.NetworkCallback,
    val network: Network,
) : AutoCloseable {
    override fun close() { try { manager.unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) {} }

    companion object {
        suspend fun highBandwidth(context: Context, timeoutMs: Int): BrinkWatchNetwork? {
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .build()
            return suspendCancellableCoroutine { continuation ->
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        if (continuation.isActive) continuation.resume(BrinkWatchNetwork(manager, this, network))
                    }
                    override fun onUnavailable() { if (continuation.isActive) continuation.resume(null) }
                }
                try { manager.requestNetwork(request, callback, timeoutMs) }
                catch (_: RuntimeException) { if (continuation.isActive) continuation.resume(null); return@suspendCancellableCoroutine }
                continuation.invokeOnCancellation { try { manager.unregisterNetworkCallback(callback) } catch (_: IllegalArgumentException) {} }
            }
        }
    }
}

// Downloads must fit without evicting any other cached files on the watch.
@android.annotation.SuppressLint("UsableSpace")
internal fun java.io.File.watchFreeBytes(): Long = usableSpace
