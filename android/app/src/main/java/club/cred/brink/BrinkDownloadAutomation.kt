package club.cred.brink

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.os.StatFs
import android.os.SystemClock
import androidx.work.*
import club.cred.brink.thirdparty.PocketCastsAutoDownloadPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

data class BrinkDownloadAutomationSettings(
    val autoDownloadUpNext: Boolean = false,
    val cleanupPlayed: Boolean = false,
    val wifiOnly: Boolean = true,
    val perShowLimit: Int = 3,
) {
    fun validated(): BrinkDownloadAutomationSettings = apply { require(perShowLimit in setOf(1, 3, 5)) }
}

/** Additional live protection covers the interval before the next durable player checkpoint. */
internal object BrinkDownloadPlaybackProtection {
    @Volatile private var ids: Set<String> = emptySet()
    fun update(value: Set<String>) { ids = value.toSet() }
    fun snapshot(): Set<String> = ids
}

internal object BrinkDownloadCleanupPolicy {
    const val GRACE_MS = 24L * 60 * 60 * 1000
    fun eligible(id: String, automatic: Set<String>, completed: Set<String>, protected: Set<String>,
                 firstCompletedAt: Long?, now: Long): Boolean = id in automatic && id in completed && id !in protected &&
        firstCompletedAt != null && firstCompletedAt > 0 && now >= firstCompletedAt && now - firstCompletedAt >= GRACE_MS
}

