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
    /** iPhone "All followed shows" (Brink+): every followed show, including later follows, except [allFollowedOptOuts]. */
    val allFollowedShows: Boolean = false,
    /** Shows turned off while [allFollowedShows] is on. Device-only, like the iPhone setting. */
    val allFollowedOptOuts: Set<String> = emptySet(),
    /** iPhone "Download on follow": the latest N episodes of a newly followed show. */
    val followDownloadCount: Int = 1,
    /** Automatic cleanup: delete automatic downloads this many days after they were saved; 0 is never. */
    val cleanupAfterDays: Int = 0,
    /** Automatic cleanup: keep at most this many automatic downloads, oldest removed first; 0 is no limit. */
    val keepAtMost: Int = 0,
    /** Automatic download storage in MB; 0 is no limit and null is this device's default (see [defaultStorageMb]). */
    val storageLimitMb: Int? = null,
    /** iPhone "Add downloads to Up Next": finished automatic downloads of recent unplayed episodes join the end. */
    val addDownloadsToUpNext: Boolean = false,
) {
    fun validated(): BrinkDownloadAutomationSettings = apply { require(perShowLimit in club.cred.brink.thirdparty.PocketCastsDownloadAdmission.limits); require(playlistIds.size <= 500 && playlistIds.all { it.isNotBlank() && it.length <= 4096 })
        require(playlistLimits.size <= 500 && playlistLimits.all { (id, limit) -> id.isNotBlank() && id.length <= 4096 && limit in PLAYLIST_LIMITS }) { "Invalid playlist download limit" }
        require(allFollowedOptOuts.size <= 5000 && allFollowedOptOuts.all { it.isNotBlank() && it.length <= 4096 }) { "Invalid automatic download show" }
        require(followDownloadCount in FOLLOW_COUNTS) { "Invalid download on follow count" }
        require(cleanupAfterDays in CLEANUP_DAYS && keepAtMost in KEEP_LIMITS) { "Invalid automatic cleanup limit" }
        require(storageLimitMb == null || storageLimitMb in STORAGE_LIMITS_MB) { "Invalid automatic download storage" } }
    /** The automatic download budget in bytes, or null for no limit. */
    fun storageBudgetBytes(constrained: Boolean): Long? = (storageLimitMb ?: defaultStorageMb(constrained)).takeIf { it > 0 }?.let { it * 1024L * 1024L }
    companion object {
        val PLAYLIST_LIMITS = listOf(5, 10, 20, 40, 100)
        val FOLLOW_COUNTS = listOf(1, 3, 5, 10)
        val CLEANUP_DAYS = listOf(0, 7, 14, 30, 60, 90)
        val KEEP_LIMITS = listOf(0, 5, 10, 25, 50, 100)
        val STORAGE_LIMITS_MB = listOf(0, 512, 1024, 2048, 5120, 10240)
        /** The earlier fixed budgets: 512 MB on constrained phones, 2 GB elsewhere. */
        fun defaultStorageMb(constrained: Boolean): Int = if (constrained) 512 else 2048
    }
}

/** Which shows download new episodes automatically, with Brink+ applied at the moment of the check. */
internal object BrinkAutoDownloadShows {
    fun active(followed: Set<String>, preferences: Map<String, BrinkShowPreferences>, settings: BrinkDownloadAutomationSettings,
        plus: Boolean): Set<String> = followed.filterTo(HashSet()) { id -> isActive(id, followed, preferences[id], settings, plus) }
    fun isActive(id: String, followed: Set<String>, preference: BrinkShowPreferences?, settings: BrinkDownloadAutomationSettings,
        plus: Boolean): Boolean = id in followed &&
        (preference?.autoDownload == true || (plus && settings.allFollowedShows && id !in settings.allFollowedOptOuts))
}

/** Brink+ gates only All followed shows, Download on follow and playlist downloads, as on iPhone. */
internal object BrinkAutoDownloadPlus {
    fun allowed(): Boolean = !BrinkPlusAccess.locksFeatures || BrinkPlusAccess.unlocked.value
}

