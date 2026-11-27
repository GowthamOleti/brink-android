package club.cred.brink

import android.content.Context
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
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.net.HttpURLConnection
import java.net.URI
import java.util.Locale

internal object BrinkDownloadEvents {
    private val updates = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val changed = updates.asSharedFlow()
    fun publish() { updates.tryEmit(Unit) }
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
        try {
            val downloads = BrinkDownloads(app)
            val plan = BrinkPersistenceExecutor.mutate(app, epoch) { downloads.redirectPlan(id) }.get()
                ?: return@withContext Result.success()
            val network = app.getSystemService(android.net.ConnectivityManager::class.java)
            if (!plan.allowedOverMetered && network.isActiveNetworkMetered ||
                BrinkDownloadConstraints.dataSaverBlocks(app) || !BrinkDownloadConstraints.chargingAllowed(app, plan.requiresCharging)) {
                return@withContext if (runAttemptCount < 2) Result.retry() else Result.success()
            }
            val destination = BrinkDownloadRedirects.resolve(plan.episode.audio) ?: return@withContext Result.success()
            val finished = BrinkPersistenceExecutor.mutate(app, epoch) { downloads.recoverRedirect(plan, destination) }.get()
            if (finished == true) BrinkDownloadEvents.publish()
            if (finished == false && runAttemptCount < 2) Result.retry() else Result.success()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (runAttemptCount < 2) Result.retry() else Result.success() }
    }

    companion object {
        internal fun schedule(context: Context, plan: BrinkDownloadRedirectPlan) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(if (plan.allowedOverMetered) NetworkType.CONNECTED else NetworkType.UNMETERED)
                .setRequiresCharging(plan.requiresCharging)
                .build()
            val work = OneTimeWorkRequestBuilder<BrinkDownloadRedirectWorker>()
                .setInputData(workDataOf("downloadId" to plan.downloadId))
                .setConstraints(constraints).build()
            WorkManager.getInstance(context).enqueueUniqueWork("brink-download-redirect-${plan.downloadId}", ExistingWorkPolicy.KEEP, work)
        }
    }
}
