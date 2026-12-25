package club.cred.brink

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import androidx.work.*
import club.cred.brink.thirdparty.PocketCastsArchivePolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

internal const val UNFINISHED_AFTER_24H_MS = 86_400_000L

/** Offline maintenance: at most 128 preview rows and 32 new archives per pass. */
internal object BrinkRetentionMaintenance {
    private val running = AtomicBoolean(false)
    private const val PERIODIC = "brink-retention-periodic"
    internal const val IMMEDIATE = "brink-retention-now"
    private const val SWEEP_DELAY_MINUTES = 10L
    private val dirty = AtomicBoolean(false)
    private val installed = AtomicBoolean(false)
    private val requestQueued = AtomicBoolean(false)
    private var restoreListener: (() -> Unit)? = null
    private var lastRequest = Long.MIN_VALUE
    private var nextWakeAt = Long.MIN_VALUE
    private val listeners = mutableListOf<SharedPreferences.OnSharedPreferenceChangeListener>()
    fun install(context: Context) {
        val app = context.applicationContext
        if (installed.compareAndSet(false, true)) {
            listOf("brink-progress", BrinkArchiveStore.FAMILY, "brink-native").forEach { family ->
                val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                    // Completion drives played-episode rules; position checkpoints only bump "revision".
                    // Inactivity rules are time-based and covered by the hourly periodic run.
                    if ((family == "brink-progress" && (key == "completed" || key == null)) ||
                        (family == BrinkArchiveStore.FAMILY && key in setOf("settings", "shows")) ||
                        (family == "brink-native" && key in setOf("followed", "liked", "bookmarksRevision", "librarySettings")))
                        requestRun(app, immediate = family == BrinkArchiveStore.FAMILY)
                }
                listeners.add(listener)
                BrinkStorage.preferences(app, family).registerOnSharedPreferenceChangeListener(listener)
            }
            restoreListener = { requestRun(app) }.also { BrinkShowPreferencesEvents.addRestoreListener(it) }
        }
        BrinkPersistenceExecutor.submit { reconcile(app) }
    }
    internal fun unfinishedEligible(
        archived: Boolean,
        hardProtected: Boolean,
        liked: Boolean,
        includeLiked: Boolean,
        completed: Boolean,
        positionMs: Long,
        lastPlayedAt: Long,
        interaction: Long,
        now: Long,
    ): Boolean = !archived && !hardProtected && (!liked || includeLiked) && !completed &&
        positionMs > 0L && lastPlayedAt > 0L && lastPlayedAt <= now && interaction < lastPlayedAt

    internal fun enabled(context: Context): Boolean {
        val store = BrinkArchiveStore(context)
        val settings = store.settings()
        return BrinkLibrarySettingsStore(context).snapshot().deleteFileAfterPlaying ||
            settings.played != BrinkArchivePlayed.Never || settings.inactive != BrinkArchiveInactive.Never ||
            settings.unfinishedAfter24Hours ||
            store.showSettings().values.any { (it.played != null && it.played != BrinkArchivePlayed.Never) ||
                (it.inactive != null && it.inactive != BrinkArchiveInactive.Never) || it.episodeLimit > 0 ||
                it.unfinishedAfter24Hours == true }
    }
    private fun reconcile(context: Context) {
        val manager = WorkManager.getInstance(context)
        if (!enabled(context) && !BrinkArchiveStore(context).hasPending()) {
            manager.cancelUniqueWork(PERIODIC)
            check(BrinkStorage.preferences(context, BrinkArchiveStore.FAMILY).commitChanges { putBoolean("scheduled", false) }); return
        }
        check(BrinkStorage.preferences(context, BrinkArchiveStore.FAMILY).commitChanges { putBoolean("scheduled", true) })
        manager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BrinkRetentionWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build()).build())
    }
    fun requestRun(context: Context, immediate: Boolean = false) {
        if (BrinkStorage.restoring || !requestQueued.compareAndSet(false, true)) return
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            try {
                if (BrinkStorage.restoring) return@submit
                if (!enabled(app) && !BrinkArchiveStore(app).hasPending()) {
                    // Cached settings and pending count only: no SQL or WorkManager on every
                    // progress checkpoint while retention is disabled.
                    if (BrinkStorage.preferences(app, BrinkArchiveStore.FAMILY).getBoolean("scheduled", false)) reconcile(app)
                    return@submit
                }
                dirty.set(true)
                val now = SystemClock.elapsedRealtime()
                val delay = if (immediate || lastRequest == Long.MIN_VALUE) 0L else (60_000 - (now - lastRequest)).coerceAtLeast(0)
                if (!immediate && delay > 0 && now < nextWakeAt) return@submit
                if (delay == 0L) lastRequest = now
                nextWakeAt = now + delay
                val policy = if (immediate) ExistingWorkPolicy.REPLACE else ExistingWorkPolicy.KEEP
                WorkManager.getInstance(app).enqueueUniqueWork(IMMEDIATE, policy,
                    OneTimeWorkRequestBuilder<BrinkRetentionWorker>().addTag(IMMEDIATE).setInitialDelay(delay, TimeUnit.MILLISECONDS).build())
                reconcile(app)
            } finally { requestQueued.set(false) }
        }
    }
    /** [chained] is true when this run is the unique immediate work itself, so a successor appends after it. */
    suspend fun run(context: Context, chained: Boolean = false): ListenableWorker.Result = withContext(Dispatchers.IO) {
        if (!running.compareAndSet(false, true)) return@withContext ListenableWorker.Result.success()
        var sweeping = false
        try {
            val epoch = BrinkStorage.restoreEpoch()
            dirty.set(false)
            val pass = BrinkPersistenceExecutor.mutate(context, epoch) { runPass(context) }.get()
            if (pass?.urgent == true) dirty.set(true)
            sweeping = pass?.sweeping == true
            ListenableWorker.Result.success()
        } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (_: Exception) { ListenableWorker.Result.retry() }
        finally {
            running.set(false)
            if (!BrinkStorage.restoring) {
                val manager = WorkManager.getInstance(context)
                if (dirty.getAndSet(false)) {
                    manager.enqueueUniqueWork(IMMEDIATE, ExistingWorkPolicy.APPEND_OR_REPLACE,
                        OneTimeWorkRequestBuilder<BrinkRetentionWorker>().addTag(IMMEDIATE).setInitialDelay(5, TimeUnit.SECONDS).build())
                } else if (sweeping) {
                    // Only the fair catalogue scan is unfinished. Inactivity rules are a day or longer, so
                    // spread the sweep out instead of holding the shared writer once a minute for hours.
                    // A periodic run never appends a second chain behind a pending one.
                    manager.enqueueUniqueWork(IMMEDIATE, if (chained) ExistingWorkPolicy.APPEND_OR_REPLACE else ExistingWorkPolicy.KEEP,
                        OneTimeWorkRequestBuilder<BrinkRetentionWorker>().addTag(IMMEDIATE)
                            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
                            .setInitialDelay(SWEEP_DELAY_MINUTES, TimeUnit.MINUTES).build())
                }
            }
        }
    }
    private fun hardProtectedIds(context: Context): Set<String> {
        val playback = BrinkPlaybackStore(context).snapshot()
        return buildSet {
            playback.currentId?.let(::add)
            addAll(BrinkDownloadPlaybackProtection.snapshot())
            addAll(BrinkBookmarksStore(context).snapshot().map { it.episodeId })
        }
    }
    private fun protectedIds(context: Context): Set<String> {
        val playback = BrinkPlaybackStore(context).snapshot()
        return buildSet {
            addAll(hardProtectedIds(context)); addAll(playback.queue)
        }
    }
    private fun removeFromPendingQueue(context: Context, archivedIds: Set<String>) {
        if (archivedIds.isEmpty()) return
        val store = BrinkPlaybackStore(context)
        val snapshot = store.snapshot()
        val updatedQueue = snapshot.queue.filterNot { it in archivedIds || it == snapshot.currentId }
        if (updatedQueue.size != snapshot.queue.size) {
            store.save(snapshot.copy(queue = updatedQueue))
        }
    }
    /** Archive unfinished episodes from the same show when real playback starts on another episode. */
    internal fun archiveUnfinishedOnSameShowSwitch(context: Context, startedEpisodeId: String,
        now: Long = System.currentTimeMillis()): Int {
        if (BrinkStorage.restoring) return 0
        val app = context.applicationContext
        return BrinkStorage.transaction(app) {
            val startedEpisode = BrinkCatalogStore.preview(app, startedEpisodeId) ?: return@transaction 0
            val store = BrinkArchiveStore(app)
            val settings = store.settings()
            val showOverride = store.showSettings()[startedEpisode.showId]
            if (!settings.effectiveUnfinishedOnSwitch(showOverride)) return@transaction 0
            val progress = BrinkProgress(app).snapshot()
            val liked = BrinkStorage.preferences(app, "brink-native").getStringSet("liked", emptySet()).orEmpty()
            val hardProtected = hardProtectedIds(app)
            val eligibleIds = progress.resumes.entries.asSequence()
                .filter { (id, _) -> id != startedEpisodeId && id !in progress.completed }
                .mapNotNull { (id, resume) ->
                    val episode = BrinkCatalogStore.preview(app, id) ?: return@mapNotNull null
                    if (episode.showId != startedEpisode.showId) return@mapNotNull null
                    val entry = store.observe(id, now, false, resume.lastPlayedAt)
                    val ok = unfinishedEligible(
                        archived = entry.archived,
                        hardProtected = id in hardProtected || id in BrinkDownloadPlaybackProtection.snapshot(),
                        liked = id in liked,
                        includeLiked = settings.includeLiked,
                        completed = id in progress.completed,
                        positionMs = resume.positionMs,
                        lastPlayedAt = resume.lastPlayedAt,
                        interaction = entry.interaction,
                        now = now,
                    )
                    if (ok) id else null
                }.toList()
            if (eligibleIds.isEmpty()) return@transaction 0
            val archivedCount = store.archiveForMaintenance(eligibleIds, now)
            if (archivedCount > 0) {
                val archivedNow = eligibleIds.filter { store.isArchived(it) }.toSet()
                removeFromPendingQueue(app, archivedNow)
                BrinkStorage.onCommit { requestRun(app) }
            }
            archivedCount
        }
    }
    /** Work left after a pass: [urgent] needs a prompt follow-up; [sweeping] means only the catalogue scan is unfinished. */
    internal data class Pass(val urgent: Boolean, val sweeping: Boolean)
    internal fun runOnce(context: Context): Boolean = runPass(context).let { it.urgent || it.sweeping }
    internal fun runPass(context: Context, now: Long = System.currentTimeMillis()): Pass {
        val store = BrinkArchiveStore(context)
        val prefs = BrinkStorage.preferences(context, BrinkArchiveStore.FAMILY)
        val native = BrinkStorage.preferences(context, "brink-native")
        val settings = store.settings()
        val overrides = store.showSettings()
        val followed = native.getStringSet("followed", emptySet()).orEmpty()
        val liked = native.getStringSet("liked", emptySet()).orEmpty()
        val rulesEnabled = enabled(context)
        val progress = if (rulesEnabled) BrinkProgress(context).snapshot() else ListeningSnapshot(emptyList(), emptySet(), 0)
        val playback = BrinkPlaybackStore(context).snapshot()
        val hardProtected = hardProtectedIds(context)
        val queued = playback.queue.asSequence().filter { it != playback.currentId }.toSet()
        val protected = protectedIds(context)
        var archivedCount = 0
        val retiredFromQueue = mutableSetOf<String>()
        val anyUnfinished24h = settings.unfinishedAfter24Hours || overrides.values.any { it.unfinishedAfter24Hours == true }
        fun tryArchiveUnfinished24h(episode: Episode, show: BrinkRetentionOverrides): Boolean {
            if (archivedCount >= 32 || !settings.effectiveUnfinishedAfter24Hours(show)) return false
            val resume = progress.resumes[episode.id] ?: return false
            if (resume.lastPlayedAt <= 0L || now - resume.lastPlayedAt < UNFINISHED_AFTER_24H_MS) return false
            val entry = store.observe(episode.id, now, episode.id in progress.completed, resume.lastPlayedAt)
            if (!unfinishedEligible(
                    archived = entry.archived,
                    hardProtected = episode.id in hardProtected || episode.id in BrinkDownloadPlaybackProtection.snapshot(),
                    liked = episode.id in liked,
                    includeLiked = settings.includeLiked,
                    completed = episode.id in progress.completed,
                    positionMs = resume.positionMs,
                    lastPlayedAt = resume.lastPlayedAt,
                    interaction = entry.interaction,
                    now = now,
                )) return false
            val count = store.archiveForMaintenance(listOf(episode.id), now)
            if (count > 0) {
                archivedCount += count
                if (episode.id in queued && store.isArchived(episode.id)) retiredFromQueue.add(episode.id)
                return true
            }
            return false
        }
        fun process(episode: Episode, overLimit: Boolean) {
            if (episode.showId !in followed) return
            val show = overrides[episode.showId] ?: BrinkRetentionOverrides()
            if (!overLimit && tryArchiveUnfinished24h(episode, show)) return
            if (!overLimit && (show.played ?: settings.played) == BrinkArchivePlayed.Never &&
                (show.inactive ?: settings.inactive) == BrinkArchiveInactive.Never) return
            val entry = store.observe(episode.id, now, episode.id in progress.completed,
                progress.resumes[episode.id]?.lastPlayedAt ?: 0)
            if (archivedCount < 32 && PocketCastsArchivePolicy.eligible(now, entry.archived,
                    episode.id in protected || episode.id in BrinkDownloadPlaybackProtection.snapshot(),
                    episode.id in liked, settings.includeLiked, episode.id in progress.completed,
                    maxOf(entry.completed, entry.played), (show.played ?: settings.played).delayMs,
                    (show.inactive ?: settings.inactive).delayMs,
                    maxOf(entry.seen, entry.played, entry.downloaded, entry.interaction), entry.excludeLimit, overLimit, entry.interaction)) {
                archivedCount += store.archiveForMaintenance(listOf(episode.id), now)
            }
        }
        // Scan recent in-progress resumes directly so 24-hour unfinished rules do not wait behind large catalogues.
        if (anyUnfinished24h) {
            progress.resumes.entries.asSequence()
                .filter { (id, resume) -> id !in progress.completed && resume.positionMs > 0L && now - resume.lastPlayedAt >= UNFINISHED_AFTER_24H_MS }
                .take(64)
                .mapNotNull { (id, _) -> BrinkCatalogStore.preview(context, id) }
                .forEach { episode ->
                    if (episode.showId in followed) {
                        val show = overrides[episode.showId] ?: BrinkRetentionOverrides()
                        tryArchiveUnfinished24h(episode, show)
                    }
                }
        }
        // The global cursor always advances even when the archive budget is exhausted.
        // Recent playback completions do not wait behind a huge catalogue's fair scan cursor.
        if (rulesEnabled) progress.history.asSequence().filter { it.episodeId in progress.completed }
            .take(32).mapNotNull { BrinkCatalogStore.preview(context, it.episodeId) }.forEach { process(it, false) }
        val page = if (rulesEnabled) BrinkCatalogStore.previewPage(context, prefs.getInt("scanCursor", 0), 48)
            else BrinkEpisodePreviewPage(emptyList(), 0, 0, 0)
        page.episodes.forEach { process(it, false) }
        if (retiredFromQueue.isNotEmpty()) removeFromPendingQueue(context, retiredFromQueue)
        check(prefs.commitChanges { putInt("scanCursor", if (page.nextOffset >= page.total) 0 else page.nextOffset) })

        // Limits require an exact newest-N set. Build it incrementally, then enforce it in a
        // separate bounded pass. A feed version change invalidates both phases safely.
        val limited = overrides.filter { it.key in followed && it.value.episodeLimit > 0 }.keys.sorted()
        var limitMore = false
        if (limited.isNotEmpty()) {
            val showCursor = prefs.getInt("limitShow", 0).mod(limited.size)
            val showId = limited[showCursor]
            val limit = overrides.getValue(showId).episodeLimit
            val version = BrinkCatalogStore.showEpisodeVersion(context, showId) + ":" + limit
            val key = "archive-v1/limit/" + BrinkFeedParser.stableId(showId)
            var state = JSONObject(BrinkStorage.read(context, key) ?: "{}")
            if (state.optString("version") != version) state = JSONObject().put("version", version)
            val enforce = state.optBoolean("enforce")
            val rows = state.optJSONArray("top") ?: JSONArray()
            val top = mutableListOf<Pair<String, Long>>()
            repeat(rows.length()) { top.add(rows.getJSONObject(it).getString("id") to rows.getJSONObject(it).getLong("date")) }
            val limitPage = BrinkCatalogStore.showPreviewPage(context, showId, state.optInt("offset"), 48)
            limitPage.episodes.forEach { episode ->
                if (enforce) process(episode, top.none { it.first == episode.id })
                else if (store.entry(episode.id)?.excludeLimit != true) {
                    top.removeAll { it.first == episode.id }; top.add(episode.id to episode.publishedAt)
                    top.sortWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })
                    while (top.size > limit) top.removeAt(top.lastIndex)
                }
            }
            val done = limitPage.nextOffset >= limitPage.total
            limitMore = !done || !enforce
            state.put("offset", if (done) 0 else limitPage.nextOffset).put("enforce", enforce || done)
                .put("top", JSONArray().apply { top.forEach { put(JSONObject().put("id", it.first).put("date", it.second)) } })
            if (done && enforce) {
                // Rebuild next cycle so user unarchive exclusions and settings changes are respected.
                state.remove("top"); state.put("enforce", false)
            }
            check(prefs.commitChanges { putInt("limitShow", (showCursor + 1) % limited.size) })
            BrinkStorage.write(context, key, state.toString())
        }
        // Archive membership is durable before external DownloadManager removal. Failed or
        // protected removals retain a retry record across process death; unarchive clears it.
        val pending = if (store.hasPending()) store.pendingPage(prefs.getInt("deleteCursor", 0), 16)
            else emptyList<String>() to 0
        val downloads = BrinkDownloads(context)
        pending.first.forEach { id ->
            if (store.entry(id)?.let { it.archived && it.pendingDelete } == true && id !in protected && id !in BrinkDownloadPlaybackProtection.snapshot()) {
                try {
                    downloads.remove(id)
                    if (downloads.lookup(id) == null) store.clearPending(id)
                } catch (_: Exception) { /* Keep the durable retry marker. */ }
            }
        }
        check(prefs.commitChanges { putInt("deleteCursor", pending.second) })
        val filesMore = BrinkLocalFileCleanup.runOnce(context, progress.completed, protected)
        return Pass(urgent = limitMore || archivedCount > 0 || filesMore, sweeping = page.nextOffset < page.total)
    }
}

class BrinkRetentionWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = BrinkRetentionMaintenance.run(applicationContext,
        chained = BrinkRetentionMaintenance.IMMEDIATE in tags)
}