/** Additional live protection covers the interval before the next durable player checkpoint. */
internal object BrinkDownloadPlaybackProtection {
    @Volatile private var ids: Set<String> = emptySet()
    fun update(value: Set<String>) { ids = value.toSet() }
    fun snapshot(): Set<String> = ids
}

internal object BrinkDownloadCleanupPolicy {
    const val GRACE_MS = 24L * 60 * 60 * 1000
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /**
     * Automatic downloads that the age and count limits remove, oldest first, at most [max] per run. [records]
     * pairs each automatic download with when it was requested (0 when unknown). Protected episodes (playing,
     * Up Next, liked, bookmarked) are never removed, but they still count toward [keepAtMost].
     */
    fun limitRemovals(records: List<Pair<String, Long>>, protected: Set<String>, now: Long, afterDays: Int, keepAtMost: Int,
        max: Int = 32): List<String> {
        if (afterDays <= 0 && keepAtMost <= 0) return emptyList()
        val oldestFirst = records.filter { it.first !in protected }.sortedWith(compareBy<Pair<String, Long>> { it.second }.thenBy { it.first })
        val removed = LinkedHashSet<String>()
        if (afterDays > 0) {
            val cutoff = now - afterDays * DAY_MS
            oldestFirst.forEach { (id, at) -> if (at in 1..cutoff) removed += id }
        }
        if (keepAtMost > 0) {
            var excess = records.count { it.first !in removed } - keepAtMost
            for ((id, _) in oldestFirst) {
                if (excess <= 0) break
                if (removed.add(id)) excess--
            }
        }
        return removed.take(max)
    }
    fun eligible(id: String, automatic: Set<String>, completed: Set<String>, protected: Set<String>,
                 firstCompletedAt: Long?, now: Long): Boolean = id in automatic && id in completed && id !in protected &&
        firstCompletedAt != null && firstCompletedAt > 0 && now >= firstCompletedAt && now - firstCompletedAt >= GRACE_MS
}