/** Opt-in automation is independent of notification permission. All transfers remain OS-owned. */
internal object BrinkDownloadAutomation {
    private const val FAMILY = "brink-download-automation"
    private const val PERIODIC = "brink-offline-maintenance"
    private const val IMMEDIATE = "brink-offline-maintenance-now"
    private val scheduling = AtomicBoolean()
    private var lastImmediateAt = Long.MIN_VALUE
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var restoreListener: (() -> Unit)? = null
    private val running = AtomicBoolean()
    private fun prefs(context: Context) = BrinkStorage.preferences(context, FAMILY)
    fun settings(context: Context): BrinkDownloadAutomationSettings = prefs(context).let {
        BrinkDownloadAutomationSettings(it.getBoolean("queue", false), it.getBoolean("cleanup", false),
            it.getBoolean("wifiOnly", true), it.getInt("perShowLimit", 3)).validated()
    }
    fun saveSettings(context: Context, value: BrinkDownloadAutomationSettings) {
        value.validated()
        check(prefs(context).edit().putBoolean("queue", value.autoDownloadUpNext).putBoolean("cleanup", value.cleanupPlayed)
            .putBoolean("wifiOnly", value.wifiOnly).putInt("perShowLimit", value.perShowLimit).commit())
        requestRun(context)
    }
    fun install(context: Context) {
        val app = context.applicationContext
        if (listener != null) return
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == null || key in setOf("followed", "queue", "cleanup", "wifiOnly", "perShowLimit", "revision") || key.startsWith("show:")) requestRun(app)
            // Show preference keys are show IDs and have no fixed prefix.
        }
        val showPrefs = BrinkShowPreferencesStore(app).preferences
        val sharedListener = listener!!
        prefs(app).registerOnSharedPreferenceChangeListener(sharedListener)
        BrinkStorage.preferences(app, "brink-native").registerOnSharedPreferenceChangeListener(sharedListener)
        BrinkStorage.preferences(app, "brink-progress").registerOnSharedPreferenceChangeListener(sharedListener)
        showListener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> requestRun(app) }
        showPrefs.registerOnSharedPreferenceChangeListener(showListener!!)
        restoreListener = {
            BrinkPersistenceExecutor.submit {
                BrinkDownloads(app).resetAutomaticOwnership()
                val editor = prefs(app).edit()
                prefs(app).all.keys.filter { it.startsWith("baseline:") || it.startsWith("completed:") }.forEach(editor::remove)
                check(editor.commit())
                requestRun(app)
            }
            Unit
        }.also { BrinkShowPreferencesEvents.addRestoreListener(it) }
        reconcile(app, immediate = false)
    }
    private var showListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    fun requestRun(context: Context) {
        if (!scheduling.compareAndSet(false, true)) return
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            try { reconcile(app, immediate = true) } finally { scheduling.set(false) }
        }
    }
    private fun baselineKey(showId: String) = "baseline:" + BrinkFeedParser.stableId(showId)
    private fun completionKey(id: String) = "completed:" + BrinkFeedParser.stableId(id)
    private fun activeShows(context: Context): Map<String, BrinkShowPreferences> {
        val followed = BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty()
        return BrinkShowPreferencesStore(context).snapshot().filter { (id, value) -> id in followed && value.autoDownload }
    }
    private fun reconcile(context: Context, immediate: Boolean) {
        if (BrinkStorage.restoring) return
        val settings = settings(context)
        val shows = activeShows(context)
        // Enabling a show establishes a clock baseline; never fetch its historical catalog here.
        val editor = prefs(context).edit()
        val valid = shows.keys.map(::baselineKey).toSet()
        prefs(context).all.keys.filter { it.startsWith("baseline:") && it !in valid }.forEach(editor::remove)
        shows.keys.forEach { id -> if (!prefs(context).contains(baselineKey(id))) editor.putLong(baselineKey(id), System.currentTimeMillis()) }
        check(editor.commit())
        val enabled = shows.isNotEmpty() || settings.autoDownloadUpNext || settings.cleanupPlayed
        val manager = WorkManager.getInstance(context)
        if (!enabled) { manager.cancelUniqueWork(PERIODIC); manager.cancelUniqueWork(IMMEDIATE); return }
        // Cleanup also runs offline/under storage pressure. Network admission is rechecked below
        // and DownloadManager keeps its own unmetered constraint once a transfer is enqueued.
        val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .setRequiresBatteryNotLow(true).build()
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BrinkDownloadAutomationWorker>(1, TimeUnit.HOURS).setConstraints(constraints).build())
        val now = SystemClock.elapsedRealtime()
        if (immediate) {
            // Coalesce frequent progress/completion events, but retain a delayed wakeup: dropping
            // events inside the throttle window would strand the next queued download for an hour.
            val delayMs = if (lastImmediateAt == Long.MIN_VALUE) 0L else (60_000 - (now - lastImmediateAt)).coerceAtLeast(0)
            if (delayMs == 0L) lastImmediateAt = now
            manager.enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.KEEP,
                OneTimeWorkRequestBuilder<BrinkDownloadAutomationWorker>().setConstraints(constraints)
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS).build())
        }
    }
    private fun protectedIds(context: Context): Set<String> {
        val native = BrinkStorage.preferences(context, "brink-native")
        val playback = BrinkPlaybackStore(context).snapshot()
        val ids = mutableSetOf<String>().apply {
            playback.currentId?.let(::add); addAll(playback.queue); addAll(BrinkDownloadPlaybackProtection.snapshot())
            addAll(native.getStringSet("liked", emptySet()).orEmpty())
        }
        val bookmarks = JSONArray(native.getString("bookmarks", "[]"))
        repeat(bookmarks.length()) { ids.add(bookmarks.getJSONObject(it).getString("episode")) }
        return ids
    }
    private fun completed(context: Context): Set<String> = BrinkStorage.preferences(context, "brink-progress")
        .getStringSet("completed", emptySet()).orEmpty()

    suspend fun run(context: Context): ListenableWorker.Result = withContext(Dispatchers.IO) {
        if (!running.compareAndSet(false, true)) return@withContext ListenableWorker.Result.success()
        try { runOnce(context.applicationContext) } finally { running.set(false) }
    }
    private suspend fun automaticDownloadSize(raw: String): Long = cancellablePublisherRequest { register ->
        var target = java.net.URI(raw)
        repeat(3) {
            require(target.scheme.equals("https", true) && target.host != null && target.userInfo == null)
            val connection = target.toURL().openConnection() as java.net.HttpURLConnection
            connection.requestMethod = "HEAD"
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 4_000; connection.readTimeout = 4_000
            connection.setRequestProperty("User-Agent", "Brink-Android/1.0")
            try {
                register(connection)
                val code = connection.responseCode
                if (code in 300..399) target = target.resolve(connection.getHeaderField("Location") ?: error("Missing redirect"))
                else { require(code in 200..299); return@cancellablePublisherRequest connection.contentLengthLong }
            } finally { connection.disconnect() }
        }
        -1L
    }
    private suspend fun runOnce(context: Context): ListenableWorker.Result {
        val epoch = BrinkStorage.restoreEpoch()
        val downloads = BrinkDownloads(context)
        val config = BrinkPersistenceExecutor.submit { settings(context) }.get()
        BrinkPersistenceExecutor.mutate(context, epoch) {
            if (!settings(context).cleanupPlayed) return@mutate
            val automatic = downloads.automaticIds()
            val completed = completed(context)
            val protected = protectedIds(context)
            val now = System.currentTimeMillis()
            val editor = prefs(context).edit()
            val validCompletionKeys = automatic.map(::completionKey).toSet()
            automatic.take(32).forEach { id ->
                val key = completionKey(id)
                if (id !in completed) editor.remove(key)
                else if (!prefs(context).contains(key)) editor.putLong(key, now)
                if (BrinkDownloadCleanupPolicy.eligible(id, automatic, completed, protected,
                        prefs(context).getLong(key, 0).takeIf { it > 0 }, now)) {
                    downloads.removeAutomatic(id) {
                        BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || !settings(context).cleanupPlayed ||
                            id !in completed(context) || id in protectedIds(context)
                    }
                    editor.remove(key)
                }
            }
            prefs(context).all.keys.filter { it.startsWith("completed:") && it !in validCompletionKeys }.forEach(editor::remove)
            check(editor.commit())
        }.get()
        val networkAllowed = try {
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            val network = manager.activeNetwork
            val capabilities = network?.let(manager::getNetworkCapabilities)
            capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                (!config.wifiOnly || !manager.isActiveNetworkMetered) &&
                !(manager.isActiveNetworkMetered && manager.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
        } catch (_: SecurityException) { false }
        if (!networkAllowed) return ListenableWorker.Result.success()
        val constrained = BrinkDeviceProfile.from(context).constrained
        val maxActive = if (constrained) 1 else 2
        var remaining = BrinkPersistenceExecutor.submit {
            val automatic = downloads.automaticIds()
            maxActive - downloads.snapshot().values.count { it.episodeId in automatic &&
                it.status in setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED) }
        }.get()
        if (remaining <= 0) return ListenableWorker.Result.success()
        var remainingProbes = 10
        suspend fun enqueue(episode: Episode, fromQueue: Boolean): Boolean {
            if (remainingProbes <= 0) return false
            if (!episode.audio.startsWith("https://", ignoreCase = true)) return false
            remainingProbes--
            val size = try { automaticDownloadSize(episode.audio) } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { return false }
            if (size !in 1..150L * 1024 * 1024) return false
            return BrinkPersistenceExecutor.mutate(context, epoch) {
            val currentSettings = settings(context)
            val snapshot = downloads.snapshot()
            val bytes = downloads.automaticReservedBytes(snapshot)
            val budget = if (constrained) 512L * 1024 * 1024 else 2L * 1024 * 1024 * 1024
            val reserve = if (constrained) 128L * 1024 * 1024 else 256L * 1024 * 1024
            val path = context.getExternalFilesDir(android.os.Environment.DIRECTORY_PODCASTS) ?: return@mutate false
            if (!path.exists()) path.mkdirs()
            if (bytes > budget - size || StatFs(path.absolutePath).availableBytes < reserve + size ||
                downloads.isAutoSuppressed(episode.id) || episode.id in snapshot || episode.id in completed(context)) return@mutate false
            if (downloads.automaticCount(episode.showId, snapshot) >= currentSettings.perShowLimit) return@mutate false
            val allowed = if (fromQueue) currentSettings.autoDownloadUpNext && episode.id in BrinkPlaybackStore(context).snapshot().queue
                else activeShows(context).containsKey(episode.showId) &&
                    episode.publishedAt >= prefs(context).getLong(baselineKey(episode.showId), Long.MAX_VALUE)
            if (!allowed) return@mutate false
            downloads.request(episode, automatic = true, unmeteredOnly = currentSettings.wifiOnly, expectedBytes = size)
            true
        }.get() == true
        }
        if (config.autoDownloadUpNext) {
            val candidates = BrinkPersistenceExecutor.submit {
                val playback = BrinkPlaybackStore(context).snapshot()
                PocketCastsAutoDownloadPolicy.candidates(playback.queue.asSequence(), null, completed(context), downloads.snapshot().keys,
                    downloads::isAutoSuppressed, 10).mapNotNull { BrinkCatalogStore.episode(context, it) }
            }.get()
            for (episode in candidates) { kotlin.coroutines.coroutineContext.ensureActive(); if (enqueue(episode, fromQueue = true)) remaining--; if (remaining <= 0) return ListenableWorker.Result.success() }
        }
        if (remainingProbes <= 0) return ListenableWorker.Result.success()
        val selected = BrinkPersistenceExecutor.mutate(context, epoch) {
            val active = activeShows(context).keys.sorted()
            val cursor = prefs(context).getInt("cursor", 0)
            val batch = BrinkShowReleasePolicy.batch(active, cursor)
            check(prefs(context).edit().putInt("cursor", if (active.isEmpty()) 0 else (cursor.mod(active.size) + batch.size) % active.size).commit())
            batch
        }.get().orEmpty()
        val repository = BrinkRepository(context)
        for (showId in selected) {
            kotlin.coroutines.coroutineContext.ensureActive()
            val before = BrinkPersistenceExecutor.submit {
                if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || showId !in activeShows(context)) null
                else BrinkCatalogStore.show(context, showId)
            }.get() ?: continue
            try {
                val fetched = repository.refresh(before)
                val candidates = BrinkPersistenceExecutor.mutate(context, epoch) {
                    if (showId !in activeShows(context)) return@mutate emptyList<Episode>()
                    if (fetched !== before) BrinkCatalogStore.addReleases(context, fetched)
                    val since = prefs(context).getLong(baselineKey(showId), System.currentTimeMillis())
                    val now = System.currentTimeMillis()
                    val newIds = fetched.episodes.asSequence().filter { it.publishedAt in since..now }.map { it.id }.toSet()
                    val sorted = fetched.episodes.sortedByDescending { it.publishedAt }
                    val ids = PocketCastsAutoDownloadPolicy.candidates(sorted.asSequence().map { it.id }, newIds, completed(context),
                        downloads.snapshot().keys, downloads::isAutoSuppressed, remainingProbes)
                    ids.mapNotNull { id -> sorted.firstOrNull { it.id == id } }
                }.get().orEmpty()
                for (episode in candidates) { kotlin.coroutines.coroutineContext.ensureActive(); if (enqueue(episode, fromQueue = false)) remaining--; if (remaining <= 0) break }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* One failed feed does not prevent other opted-in feeds. */ }
            if (remaining <= 0 || remainingProbes <= 0) break
        }
        return ListenableWorker.Result.success()
    }
}

class BrinkDownloadAutomationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try { BrinkDownloadAutomation.run(applicationContext) }
    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { Result.retry() }
}

/** DownloadManager completion wakes a bounded reconciliation; it never decodes state in a receiver. */
class BrinkDownloadCompletionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == DownloadManager.ACTION_DOWNLOAD_COMPLETE) BrinkDownloadAutomation.requestRun(context)
    }
}
