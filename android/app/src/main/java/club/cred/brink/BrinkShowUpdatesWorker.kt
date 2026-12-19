package club.cred.brink

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

internal data class BrinkReleaseLedger(val watermark: Long, val seen: List<String>, val saturated: Boolean = false)
internal object BrinkShowReleasePolicy {
    fun baseline(episodes: Sequence<BrinkEpisodeBrowseKey>, now: Long): BrinkReleaseLedger {
        var watermark = 0L
        var saturated = false
        val boundary = java.util.TreeSet<String>()
        for (episode in episodes) {
            if (episode.publishedAt <= 0 || episode.publishedAt > now || episode.publishedAt < watermark) continue
            if (episode.publishedAt > watermark) {
                watermark = episode.publishedAt
                boundary.clear()
                saturated = false
            }
            boundary.add(episode.id)
            if (boundary.size > 32) { saturated = true; boundary.pollLast() }
        }
        return BrinkReleaseLedger(watermark, boundary.toList(), saturated)
    }

    fun advance(previous: BrinkReleaseLedger?, episodes: List<Episode>, now: Long): Pair<BrinkReleaseLedger, List<Episode>> {
        val published = episodes.filter { it.publishedAt in 1..now }
            .distinctBy { it.id }.sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id })
        val releases = if (previous == null) emptyList() else published.filter {
            (it.publishedAt > previous.watermark || (it.publishedAt == previous.watermark && !previous.saturated)) && it.id !in previous.seen
        }
        val watermark = maxOf(previous?.watermark ?: 0, published.firstOrNull()?.publishedAt ?: 0)
        // An exact unbounded tie set would defeat the ledger's memory/storage budget. Once
        // more than 32 IDs share its boundary, close that timestamp rather than repeatedly
        // alerting for evicted IDs. A strictly newer release opens a fresh boundary.
        val boundaryIds = (published.filter { it.publishedAt == watermark }.map { it.id } +
            if (previous?.watermark == watermark) previous.seen else emptyList()).distinct().sorted()
        val saturated = boundaryIds.size > 32 ||
            (previous?.watermark == watermark && previous.saturated)
        return BrinkReleaseLedger(watermark, boundaryIds.take(32), saturated) to releases
    }
    fun batch(ids: List<String>, cursor: Int, size: Int = 4): List<String> = if (ids.isEmpty()) emptyList() else
        List(minOf(size, ids.size)) { ids[(cursor.mod(ids.size) + it) % ids.size] }
    /**
     * Shows refreshed per pass and how many at once. Every followed show alerts, so four an hour left a
     * 60-show library a day behind. Low-memory phones parse one feed at a time and take smaller passes.
     */
    fun passSize(constrained: Boolean): Int = if (constrained) 12 else 30
    fun passParallelism(constrained: Boolean): Int = if (constrained) 1 else 3
}