/** Why automatic downloads were last held back (iPhone AutoDownloadStatusStore reasons, Android equivalents). */
internal enum class BrinkAutoDownloadWait { WaitingForWifi, WaitingToCharge, DataSaver, StorageLow, StorageLimitFull }
internal data class BrinkAutoDownloadWaitStatus(val reason: BrinkAutoDownloadWait, val count: Int = 0)
internal class BrinkAutoDownloadWaitRecorder {
    @Volatile var reason: BrinkAutoDownloadWait? = null
    @Volatile var admitted: Boolean = false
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
                .getOrDefault(emptyMap()).filterValues { limit -> limit in BrinkDownloadAutomationSettings.PLAYLIST_LIMITS },
            it.getBoolean("allFollowed", false), it.getStringSet("allFollowedOptOuts", emptySet()).orEmpty().take(5000).toSet(),
            it.getInt("followCount", 1).takeIf { n -> n in BrinkDownloadAutomationSettings.FOLLOW_COUNTS } ?: 1,
            it.getInt("cleanupAfterDays", 0).takeIf { n -> n in BrinkDownloadAutomationSettings.CLEANUP_DAYS } ?: 0,
            it.getInt("keepAtMost", 0).takeIf { n -> n in BrinkDownloadAutomationSettings.KEEP_LIMITS } ?: 0,
            if (it.contains("storageLimitMb")) it.getInt("storageLimitMb", 0).takeIf { n -> n in BrinkDownloadAutomationSettings.STORAGE_LIMITS_MB } else null,
            it.getBoolean("addToUpNext", false)).validated()
    }
    fun saveSettings(context: Context, value: BrinkDownloadAutomationSettings) {
        value.validated()
        check(prefs(context).commitChanges {
            putBoolean("queue", value.autoDownloadUpNext).putBoolean("cleanup", value.cleanupPlayed)
            .putBoolean("wifiOnly", value.wifiOnly).putInt("perShowLimit", value.perShowLimit).putBoolean("enabled", value.enabled)
            .putBoolean("onlyWhenCharging", value.onlyWhenCharging).putStringSet("playlistIds", value.playlistIds).putBoolean("autoDownloadOnFollow", value.autoDownloadOnFollow)
            .putString("playlistLimits", org.json.JSONObject(value.playlistLimits.toSortedMap() as Map<*, *>).toString())
            .putBoolean("allFollowed", value.allFollowedShows).putStringSet("allFollowedOptOuts", value.allFollowedOptOuts)
            .putInt("followCount", value.followDownloadCount).putInt("cleanupAfterDays", value.cleanupAfterDays)
            .putInt("keepAtMost", value.keepAtMost).putBoolean("addToUpNext", value.addDownloadsToUpNext)
            if (value.storageLimitMb == null) remove("storageLimitMb") else putInt("storageLimitMb", value.storageLimitMb)
        })
        requestRun(context)
    }
    fun queueOnFollow(context: Context, showId: String) {
        require(showId.isNotBlank() && showId.length <= 4096)
        if (!settings(context).autoDownloadOnFollow || !BrinkAutoDownloadPlus.allowed()) return
        val events = prefs(context).getStringSet("followEvents", emptySet()).orEmpty()
        check(prefs(context).commitChanges { putStringSet("followEvents", (events + showId).take(500).toSet()) })
        requestRun(context)
    }
    /**
     * iPhone: switching a show's automatic downloads on saves its latest episodes now, not only later releases.
     * Call when the listener turns a show on; the next run downloads up to [BACKFILL_LIMIT] of its newest unplayed
     * episodes within its own limit. Restores and app updates never call this, so they never backfill a library.
     */
    fun queueBackfill(context: Context, showId: String) {
        require(showId.isNotBlank() && showId.length <= 4096)
        val events = prefs(context).getStringSet("backfillEvents", emptySet()).orEmpty()
        check(prefs(context).commitChanges { putStringSet("backfillEvents", (events + showId).take(500).toSet()) })
        requestRun(context)
    }
    internal const val BACKFILL_LIMIT = 5
    /**
     * Add downloads to Up Next: remember a finished automatic download for the app to queue. The app does the
     * queueing (it owns Up Next) the next time it reads downloads, so a download that finishes while Brink is
     * closed still joins. At most [UP_NEXT_CANDIDATES] are kept.
     */
    internal fun noteFinishedAutomatic(context: Context, downloads: BrinkDownloads, downloadId: Long) {
        if (!settings(context).addDownloadsToUpNext) return
        val records = downloads.automaticRecords()
        val id = records.keys().asSequence().firstOrNull { records.optJSONObject(it)?.optLong("downloadId") == downloadId } ?: return
        val saved = prefs(context).getStringSet("upNextCandidates", emptySet()).orEmpty()
        if (id in saved) return
        check(prefs(context).commitChanges { putStringSet("upNextCandidates", (saved + id).toList().takeLast(UP_NEXT_CANDIDATES).toSet()) })
    }
    /** The finished automatic downloads waiting to join Up Next; reading them clears the list. */
    internal fun takeUpNextCandidates(context: Context): Set<String> {
        val saved = prefs(context).getStringSet("upNextCandidates", emptySet()).orEmpty()
        if (saved.isNotEmpty()) check(prefs(context).commitChanges { remove("upNextCandidates") })
        return saved
    }
    private const val UP_NEXT_CANDIDATES = 50
    /** iPhone: only episodes released in the last 14 days join Up Next. */
    internal const val UP_NEXT_WINDOW_MS = 14L * 24 * 60 * 60 * 1000
    /** Shows downloading new releases now, with Brink+ applied. Reads only small preference files. */
    fun activeShowIds(context: Context): Set<String> = activeShows(context)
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
                check(prefs(app).commitChanges {
                    prefs(app).all.keys.filter { it.startsWith("baseline:") || it.startsWith("completed:") || it == "followEvents" || it == "backfillEvents" }.forEach(this::remove)
                })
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
        "playlistIds", "autoDownloadOnFollow", "playlistLimits", "playlists", "completed", "allFollowed", "allFollowedOptOuts",
        "followCount", "cleanupAfterDays", "keepAtMost", "storageLimitMb", "backfillEvents")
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
    private fun activeShows(context: Context): Set<String> {
        val followed = BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty()
        return BrinkAutoDownloadShows.active(followed, BrinkShowPreferencesStore(context).snapshot(), settings(context), BrinkAutoDownloadPlus.allowed())
    }
    private fun showActive(context: Context, showId: String): Boolean = BrinkAutoDownloadShows.isActive(showId,
        BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty(),
        BrinkShowPreferencesStore(context).get(showId), settings(context), BrinkAutoDownloadPlus.allowed())
    private fun reconcile(context: Context, immediate: Boolean) {
        if (BrinkStorage.restoring) return
        val settings = settings(context)
        val shows = activeShows(context)
        // Enabling a show establishes a clock baseline; never fetch its historical catalog here.
        check(prefs(context).commitChanges {
            val valid = shows.map(::baselineKey).toSet()
            prefs(context).all.keys.filter { it.startsWith("baseline:") && it !in valid }.forEach(this::remove)
            shows.forEach { id -> if (!prefs(context).contains(baselineKey(id))) putLong(baselineKey(id), System.currentTimeMillis()) }
        })
        val cleanupLimits = settings.cleanupAfterDays > 0 || settings.keepAtMost > 0 ||
            BrinkShowPreferencesStore(context).snapshot().values.any { it.removeDownloadAfterFinish }
        val enabled = (settings.enabled && (shows.isNotEmpty() || settings.autoDownloadUpNext || settings.playlistIds.isNotEmpty() || settings.autoDownloadOnFollow)) ||
            settings.cleanupPlayed || cleanupLimits || BrinkDownloads(context).hasPending()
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
        val wait = BrinkAutoDownloadWaitRecorder()
        try { runOnce(context.applicationContext, immediate, networked, wait).also { recordWait(context.applicationContext, wait) } } finally {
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
    /** The last reason automatic downloads were held back, for the Downloads card; written only when it changes. */
    fun waitStatus(context: Context): BrinkAutoDownloadWaitStatus? = prefs(context).getString("waitReason", null)
        ?.let { name -> BrinkAutoDownloadWait.entries.firstOrNull { it.name == name } }
        ?.let { BrinkAutoDownloadWaitStatus(it, prefs(context).getInt("waitCount", 0)) }
    private fun recordWait(context: Context, wait: BrinkAutoDownloadWaitRecorder) {
        val reason = if (wait.admitted) null else wait.reason
        BrinkPersistenceExecutor.submit {
            val saved = prefs(context).getString("waitReason", null)
            if (saved != reason?.name) check(prefs(context).commitChanges {
                if (reason == null) remove("waitReason") else putString("waitReason", reason.name)
            })
        }
    }
    private suspend fun runOnce(context: Context, immediate: Boolean, networked: Boolean, wait: BrinkAutoDownloadWaitRecorder): ListenableWorker.Result {
        val epoch = BrinkStorage.restoreEpoch()
        val downloads = BrinkDownloads(context)
        if (!BrinkPersistenceExecutor.submit { downloads.recoverInterruptedTransfers() }.get()) return ListenableWorker.Result.retry()
        val config = BrinkPersistenceExecutor.submit { settings(context) }.get()
        BrinkPersistenceExecutor.mutate(context, epoch) {
            val cleanupSettings = settings(context)
            // A show's own "Remove after I finish" cleans its played automatic copies even with the global switch off.
            val finishShows = BrinkShowPreferencesStore(context).snapshot().filterValues { it.removeDownloadAfterFinish }.keys
            val limits = cleanupSettings.cleanupAfterDays > 0 || cleanupSettings.keepAtMost > 0
            if (!cleanupSettings.cleanupPlayed && finishShows.isEmpty() && !limits) return@mutate
            val records = downloads.automaticRecords()
            fun cleansPlayed(id: String) = cleanupSettings.cleanupPlayed || records.optJSONObject(id)?.optString("showId") in finishShows
            val automatic = downloads.automaticIds()
            val completed = completed(context)
            val protected = protectedIds(context)
            val now = System.currentTimeMillis()
            check(prefs(context).commitChanges {
                val validCompletionKeys = automatic.map(::completionKey).toSet()
                val cursor = prefs(context).getInt("cleanupCursor", 0)
                val page = BrinkDownloadManagementPolicy.rotating(automatic, cursor, 32)
                putInt("cleanupCursor", if (automatic.isEmpty()) 0 else (cursor.mod(automatic.size) + page.size) % automatic.size)
                page.forEach { id ->
                    val key = completionKey(id)
                    if (id !in completed) remove(key)
                    else if (!prefs(context).contains(key)) putLong(key, now)
                    if (cleansPlayed(id) && BrinkDownloadCleanupPolicy.eligible(id, automatic, completed, protected,
                            prefs(context).getLong(key, 0).takeIf { it > 0 }, now)) {
                        downloads.removeAutomatic(id) {
                            BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || !cleansPlayed(id) ||
                                id !in completed(context) || id in protectedIds(context)
                        }
                        remove(key)
                    }
                }
                prefs(context).all.keys.filter { it.startsWith("completed:") && it !in validCompletionKeys }.forEach(this::remove)
            })
            if (limits) {
                val remaining = downloads.automaticIds()
                val dated = remaining.map { id -> id to (records.optJSONObject(id)?.optLong("requestedAt") ?: 0L) }
                BrinkDownloadCleanupPolicy.limitRemovals(dated, protected, now, cleanupSettings.cleanupAfterDays, cleanupSettings.keepAtMost)
                    .forEach { id ->
                        downloads.removeAutomatic(id) {
                            BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || id in protectedIds(context)
                        }
                    }
            }
        }.get()
        BrinkPersistenceExecutor.submit { downloads.drainPending(epoch) }.get()
        if (!config.enabled) return ListenableWorker.Result.success()
        if (!BrinkDownloadConstraints.chargingAllowed(context, config.onlyWhenCharging)) {
            wait.reason = BrinkAutoDownloadWait.WaitingToCharge
            return ListenableWorker.Result.success()
        }
        val networkAllowed = try {
            val manager = context.getSystemService(android.net.ConnectivityManager::class.java)
            val network = manager.activeNetwork
            val capabilities = network?.let(manager::getNetworkCapabilities)
            val online = capabilities?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            val dataSaver = manager.isActiveNetworkMetered && manager.restrictBackgroundStatus == android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
            if (online && config.wifiOnly && manager.isActiveNetworkMetered) wait.reason = BrinkAutoDownloadWait.WaitingForWifi
            else if (online && dataSaver) wait.reason = BrinkAutoDownloadWait.DataSaver
            online && (!config.wifiOnly || !manager.isActiveNetworkMetered) && !dataSaver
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
        suspend fun enqueue(episode: Episode, fromQueue: Boolean, fromPlaylist: String? = null, fromFollow: Boolean = false,
            fromBackfill: Boolean = false): Boolean {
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
            val budget = currentSettings.storageBudgetBytes(constrained) ?: Long.MAX_VALUE
            val reserve = if (constrained) 128L * 1024 * 1024 else 256L * 1024 * 1024
            val path = context.getExternalFilesDir(android.os.Environment.DIRECTORY_PODCASTS) ?: return@mutate false
            if (!path.exists()) path.mkdirs()
            if (bytes > budget - size) { wait.reason = BrinkAutoDownloadWait.StorageLimitFull; return@mutate false }
            if (StatFs(path.absolutePath).availableBytes < reserve + size) { wait.reason = BrinkAutoDownloadWait.StorageLow; return@mutate false }
            if (!currentSettings.enabled || !BrinkDownloadConstraints.chargingAllowed(context, currentSettings.onlyWhenCharging) ||
                downloads.activeCount() >= maxActive || BrinkArchiveStore(context).isArchived(episode.id) ||
                downloads.isAutoSuppressed(episode.id) || episode.id in snapshot || episode.id in completed(context)) return@mutate false
            // The per-show limit caps episodes still waiting to be heard. Counting played or archived copies kept
            // (cleanup of played downloads is off by default) stopped a show's new episodes after its first three.
            val played = completed(context)
            val archives = BrinkArchiveStore(context)
            val showLimit = BrinkShowPreferencesStore(context).get(episode.showId).autoDownloadLimit ?: currentSettings.perShowLimit
            // Download on follow asks for the latest N; it may exceed the per-show limit that governs later releases.
            if (downloads.automaticCount(episode.showId, snapshot) { it !in played && !archives.isArchived(it) } >=
                (if (fromFollow) maxOf(showLimit, currentSettings.followDownloadCount) else showLimit)) return@mutate false
            val plus = BrinkAutoDownloadPlus.allowed()
            val allowed = if (fromQueue) currentSettings.autoDownloadUpNext && episode.id in BrinkPlaybackStore(context).snapshot().queue
                else if (fromPlaylist != null) plus && fromPlaylist in currentSettings.playlistIds && BrinkDownloadPlaylistCandidates.contains(context, fromPlaylist, episode.id)
                else if (fromFollow) plus && currentSettings.autoDownloadOnFollow && episode.showId in BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty()
                else if (fromBackfill) showActive(context, episode.showId)
                else showActive(context, episode.showId) &&
                    episode.publishedAt >= prefs(context).getLong(baselineKey(episode.showId), Long.MAX_VALUE)
            if (!allowed) return@mutate false
            downloads.request(episode, automatic = true, unmeteredOnly = currentSettings.wifiOnly, expectedBytes = size)
            wait.admitted = true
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
        val plus = BrinkAutoDownloadPlus.allowed()
        // Follow events save a newly followed show's latest N (Brink+); backfill events save a show's latest
        // episodes once its automatic downloads are switched on. One show of each kind per run, round-robin.
        for ((eventsKey, cursorKey, fromFollow) in listOf(Triple("followEvents", "followCursor", true), Triple("backfillEvents", "backfillCursor", false))) {
            if (fromFollow && (!config.autoDownloadOnFollow || !plus)) continue
            if (remaining <= 0 || remainingProbes <= 0) return ListenableWorker.Result.success()
            val event = BrinkPersistenceExecutor.submit {
                // A show unfollowed (or switched off) before its downloads kept its event: every run probed its feed, forever.
                val followed = BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty()
                val saved = prefs(context).getStringSet(eventsKey, emptySet()).orEmpty()
                val events = saved.filter { it in followed && (fromFollow || showActive(context, it)) }.sorted()
                if (events.size != saved.size) check(prefs(context).commitChanges { putStringSet(eventsKey, events.toSet()) })
                val cursor = prefs(context).getInt(cursorKey, 0)
                if (events.isEmpty()) null else events[cursor.mod(events.size)].also {
                    check(prefs(context).commitChanges { putInt(cursorKey, (cursor.mod(events.size) + 1) % events.size) })
                }
            }.get() ?: continue
            val count = if (fromFollow) config.followDownloadCount else minOf(BACKFILL_LIMIT,
                BrinkPersistenceExecutor.submit { BrinkShowPreferencesStore(context).get(event).autoDownloadLimit ?: config.perShowLimit }.get())
            // The newest unplayed episodes not already saved, read from the light browse index rather than a page of
            // previews: a long or oldest-first feed hid its latest episode beyond the first 128 rows.
            val archive = BrinkArchiveStore(context)
            val candidates = try {
                releaseCandidates(context, event, 0L..Long.MAX_VALUE, count, completed(context), downloads.snapshot().keys,
                    { downloads.isAutoSuppressed(it) || archive.isArchived(it) }) { check(epoch == BrinkStorage.restoreEpoch()) }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
            var settled = 0
            for (candidate in candidates) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val admitted = enqueue(candidate, false, fromFollow = fromFollow, fromBackfill = !fromFollow)
                if (admitted) remaining--
                val done = admitted || BrinkPersistenceExecutor.submit { candidate.id in downloads.snapshot() || candidate.id in completed(context) ||
                    downloads.isAutoSuppressed(candidate.id) || BrinkArchiveStore(context).isArchived(candidate.id) }.get()
                if (done) settled++
                if (remaining <= 0 || remainingProbes <= 0) break
            }
            // Keep transient failures for the next fair round; never turn following into an open-ended backfill. A show
            // whose episodes haven't loaded yet (just followed) keeps its event; one with nothing left to save drops it.
            val loaded = candidates.isNotEmpty() || BrinkPersistenceExecutor.submit { BrinkCatalogStore.browseKeys(context, event).any() }.get()
            if (loaded && settled == candidates.size) BrinkPersistenceExecutor.mutate(context, epoch) {
                check(prefs(context).commitChanges { putStringSet(eventsKey, prefs(context).getStringSet(eventsKey, emptySet()).orEmpty() - event) })
            }.get()
        }
        if (remaining <= 0 || remainingProbes <= 0) return ListenableWorker.Result.success()
        // One selected playlist page per run, round-robin across sources and stable offsets.
        val playlist = if (!plus) null else BrinkPersistenceExecutor.mutate(context, epoch) {
            val keys = settings(context).playlistIds.sorted()
            val cursor = prefs(context).getInt("playlistCursor", 0)
            if (keys.isEmpty()) null else keys[cursor.mod(keys.size)].also {
                check(prefs(context).commitChanges { putInt("playlistCursor", (cursor.mod(keys.size) + 1) % keys.size) })
            }
        }.get()
        if (playlist != null) {
            val candidates = BrinkPersistenceExecutor.mutate(context, epoch) {
                val key = "playlistOffset:" + BrinkFeedParser.stableId(playlist)
                val limit = settings(context).playlistLimits[playlist]
                if (limit != null) BrinkDownloadPlaylistCandidates.firstEpisodes(context, playlist, limit, downloads.snapshot()).take(10)
                else {
                    val page = BrinkDownloadPlaylistCandidates.page(context, playlist, prefs(context).getInt(key, 0), downloads.snapshot())
                    check(prefs(context).commitChanges { putInt(key, page.next) })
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
            check(prefs(context).commitChanges { putLong("lastFeedRoundAt", now) })
            val active = activeShows(context).sorted()
            val cursor = prefs(context).getInt("cursor", 0)
            val batch = BrinkShowReleasePolicy.batch(active, cursor)
            check(prefs(context).commitChanges { putInt("cursor", if (active.isEmpty()) 0 else (cursor.mod(active.size) + batch.size) % active.size) })
            batch
        }.get().orEmpty()
        val repository = BrinkRepository(context)
        for (showId in selected) {
            val task = kotlin.coroutines.coroutineContext
            task.ensureActive()
            fun canRefresh(): Boolean = !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                prefs(context).getBoolean("enabled", true) &&
                showActive(context, showId)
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
                        else {
                            downloads.captureCompleted(id)
                            if (BrinkAdPrintWorker.enabled(context)) BrinkAdPrintWorker.schedule(context)
                            BrinkDownloadAutomation.noteFinishedAutomatic(context.applicationContext, downloads, id)
                        }
                    } else BrinkDownloadAutomation.scheduleQueueDrain(context.applicationContext)
                }
            } finally {
                BrinkDownloadEvents.publish()
                BrinkDownloadAutomation.requestRun(context.applicationContext)
            }
        }.whenComplete { _, _ -> result.finish() }
    }
}
