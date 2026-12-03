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
    fun batch(ids: List<String>, cursor: Int): List<String> = if (ids.isEmpty()) emptyList() else
        List(minOf(4, ids.size)) { ids[(cursor.mod(ids.size) + it) % ids.size] }
}

/** Show bells opt into release alerts only: they never queue, download or archive automatically; buttons act only when tapped. */
internal object BrinkShowUpdates {
    private const val WORK = "brink-show-release-alerts"
    const val CHANNEL_ID = "brink-show-releases"
    private const val CHANNEL = CHANNEL_ID
    private const val LEDGERS = "brink-release-ledgers"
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
        check(ledgers(context).edit().putString(key(id), JSONObject().put("watermark", value.watermark)
            .put("seen", JSONArray(value.seen.take(32))).put("saturated", value.saturated).toString()).commit())
    }
    private fun active(context: Context): List<String> {
        val followed = native(context).getStringSet("followed", emptySet()).orEmpty()
        return BrinkShowPreferencesStore(context).snapshot().filter { (id, prefs) -> id in followed && prefs.notifications }
            .entries.sortedWith(compareByDescending<Map.Entry<String, BrinkShowPreferences>> { it.value.priority }.thenBy { it.key }).map { it.key }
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
        val editor = ledgers(context).edit()
        ledgers(context).all.keys.filter { it.startsWith("show:") && it !in validKeys }.forEach(editor::remove)
        check(editor.commit())
        ids.forEach { id ->
            if (ledger(context, id) == null && BrinkCatalogStore.containsShow(context, id)) {
                saveLedger(context, id, BrinkShowReleasePolicy.baseline(BrinkCatalogStore.browseKeys(context, id), System.currentTimeMillis()))
            }
        }
        val manager = WorkManager.getInstance(context)
        if (ids.isEmpty()) manager.cancelUniqueWork(WORK)
        else manager.enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<BrinkShowUpdatesWorker>(1, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).setRequiresBatteryNotLow(true).build()).build())
    }
    private fun notificationsAllowed(context: Context): Boolean {
        if (context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return false
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, context.getString(R.string.brink_ui2_new_episodes_channel), NotificationManager.IMPORTANCE_DEFAULT))
        return NotificationManagerCompat.from(context).areNotificationsEnabled() && manager.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE
    }
    suspend fun run(context: Context): ListenableWorker.Result = withContext(Dispatchers.IO) {
        if (!notificationsAllowed(context)) return@withContext ListenableWorker.Result.success()
        val epoch = BrinkStorage.restoreEpoch()
        val task = currentCoroutineContext()
        val selected = BrinkPersistenceExecutor.submit {
            if (BrinkStorage.restoring) emptyList() else {
                val ids = active(context)
                val cursor = ledgers(context).getInt("cursor", 0)
                val batch = BrinkShowReleasePolicy.batch(ids, cursor)
                check(ledgers(context).edit().putInt("cursor", if (ids.isEmpty()) 0 else (cursor.mod(ids.size) + batch.size) % ids.size).commit())
                batch
            }
        }.get()
        val repository = BrinkRepository(context)
        val progress = BrinkRefreshNotifications.begin(context, selected.size, BrinkLibrarySettingsStore(context).snapshot().notifyRefresh)
        try { for (id in selected) {
            ensureActive()
            if (!notificationsAllowed(context)) break
            try {
                BrinkPersistenceExecutor.submit {
                    if (epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring || id !in active(context) || !BrinkCatalogStore.containsShow(context, id)) null
                    else BrinkCatalogStore.header(context, id)
                }.get() ?: continue
                val fetched = repository.refreshSavedShow(id)
                ensureActive()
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
                }.get() ?: continue
                BrinkPersistenceExecutor.submit {
                    task.ensureActive()
                    if (epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring && id in active(context) && notificationsAllowed(context) && release.second.isNotEmpty()) {
                        val intent = BrinkEpisodeLaunchIntents.pendingIntent(context, release.second.first().id)
                        val text = if (release.second.size == 1) release.second.first().title else context.resources.getQuantityString(
                            R.plurals.brink_ui2_new_episodes_notification, release.second.size, release.second.size, release.second.first().title)
                        val tag = BrinkEpisodeLaunchIntents.notificationTag(id)
                        val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_brink)
                            .setContentTitle(release.first).setContentText(text).setStyle(NotificationCompat.BigTextStyle().bigText(text))
                            .setContentIntent(intent).setAutoCancel(true)
                        BrinkEpisodeNotificationActions.add(builder, context, BrinkPlaybackSettingsStore(context).snapshot().newEpisodeActions,
                            release.second.first(), tag)
                        context.getSystemService(NotificationManager::class.java).notify(tag, 0, builder.build())
                    }
                }.get()
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { /* One unavailable publisher must not starve the next opted-in show. */ }
            finally { progress?.advance() }
        } } finally { progress?.close() }
        ListenableWorker.Result.success()
    }
}

class BrinkShowUpdatesWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result =
        if (!BrinkRefreshPolicy.backgroundAllowed(applicationContext)) Result.success() else BrinkShowUpdates.run(applicationContext)
}