/** Followed shows alert for new releases unless their bell is off. Alerts never queue, download or archive automatically; buttons act only when tapped. */
internal object BrinkShowUpdates {
    private const val WORK = "brink-show-release-alerts"
    const val CHANNEL_ID = "brink-show-releases"
    private const val CHANNEL = CHANNEL_ID
    private const val LEDGERS = "brink-release-ledgers"
    private const val BASELINE_BATCH = 16
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private fun native(context: Context) = BrinkStorage.preferences(context, "brink-native")
    private fun ledgers(context: Context) = BrinkStorage.preferences(context, LEDGERS)
    private fun key(id: String) = "show:" + BrinkFeedParser.stableId(id)
    private fun ledger(context: Context, id: String): BrinkReleaseLedger? = ledgers(context).getString(key(id), null)?.let {
        val json = JSONObject(it)
        val seen = json.optJSONArray("seen") ?: JSONArray()
        BrinkReleaseLedger(json.optLong("watermark"), List(minOf(32, seen.length())) { at -> seen.getString(at) }, json.optBoolean("saturated"))
    }
    private fun saveLedger(context: Context, id: String, value: BrinkReleaseLedger) {
        check(ledgers(context).commitChanges { putString(key(id), JSONObject().put("watermark", value.watermark)
            .put("seen", JSONArray(value.seen.take(32))).put("saturated", value.saturated).toString()) })
    }
    private fun active(context: Context): List<String> {
        val followed = native(context).getStringSet("followed", emptySet()).orEmpty()
        // Only shows with a changed setting have a saved record; the rest alert by default.
        val saved = BrinkShowPreferencesStore(context).snapshot()
        return followed.filter { saved[it]?.notifications ?: true }
            .sortedWith(compareByDescending<String> { saved[it]?.priority == true }.thenBy { it })
    }
    fun install(context: Context) {
        val app = context.applicationContext
        // Invoked on the shared persistence worker. Listener callbacks merely enqueue work.
        if (listener != null) return
        val nativePreferences = native(app)
        listener = SharedPreferences.OnSharedPreferenceChangeListener { source, key ->
            if (source !== nativePreferences || key == null || key == "followed") {
                BrinkPersistenceExecutor.submit { reconcile(app) }
            }
        }.also {
            nativePreferences.registerOnSharedPreferenceChangeListener(it)
            BrinkShowPreferencesStore(app).preferences.registerOnSharedPreferenceChangeListener(it)
        }
        reconcile(app)
    }
    private fun reconcile(context: Context) {
        if (BrinkStorage.restoring) return
        val ids = active(context)
        val validKeys = ids.map(::key).toSet()
        check(ledgers(context).commitChanges {
            ledgers(context).all.keys.filter { it.startsWith("show:") && it !in validKeys }.forEach(this::remove)
        })
        // Every followed show needs a baseline, which reads its episode index. This queue also serves
        // playback, so a large library is baselined a few shows at a time. A show checked before its turn
        // is baselined by that check, without alerting.
        val pending = ids.filter { id -> !ledgers(context).contains(key(id)) && BrinkCatalogStore.containsShow(context, id) }
        pending.take(BASELINE_BATCH).forEach { id ->
            saveLedger(context, id, BrinkShowReleasePolicy.baseline(BrinkCatalogStore.browseKeys(context, id), System.currentTimeMillis()))
        }
        if (pending.size > BASELINE_BATCH) BrinkPersistenceExecutor.submit { reconcile(context) }
        val manager = WorkManager.getInstance(context)
        if (ids.isEmpty()) manager.cancelUniqueWork(WORK)
        // UPDATE keeps the running schedule but lets an app update change the interval.
        else manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE,
            PeriodicWorkRequestBuilder<BrinkShowUpdatesWorker>(30, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()).build())
    }
    private fun notificationsAllowed(context: Context): Boolean {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return false
        // iPhone New Episode Alerts: pauses release alerts on this device and keeps each show's bell.
        if (!BrinkPlaybackSettingsStore(context).snapshot().releaseAlerts) return false
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.brink_ui2_new_episodes_channel), NotificationManager.IMPORTANCE_DEFAULT))
        return NotificationManagerCompat.from(context).areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }
    /** The followed shows with their bell on, for the push roster and a pushed release. */
    fun alertingShows(context: Context): List<String> = active(context)
    fun alertsAllowed(context: Context): Boolean = notificationsAllowed(context)

    /**
     * Refreshes one opted-in show and alerts for releases its ledger has not seen. The hourly pass and a
     * pushed release both come through here, so the ledger keeps either from alerting twice.
     * True when an alert was posted.
     */
    suspend fun check(context: Context, repository: BrinkRepository, id: String, epoch: Long): Boolean {
        val task = currentCoroutineContext()
        BrinkPersistenceExecutor.submit {
            if (epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring || id !in active(context) || !BrinkCatalogStore.containsShow(context, id)) null
            else BrinkCatalogStore.header(context, id)
        }.get() ?: return false
        val fetched = repository.refreshSavedShow(id)
        task.ensureActive()
        val release = BrinkPersistenceExecutor.mutate(context, epoch) {
            task.ensureActive()
            if (id !in active(context)) return@mutate null
            if (!BrinkCatalogStore.containsShow(context, id)) return@mutate null
            val current = BrinkCatalogStore.header(context, id)
            val result = BrinkShowReleasePolicy.advance(ledger(context, id), fetched.episodes, System.currentTimeMillis())
            BrinkCatalogStore.addReleases(context, fetched)
            saveLedger(context, id, result.first)
            task.ensureActive()
            current.getString("title") to result.second
        }.get() ?: return false
        return BrinkPersistenceExecutor.submit {
            task.ensureActive()
            if (epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring && id in active(context) && notificationsAllowed(context) && release.second.isNotEmpty()) {
                val intent = BrinkEpisodeLaunchIntents.pendingIntent(context, release.second.first().id)
                val text = if (release.second.size == 1) release.second.first().title else context.resources.getQuantityString(
                    R.plurals.brink_ui2_new_episodes_notification, release.second.size, release.second.size, release.second.first().title)
                val tag = BrinkEpisodeLaunchIntents.notificationTag(id)
                val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_brink)
                    .setContentTitle(release.first).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                    .setContentIntent(intent).setAutoCancel(true)
                val playback = BrinkPlaybackSettingsStore(context).snapshot()
                BrinkReleaseBadgePolicy.apply(builder, playback, release.second.size)
                BrinkEpisodeNotificationActions.add(builder, context, playback.newEpisodeActions,
                    release.second.first(), tag)
                context.getSystemService(NotificationManager::class.java).notify(tag, 0, builder.build())
                true
            } else false
        }.get()
    }

    suspend fun run(context: Context): ListenableWorker.Result = withContext(Dispatchers.IO) {
        if (!notificationsAllowed(context)) return@withContext ListenableWorker.Result.success()
        val epoch = BrinkStorage.restoreEpoch()
        val constrained = BrinkDeviceProfile.from(context).constrained
        val selected = BrinkPersistenceExecutor.submit {
            if (BrinkStorage.restoring) emptyList() else {
                val ids = active(context)
                val cursor = ledgers(context).getInt("cursor", 0)
                val batch = BrinkShowReleasePolicy.batch(ids, cursor, BrinkShowReleasePolicy.passSize(constrained))
                check(ledgers(context).commitChanges { putInt("cursor", if (ids.isEmpty()) 0 else (cursor.mod(ids.size) + batch.size) % ids.size) })
                batch
            }
        }.get()
        val repository = BrinkRepository(context)
        val progress = BrinkRefreshNotifications.begin(context, selected.size, BrinkLibrarySettingsStore(context).snapshot().notifyRefresh)
        val slots = Semaphore(BrinkShowReleasePolicy.passParallelism(constrained))
        try { coroutineScope { selected.forEach { id -> launch { slots.withPermit {
            ensureActive()
            if (!notificationsAllowed(context)) return@withPermit
            try { check(context, repository, id, epoch) }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* One unavailable publisher must not starve the next opted-in show. */ }
            finally { progress?.let { synchronized(it) { it.advance() } } }
        } } } } } finally { progress?.close() }
        ListenableWorker.Result.success()
    }
}

class BrinkShowUpdatesWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        if (!BrinkRefreshPolicy.backgroundAllowed(applicationContext)) Result.success() else BrinkShowUpdates.run(applicationContext)
}

/**
 * iPhone New Episode Badge. Android launchers draw the dot from the alert itself; this sets what a
 * launcher may show with it: no badge icon when off, a dot (count 1) or the number of new episodes.
 */
internal object BrinkReleaseBadgePolicy {
    fun number(settings: BrinkPlaybackSettings, episodes: Int): Int = when {
        !settings.releaseBadge -> 0
        settings.releaseBadgeCount -> episodes.coerceAtLeast(1)
        else -> 1
    }
    fun apply(builder: NotificationCompat.Builder, settings: BrinkPlaybackSettings, episodes: Int) {
        builder.setBadgeIconType(if (settings.releaseBadge) NotificationCompat.BADGE_ICON_SMALL else NotificationCompat.BADGE_ICON_NONE)
        builder.setNumber(number(settings, episodes))
    }
}
