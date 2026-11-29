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
    val enabled: Boolean = true,
    val onlyWhenCharging: Boolean = false,
    val playlistIds: Set<String> = emptySet(),
    val autoDownloadOnFollow: Boolean = false,
    /** Pocket Casts filter download limit: only the first N episodes of a playlist download; absent means all matching. */
    val playlistLimits: Map<String, Int> = emptyMap(),
) {
    fun validated(): BrinkDownloadAutomationSettings = apply { require(perShowLimit in club.cred.brink.thirdparty.PocketCastsDownloadAdmission.limits); require(playlistIds.size <= 500 && playlistIds.all { it.isNotBlank() && it.length <= 4096 })
        require(playlistLimits.size <= 500 && playlistLimits.all { (id, limit) -> id.isNotBlank() && id.length <= 4096 && limit in PLAYLIST_LIMITS }) { "Invalid playlist download limit" } }
    companion object { val PLAYLIST_LIMITS = listOf(5, 10, 20, 40, 100) }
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
    internal const val IMMEDIATE = "brink-offline-maintenance-now"
    /** Follow-up for a run that had no usable network; see [scheduleNetworkedRun]. */
    internal const val NETWORKED = "brink-offline-maintenance-network"
    internal const val NETWORKED_KEY = "networked"
    internal const val IMMEDIATE_KEY = "immediate"
    /** Event-triggered runs fetch release feeds at most this often; the hourly job covers the rest. */
    private const val FEED_ROUND_INTERVAL_MS = 30 * 60_000L
    private val scheduling = AtomicBoolean()
    private var lastImmediateAt = Long.MIN_VALUE
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var restoreListener: (() -> Unit)? = null
    private val running = AtomicBoolean()
    private fun prefs(context: Context) = BrinkStorage.preferences(context, FAMILY)
    fun settings(context: Context): BrinkDownloadAutomationSettings = prefs(context).let {
        BrinkDownloadAutomationSettings(it.getBoolean("queue", false), it.getBoolean("cleanup", false),
            it.getBoolean("wifiOnly", true), it.getInt("perShowLimit", 3), it.getBoolean("enabled", true),
            it.getBoolean("onlyWhenCharging", false), it.getStringSet("playlistIds", emptySet()).orEmpty(), it.getBoolean("autoDownloadOnFollow", false),
            runCatching { org.json.JSONObject(it.getString("playlistLimits", "{}")!!).let { rows -> rows.keys().asSequence().associateWith(rows::getInt) } }
                .getOrDefault(emptyMap()).filterValues { limit -> limit in BrinkDownloadAutomationSettings.PLAYLIST_LIMITS }).validated()
    }
    fun saveSettings(context: Context, value: BrinkDownloadAutomationSettings) {
        value.validated()
        check(prefs(context).edit().putBoolean("queue", value.autoDownloadUpNext).putBoolean("cleanup", value.cleanupPlayed)
            .putBoolean("wifiOnly", value.wifiOnly).putInt("perShowLimit", value.perShowLimit).putBoolean("enabled", value.enabled)
            .putBoolean("onlyWhenCharging", value.onlyWhenCharging).putStringSet("playlistIds", value.playlistIds).putBoolean("autoDownloadOnFollow", value.autoDownloadOnFollow)
            .putString("playlistLimits", org.json.JSONObject(value.playlistLimits.toSortedMap() as Map<*, *>).toString()).commit())
        requestRun(context)
    }
    fun queueOnFollow(context: Context, showId: String) {
        require(showId.isNotBlank() && showId.length <= 4096)
        if (!settings(context).autoDownloadOnFollow) return
        val events = prefs(context).getStringSet("followEvents", emptySet()).orEmpty()
        check(prefs(context).edit().putStringSet("followEvents", (events + showId).take(500).toSet()).commit())
        requestRun(context)
    }
    fun install(context: Context) {
        val app = context.applicationContext
        if (listener != null) return
        listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            // Progress: react to the completed set only. "revision" also bumps on every playback
            // position checkpoint, which would reconcile WorkManager and wake feed work every 2s.
            if (key == null || key in RUN_KEYS || key.startsWith("show:")) requestRun(app)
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
                prefs(app).all.keys.filter { it.startsWith("baseline:") || it.startsWith("completed:") || it == "followEvents" }.forEach(editor::remove)
                check(editor.commit())
                scheduleQueueDrain(app, successor = true)
                requestRun(app)
            }
            Unit
        }.also { BrinkShowPreferencesEvents.addRestoreListener(it) }
        reconcile(app, immediate = false)
        val downloads = BrinkDownloads(app)
        if (!downloads.recoverInterruptedTransfers() || downloads.hasPending() || downloads.hasUnscannedLegacyTransfers()) scheduleQueueDrain(app)
    }
    private var showListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private val RUN_KEYS = setOf("followed", "queue", "cleanup", "wifiOnly", "perShowLimit", "enabled", "onlyWhenCharging",
        "playlistIds", "autoDownloadOnFollow", "playlistLimits", "playlists", "completed")
    fun requestRun(context: Context) {
        if (!scheduling.compareAndSet(false, true)) return
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            try { reconcile(app, immediate = true) } finally { scheduling.set(false) }
        }
    }
    /** A tiny queue-only successor closes completion/KEEP races without rerunning feed maintenance. */
    internal fun scheduleQueueDrain(context: Context, successor: Boolean = false, delaySeconds: Long = QUEUE_DRAIN_DELAY_SECONDS) {
        WorkManager.getInstance(context).enqueueUniqueWork("brink-download-slot-drain",
            if (successor) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<BrinkDownloadQueueWorker>().setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .setInputData(workDataOf(QUEUE_DRAIN_DELAY_KEY to delaySeconds)).build())
    }
    internal const val QUEUE_DRAIN_DELAY_KEY = "delaySeconds"
    internal const val QUEUE_DRAIN_DELAY_SECONDS = 30L
    private const val QUEUE_DRAIN_MAX_DELAY_SECONDS = 15L * 60

    /**
     * Recovery work keeps the short successor. A download that is only waiting for a slot (for example
     * behind a transfer paused off Wi-Fi) backs off: the completion broadcast admits it as soon as a
     * slot frees, so this is only a safety net and need not wake the phone every 30 seconds for hours.
     */
    internal fun nextQueueDrainDelay(previousSeconds: Long, admitted: Int, recovering: Boolean): Long =
        if (recovering || admitted > 0) QUEUE_DRAIN_DELAY_SECONDS
        else (previousSeconds.coerceAtLeast(QUEUE_DRAIN_DELAY_SECONDS) * 2).coerceAtMost(QUEUE_DRAIN_MAX_DELAY_SECONDS)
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
        val enabled = (settings.enabled && (shows.isNotEmpty() || settings.autoDownloadUpNext || settings.playlistIds.isNotEmpty() || settings.autoDownloadOnFollow)) || settings.cleanupPlayed || BrinkDownloads(context).hasPending()
        val manager = WorkManager.getInstance(context)
        if (!enabled) { manager.cancelUniqueWork(PERIODIC); manager.cancelUniqueWork(IMMEDIATE); manager.cancelUniqueWork(NETWORKED); return }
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
                OneTimeWorkRequestBuilder<BrinkDownloadAutomationWorker>().setConstraints(constraints).addTag(IMMEDIATE)
                    .setInitialDelay(delayMs, TimeUnit.MILLISECONDS).build())
        }
    }
    /**
     * Maintenance runs without a network constraint so cleanup works offline. On Android 15+ that also
     * means no network while the app is in the background: the Pixel 7 still reported a validated
     * network, yet DNS and connects failed (`blocked=APP_BACKGROUND`), so hourly and completion-triggered
     * runs never probed or downloaded. Such a run, or one without a usable network, hands the network
     * part to one follow-up that waits for a network the OS grants to its job: unmetered for Wi-Fi-only
     * downloads, so mobile data never wakes it.
     */
    private fun scheduleNetworkedRun(context: Context, immediate: Boolean, wifiOnly: Boolean, onlyWhenCharging: Boolean) {
        val constraints = Constraints.Builder().setRequiredNetworkType(networkedRunType(wifiOnly))
            .setRequiresBatteryNotLow(true).setRequiresCharging(onlyWhenCharging).build()
        WorkManager.getInstance(context).enqueueUniqueWork(NETWORKED, ExistingWorkPolicy.KEEP,
            OneTimeWorkRequestBuilder<BrinkDownloadAutomationWorker>().setConstraints(constraints)
                .setInputData(workDataOf(NETWORKED_KEY to true, IMMEDIATE_KEY to immediate)).build())
    }
    internal fun networkedRunType(wifiOnly: Boolean): NetworkType = if (wifiOnly) NetworkType.UNMETERED else NetworkType.CONNECTED
    /**
     * Below foreground-service importance a job without a network constraint may be firewalled while
     * connectivity still looks validated. A networked run never hands off again, so Data Saver or a
     * captive Wi-Fi cannot loop it.
     */
    internal fun needsNetworkedRun(networkAllowed: Boolean, networked: Boolean, importance: Int): Boolean =
        !networked && (!networkAllowed ||
            importance > android.app.ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND_SERVICE)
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

    /** A show can contain a long or unsorted archive. Keep only the newest eligible IDs for this run. */
    internal fun releaseCandidates(context: Context, showId: String, dates: LongRange, limit: Int,
        completed: Set<String>, downloaded: Set<String>, disabled: (String) -> Boolean, checkCurrent: () -> Unit): List<Episode> {
        val count = limit.coerceIn(0, 10)
        if (count == 0 || dates.isEmpty()) return emptyList()
        val newest = ArrayList<BrinkEpisodeBrowseKey>(count)
        for (row in BrinkCatalogStore.browseKeys(context, showId, checkCurrent)) {
            if (row.publishedAt !in dates || row.id in completed || row.id in downloaded) continue
            if (newest.size == count && row.publishedAt <= newest.last().publishedAt) continue
            if (disabled(row.id)) continue
            val later = newest.indexOfFirst { it.publishedAt < row.publishedAt }
            if (newest.size == count) newest.removeAt(count - 1)
            newest.add(if (later < 0) newest.size else later, row)
        }
        checkCurrent()
        return BrinkCatalogStore.previews(context, showId, newest.map(BrinkEpisodeBrowseKey::id)).also { checkCurrent() }
    }

    /** [immediate] runs follow events (completion, queue edits, every episode change, finished downloads). */
    suspend fun run(context: Context, immediate: Boolean = false, networked: Boolean = false): ListenableWorker.Result = withContext(Dispatchers.IO) {
        if (!running.compareAndSet(false, true)) return@withContext ListenableWorker.Result.success()
        try { runOnce(context.applicationContext, immediate, networked) } finally {
            running.set(false)
            if (!BrinkStorage.restoring && BrinkDownloads(context).hasPending()) scheduleQueueDrain(context)
        }
    }
    /**
     * HEAD through the whole publisher redirect chain, as manual downloads resolve it. A 3-hop limit
     * rejected most tracked feeds (The Daily is 7 hops, iHeart 4), so automatic downloads never started.
     */
    private suspend fun automaticDownloadSize(raw: String): Long = kotlinx.coroutines.withTimeoutOrNull(20_000) {
        cancellablePublisherRequest { register ->
            BrinkDownloadRedirects.contentLength(raw) { target ->
                val connection = target.toURL().openConnection() as java.net.HttpURLConnection
                connection.requestMethod = "HEAD"
                connection.instanceFollowRedirects = false
                connection.connectTimeout = 4_000; connection.readTimeout = 4_000
                connection.setRequestProperty("User-Agent", BrinkDownloadRedirects.USER_AGENT)
                connection.setRequestProperty("Accept-Encoding", "identity")
                try {
                    register(connection)
                    val status = connection.responseCode
                    BrinkDownloadRedirects.Response(status, connection.getHeaderField("Location"), connection.contentType) to
                        connection.contentLengthLong
                } finally { connection.disconnect() }
            }
        }
    } ?: -1L
    private suspend fun runOnce(context: Context, immediate: Boolean, networked: Boolean): ListenableWorker.Result {
        val epoch = BrinkStorage.restoreEpoch()
        val downloads = BrinkDownloads(context)
        if (!BrinkPersistenceExecutor.submit { downloads.recoverInterruptedTransfers() }.get()) return ListenableWorker.Result.retry()
        val config = BrinkPersistenceExecutor.submit { settings(context) }.get()
        BrinkPersistenceExecutor.mutate(context, epoch) {
            if (!settings(context).cleanupPlayed) return@mutate
            val automatic = downloads.automaticIds()
            val completed = completed(context)
            val protected = protectedIds(context)
            val now = System.currentTimeMillis()
            val editor = prefs(context).edit()
            val validCompletionKeys = automatic.map(::completionKey).toSet()
            val cursor = prefs(context).getInt("cleanupCursor", 0)
            val page = BrinkDownloadManagementPolicy.rotating(automatic, cursor, 32)
            editor.putInt("cleanupCursor", if (automatic.isEmpty()) 0 else (cursor.mod(automatic.size) + page.size) % automatic.size)
            page.forEach { id ->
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
        BrinkPersistenceExecutor.submit { downloads.drainPending(epoch) }.get()
        if (!config.enabled || !BrinkDownloadConstraints.chargingAllowed(context, config.onlyWhenCharging)) return ListenableWorker.Result.success()
        val networkAllowed = try {
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            val network = manager.activeNetwork
            val capabilities = network?.let(manager::getNetworkCapabilities)
            capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true &&
                (!config.wifiOnly || !manager.isActiveNetworkMetered) &&
                !(manager.isActiveNetworkMetered && manager.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED)
        } catch (_: SecurityException) { false }
        val importance = android.app.ActivityManager.RunningAppProcessInfo()
            .also(android.app.ActivityManager::getMyMemoryState).importance
        if (needsNetworkedRun(networkAllowed, networked, importance)) {
            scheduleNetworkedRun(context, immediate, config.wifiOnly, config.onlyWhenCharging)
            return ListenableWorker.Result.success()
        }
        if (!networkAllowed) return ListenableWorker.Result.success()
        val constrained = BrinkDeviceProfile.from(context).constrained
        val maxActive = club.cred.brink.thirdparty.PocketCastsDownloadAdmission.concurrentTransfers(constrained)
        var remaining = BrinkPersistenceExecutor.submit {
            maxActive - downloads.activeCount()
        }.get()
        if (remaining <= 0) return ListenableWorker.Result.success()
        var remainingProbes = 10
        suspend fun enqueue(episode: Episode, fromQueue: Boolean, fromPlaylist: String? = null, fromFollow: Boolean = false): Boolean {
            if (remainingProbes <= 0) return false
            if (!episode.audio.startsWith("https://", ignoreCase = true) || !BrinkPublisherVideo.canDownload(episode)) return false
            val excluded = BrinkPersistenceExecutor.submit { episode.id in downloads.snapshot() || episode.id in completed(context) ||
                downloads.isAutoSuppressed(episode.id) || BrinkArchiveStore(context).isArchived(episode.id) }.get()
            if (excluded) return false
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
            if (!currentSettings.enabled || !BrinkDownloadConstraints.chargingAllowed(context, currentSettings.onlyWhenCharging) ||
                downloads.activeCount() >= maxActive || BrinkArchiveStore(context).isArchived(episode.id) || bytes > budget - size || StatFs(path.absolutePath).availableBytes < reserve + size ||
                downloads.isAutoSuppressed(episode.id) || episode.id in snapshot || episode.id in completed(context)) return@mutate false
            // The per-show limit caps episodes still waiting to be heard. Counting played or archived copies kept
            // (cleanup of played downloads is off by default) stopped a show's new episodes after its first three.
            val played = completed(context)
            val archives = BrinkArchiveStore(context)
            if (downloads.automaticCount(episode.showId, snapshot) { it !in played && !archives.isArchived(it) } >=
                (BrinkShowPreferencesStore(context).get(episode.showId).autoDownloadLimit ?: currentSettings.perShowLimit)) return@mutate false
            val allowed = if (fromQueue) currentSettings.autoDownloadUpNext && episode.id in BrinkPlaybackStore(context).snapshot().queue
                else if (fromPlaylist != null) fromPlaylist in currentSettings.playlistIds && BrinkDownloadPlaylistCandidates.contains(context, fromPlaylist, episode.id)
                else if (fromFollow) currentSettings.autoDownloadOnFollow && episode.showId in BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty()
                else BrinkShowPreferencesStore(context).get(episode.showId).autoDownload &&
                    episode.showId in BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty() &&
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
                    { downloads.isAutoSuppressed(it) || BrinkArchiveStore(context).isArchived(it) }, 10).mapNotNull { BrinkCatalogStore.preview(context, it) }
            }.get()
            for (episode in candidates) { kotlin.coroutines.coroutineContext.ensureActive(); if (enqueue(episode, fromQueue = true)) remaining--; if (remaining <= 0) return ListenableWorker.Result.success() }
        }
        if (remainingProbes <= 0) return ListenableWorker.Result.success()
        val follow = BrinkPersistenceExecutor.submit {
            if (!config.autoDownloadOnFollow) null else {
                // A show unfollowed before its first download kept its event: every run probed its feed, forever.
                val followed = BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty()
                val saved = prefs(context).getStringSet("followEvents", emptySet()).orEmpty()
                val events = saved.filter { it in followed }.sorted()
                if (events.size != saved.size) check(prefs(context).edit().putStringSet("followEvents", events.toSet()).commit())
                val cursor = prefs(context).getInt("followCursor", 0)
                if (events.isEmpty()) null else events[cursor.mod(events.size)].also {
                    check(prefs(context).edit().putInt("followCursor", (cursor.mod(events.size) + 1) % events.size).commit())
                }
            }
        }.get()
        if (follow != null) {
            val candidate = BrinkPersistenceExecutor.submit { BrinkCatalogStore.showPreviewPage(context, follow, 0, 128).episodes.maxByOrNull { it.publishedAt } }.get()
            if (candidate != null) {
                val admitted = enqueue(candidate, false, fromFollow = true)
                if (admitted) remaining--
                BrinkPersistenceExecutor.mutate(context, epoch) {
                    // Keep transient failures for the next fair round; never turn following into backfill.
                    if (admitted || candidate.id in downloads.snapshot() || candidate.id in completed(context) ||
                        downloads.isAutoSuppressed(candidate.id) || BrinkArchiveStore(context).isArchived(candidate.id)) {
                        check(prefs(context).edit().putStringSet("followEvents", prefs(context).getStringSet("followEvents", emptySet()).orEmpty() - follow).commit())
                    }
                }.get()
            }
        }
        if (remaining <= 0 || remainingProbes <= 0) return ListenableWorker.Result.success()
        // One selected playlist page per run, round-robin across sources and stable offsets.
        val playlist = BrinkPersistenceExecutor.mutate(context, epoch) {
            val keys = settings(context).playlistIds.sorted()
            val cursor = prefs(context).getInt("playlistCursor", 0)
            if (keys.isEmpty()) null else keys[cursor.mod(keys.size)].also {
                check(prefs(context).edit().putInt("playlistCursor", (cursor.mod(keys.size) + 1) % keys.size).commit())
            }
        }.get()
        if (playlist != null) {
            val candidates = BrinkPersistenceExecutor.mutate(context, epoch) {
                val key = "playlistOffset:" + BrinkFeedParser.stableId(playlist)
                val limit = settings(context).playlistLimits[playlist]
                if (limit != null) BrinkDownloadPlaylistCandidates.firstEpisodes(context, playlist, limit, downloads.snapshot()).take(10)
                else {
                    val page = BrinkDownloadPlaylistCandidates.page(context, playlist, prefs(context).getInt(key, 0), downloads.snapshot())
                    check(prefs(context).edit().putInt(key, page.next).commit())
                    page.episodes.take(10)
                }
            }.get().orEmpty()
            for (episode in candidates) {
                kotlin.coroutines.coroutineContext.ensureActive()
                if (enqueue(episode, false, fromPlaylist = playlist)) remaining--
                if (remaining <= 0 || remainingProbes <= 0) break
            }
        }
        if (remaining <= 0 || remainingProbes <= 0) return ListenableWorker.Result.success()
        // Feed refresh for new releases is background work the listener can turn off; queue/playlist downloads above still run.
        if (!BrinkRefreshPolicy.backgroundAllowed(context)) return ListenableWorker.Result.success()
        // Each feed is a network fetch plus a catalogue commit. Runs triggered by playback events
        // (each episode change, completion or queue edit) only admit queue and playlist downloads
        // above unless the last feed round is half an hour old; new releases don't need a fetch per episode.
        val now = System.currentTimeMillis()
        if (immediate && now - prefs(context).getLong("lastFeedRoundAt", 0) in 0 until FEED_ROUND_INTERVAL_MS) return ListenableWorker.Result.success()
        val selected = BrinkPersistenceExecutor.mutate(context, epoch) {
            check(prefs(context).edit().putLong("lastFeedRoundAt", now).commit())
            val active = activeShows(context).keys.sorted()
            val cursor = prefs(context).getInt("cursor", 0)
            val batch = BrinkShowReleasePolicy.batch(active, cursor)
            check(prefs(context).edit().putInt("cursor", if (active.isEmpty()) 0 else (cursor.mod(active.size) + batch.size) % active.size).commit())
            batch
        }.get().orEmpty()
        val repository = BrinkRepository(context)
        for (showId in selected) {
            val task = kotlin.coroutines.coroutineContext
            task.ensureActive()
            fun canRefresh(): Boolean = !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                prefs(context).getBoolean("enabled", true) &&
                showId in BrinkStorage.stringSet(context, "brink-native", "followed") &&
                BrinkShowPreferencesStore(context).get(showId).autoDownload
            if (!canRefresh()) continue
            try {
                repository.refreshDownloadFeed(showId, ::canRefresh)
                if (!canRefresh()) continue
                val revision = BrinkStorage.playbackRevision().library
                val now = System.currentTimeMillis()
                val since = prefs(context).getLong(baselineKey(showId), now)
                val archive = BrinkArchiveStore(context)
                val candidates = releaseCandidates(context, showId, since..now, remainingProbes,
                    BrinkStorage.stringSet(context, "brink-progress", "completed"), downloads.snapshot().keys,
                    { downloads.isAutoSuppressed(it) || archive.isArchived(it) }) {
                    task.ensureActive()
                    check(epoch == BrinkStorage.restoreEpoch() && revision == BrinkStorage.playbackRevision().library)
                }
                for (episode in candidates) { kotlin.coroutines.coroutineContext.ensureActive(); if (enqueue(episode, fromQueue = false)) remaining--; if (remaining <= 0) break }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* One failed feed does not prevent other opted-in feeds. */ }
            if (remaining <= 0 || remainingProbes <= 0) break
        }
        return ListenableWorker.Result.success()
    }
}

class BrinkDownloadAutomationWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = try { BrinkDownloadAutomation.run(applicationContext,
        immediate = BrinkDownloadAutomation.IMMEDIATE in tags || inputData.getBoolean(BrinkDownloadAutomation.IMMEDIATE_KEY, false),
        networked = inputData.getBoolean(BrinkDownloadAutomation.NETWORKED_KEY, false)) }
    catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
    catch (_: Exception) { Result.retry() }
}

/** No feed/catalog polling: only the bounded lightweight waiting queue and active OS rows. */
class BrinkDownloadQueueWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val epoch = BrinkStorage.restoreEpoch()
        try {
            val downloads = BrinkDownloads(applicationContext)
            downloads.recoverLegacyBatch(epoch)
            val (pending, delay) = BrinkPersistenceExecutor.submit {
                val admitted = downloads.drainPending(epoch)
                val recovering = downloads.hasInterruptedTransfer() || downloads.hasUnscannedLegacyTransfers()
                (recovering || downloads.hasPending()) to BrinkDownloadAutomation.nextQueueDrainDelay(
                    inputData.getLong(BrinkDownloadAutomation.QUEUE_DRAIN_DELAY_KEY, BrinkDownloadAutomation.QUEUE_DRAIN_DELAY_SECONDS),
                    admitted, recovering)
            }.get()
            if (pending && !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                BrinkDownloadAutomation.scheduleQueueDrain(applicationContext, successor = true, delaySeconds = delay)
            Result.success()
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { Result.retry() }
    }
}

/** DownloadManager completion wakes a bounded reconciliation; it never decodes state in a receiver. */
class BrinkDownloadCompletionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
        val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1)
        val result = goAsync()
        BrinkPersistenceExecutor.submit {
            try {
                if (id > 0) {
                    val downloads = BrinkDownloads(context.applicationContext)
                    if (downloads.recoverInterruptedTransfers()) {
                        downloads.recoverLegacyCompletion(id)
                        val redirect = downloads.redirectPlan(id)
                        if (redirect != null) BrinkDownloadRedirectWorker.schedule(context.applicationContext, redirect)
                        else downloads.captureCompleted(id)
                    } else BrinkDownloadAutomation.scheduleQueueDrain(context.applicationContext)
                }
            } finally {
                BrinkDownloadEvents.publish()
                BrinkDownloadAutomation.requestRun(context.applicationContext)
            }
        }.whenComplete { _, _ -> result.finish() }
    }
}
