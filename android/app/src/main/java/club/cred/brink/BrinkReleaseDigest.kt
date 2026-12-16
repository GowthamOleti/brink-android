package club.cred.brink

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.SharedPreferences
import androidx.core.app.NotificationCompat
import androidx.work.*
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

/**
 * iPhone Daily Release Digest: at 9 AM, one notification says how many followed shows are expected to
 * release that day. It reads only the small per-show release previews the Inbox schedule uses, once a day.
 */
internal object BrinkReleaseDigest {
    private const val WORK = "brink-release-digest"
    const val CHANNEL = "brink-release-digest"
    private const val NOTIFICATION_ID = 19_002
    const val HOUR = 9
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var restoreListener: (() -> Unit)? = null

    fun nextDelay(now: Long, zone: ZoneId): Long = BrinkReminders.nextDelay(now, BrinkReminderSettings(true, HOUR, 0), zone)

    /** Shows counted once, whether they already released today or are still expected. */
    fun count(schedule: BrinkReleaseSchedule): Int = (schedule.releasedToday + schedule.expectedToday).map { it.showId }.toSet().size

    private fun wanted(context: Context): Boolean = BrinkPlaybackSettingsStore(context).snapshot().let { it.releaseAlerts && it.releaseDigest }

    fun install(context: Context) {
        val app = context.applicationContext
        if (listener == null) {
            listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == "releaseDigest" || key == "releaseAlerts") BrinkPersistenceExecutor.submit { reconcile(app) }
            }.also { BrinkStorage.preferences(app, "brink-native").registerOnSharedPreferenceChangeListener(it) }
            restoreListener = { BrinkPersistenceExecutor.submit { reconcile(app) }; Unit }.also { BrinkShowPreferencesEvents.addRestoreListener(it) }
        }
        reconcile(app)
    }

    fun reconcile(context: Context) {
        if (BrinkStorage.restoring) return
        val work = WorkManager.getInstance(context)
        if (!wanted(context) || context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_AUTOMOTIVE)) {
            work.cancelUniqueWork(WORK); return
        }
        // KEEP: a pending 9 AM job stays put when unrelated settings are saved.
        work.enqueueUniqueWork(WORK, ExistingWorkPolicy.KEEP, request())
    }

    private fun request() = OneTimeWorkRequestBuilder<BrinkReleaseDigestWorker>()
        .setInitialDelay(nextDelay(System.currentTimeMillis(), ZoneId.systemDefault()), TimeUnit.MILLISECONDS).build()

    @SuppressLint("MissingPermission", "NotificationPermission") // allowed() rechecks permission and excludes Automotive.
    fun deliver(context: Context) {
        if (BrinkStorage.restoring || !wanted(context)) return
        if (BrinkLocalNotifications.allowed(context)) {
            val epoch = BrinkStorage.restoreEpoch()
            val check = { check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch()) { "Library changed" } }
            val followed = BrinkStorage.preferences(context, "brink-native").getStringSet("followed", emptySet()).orEmpty().toSet()
            val shows = BrinkCatalogStore.headers(context).orEmpty().filter { it.id in followed }
            val now = Instant.now()
            val zone = ZoneId.systemDefault()
            val since = now.atZone(zone).toLocalDate().minusDays(BrinkExpectedReleasePolicy.HISTORY_DAYS)
                .atStartOfDay(zone).toInstant().toEpochMilli()
            val schedule = BrinkExpectedReleasePolicy.schedule(shows, followed, now, zone, episodesForShow = { show ->
                BrinkCatalogStore.releasePreviews(context, show.id, since, now.toEpochMilli(), zone, BrinkExpectedReleasePolicy.SAMPLE_SIZE, check)
            }, checkActive = check)
            val count = count(schedule)
            if (count > 0) {
                val localized = BrinkAppLanguages.wrap(context)
                val manager = context.getSystemService(NotificationManager::class.java)
                manager.createNotificationChannel(NotificationChannel(CHANNEL,
                    localized.getString(R.string.brink_p15_au_digest_channel), NotificationManager.IMPORTANCE_DEFAULT))
                val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
                val text = localized.resources.getQuantityString(R.plurals.brink_p15_au_digest_body, count, count)
                manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_brink)
                    .setContentTitle(localized.getString(R.string.brink_p15_au_digest_title)).setContentText(text)
                    .apply { if (launch != null) setContentIntent(PendingIntent.getActivity(context, NOTIFICATION_ID, launch,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)) }
                    .setAutoCancel(true).build())
            }
        }
        // Append after this running job; REPLACE would cancel its own worker before completion.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request())
    }
}

class BrinkReleaseDigestWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            // Catalog reads run here on IO, as the Inbox schedule does, so playback writes never wait on them.
            BrinkReleaseDigest.deliver(applicationContext)
            Result.success()
        } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (_: Exception) { Result.retry() }
    }
}
