package club.cred.brink

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

internal object BrinkDownloadEvents {
    private val updates = MutableStateFlow(0L)
    val revision = updates.asStateFlow()
    fun publish() { updates.update { it + 1 } }
}

internal object BrinkDownloadRedirects {
    const val USER_AGENT = "Brink-Android/1.0"
    private val redirects = setOf(301, 302, 303, 307, 308)
    private val errorPageTypes = setOf("text/html", "text/xml", "application/json",
        "application/problem+json", "application/xhtml+xml", "application/xml")
    internal data class Response(val status: Int, val location: String? = null, val contentType: String? = null)

    fun isErrorPage(contentType: String?): Boolean =
        contentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) in errorPageTypes

    fun secureUri(raw: String): URI? = runCatching { URI(raw) }.getOrNull()
        ?.takeIf { it.scheme.equals("https", true) && !it.host.isNullOrBlank() && it.userInfo == null }

    /** Inspect headers only. Android still owns the audio transfer and its network restrictions. */
    suspend fun resolve(raw: String): URI? = withTimeoutOrNull(25_000) {
        cancellablePublisherRequest { register ->
            follow(raw) { target ->
                val connection = target.toURL().openConnection() as HttpURLConnection
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 5_000
                connection.readTimeout = 5_000
                connection.setRequestProperty("User-Agent", USER_AGENT)
                connection.setRequestProperty("Accept-Encoding", "identity")
                try {
                    register(connection)
                    Response(connection.responseCode, connection.getHeaderField("Location"), connection.contentType)
                } finally { connection.disconnect() }
            }
        }
    }

    /**
     * Bytes the file at the end of [raw]'s redirect chain reports, through the same chain [follow] allows
     * downloads. Tracking prefixes (Podtrac, pscrb.fm, swap.fm…) make 4–7 hops. -1 when the chain is
     * refused, ends on an error page, or the server sends no length.
     */
    fun contentLength(raw: String, head: (URI) -> Pair<Response, Long>): Long {
        var length = -1L
        val destination = follow(raw) { target -> head(target).let { (response, bytes) -> length = bytes; response } }
        return if (destination == null) -1L else length
    }

    fun follow(raw: String, request: (URI) -> Response): URI? {
        val origin = secureUri(raw) ?: return null
        var target = origin
        val visited = HashSet<URI>()
        repeat(13) {
            if (!visited.add(target)) return null
            val response = request(target)
            if (response.status !in redirects) {
                return target.takeIf { response.status in 200..299 && !isErrorPage(response.contentType) }
            }
            val location = response.location?.takeIf { it.isNotBlank() } ?: return null
            val resolved = runCatching { target.resolve(location) }.getOrNull() ?: return null
            target = secureUri(resolved.toASCIIString()) ?: return null
        }
        return null
    }
}

internal data class BrinkDownloadRedirectPlan(
    val downloadId: Long, val episode: Episode, val automatic: Boolean, val unmeteredOnly: Boolean,
    val expectedBytes: Long, val meteredOverride: Boolean, val requiresCharging: Boolean, val allowedOverMetered: Boolean,
)

class BrinkDownloadRedirectWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val app = applicationContext
        val id = inputData.getLong("downloadId", -1L)
        val epoch = BrinkStorage.restoreEpoch()
        val downloads = BrinkDownloads(app)
        // The row shows as downloading while this worker owns it, so every exit must either finish the
        // transfer or mark the failure; returning quietly left it failed, or stuck, with no retry.
        fun giveUp(): Result {
            runCatching { BrinkPersistenceExecutor.mutate(app, epoch) { downloads.abandonRedirect(id) }.get() }
            BrinkDownloadEvents.publish()
            return Result.success()
        }
        try {
            val plan = BrinkPersistenceExecutor.mutate(app, epoch) { downloads.redirectPlan(id) }.get()
                ?: return@withContext giveUp()
            val network = app.getSystemService(android.net.ConnectivityManager::class.java)
            if (!plan.allowedOverMetered && network.isActiveNetworkMetered ||
                BrinkDownloadConstraints.dataSaverBlocks(app) || !BrinkDownloadConstraints.chargingAllowed(app, plan.requiresCharging)) {
                return@withContext if (BrinkDownloadRedirectPolicy.keepWaiting(runAttemptCount)) Result.retry() else giveUp()
            }
            val destination = BrinkDownloadRedirects.resolve(plan.episode.audio)
                ?: return@withContext if (BrinkDownloadRedirectPolicy.retryResolve(runAttemptCount)) Result.retry() else giveUp()
            val finished = BrinkPersistenceExecutor.mutate(app, epoch) { downloads.recoverRedirect(plan, destination) }.get()
            if (finished == true) BrinkDownloadEvents.publish()
            // Both transfer slots were busy: wait for one instead of failing after two quick retries.
            if (finished == false) { if (BrinkDownloadRedirectPolicy.keepWaiting(runAttemptCount)) Result.retry() else giveUp() }
            else Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (BrinkDownloadRedirectPolicy.retryResolve(runAttemptCount)) Result.retry() else giveUp() }
    }

    companion object {
        internal fun schedule(context: Context, plan: BrinkDownloadRedirectPlan) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (plan.allowedOverMetered) NetworkType.CONNECTED else NetworkType.UNMETERED)
                .setRequiresCharging(plan.requiresCharging)
                .build()
            val work = OneTimeWorkRequestBuilder<BrinkDownloadRedirectWorker>()
                .setInputData(workDataOf("downloadId" to plan.downloadId))
                .setBackoffCriteria(BackoffPolicy.LINEAR, BrinkDownloadRedirectPolicy.BACKOFF_SECONDS, TimeUnit.SECONDS)
                .setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniqueWork("brink-download-redirect-${plan.downloadId}", ExistingWorkPolicy.KEEP, work)
        }
    }
}

/**
 * Slot waits back off linearly (30 s, 60 s, 90 s...), so a queue of long-redirect episodes waits about
 * 1.5 hours for busy slots before failing. A chain that cannot be resolved fails after three tries.
 */
internal object BrinkDownloadRedirectPolicy {
    const val BACKOFF_SECONDS = 30L
    private const val SLOT_WAITS = 20
    private const val RESOLVE_TRIES = 3
    fun keepWaiting(runAttemptCount: Int): Boolean = runAttemptCount < SLOT_WAITS
    fun retryResolve(runAttemptCount: Int): Boolean = runAttemptCount < RESOLVE_TRIES - 1
}
