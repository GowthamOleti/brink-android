package club.cred.brink

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.*
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

internal object BrinkLocalNotifications {
    fun allowed(context: Context): Boolean = !context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE) &&
        (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
        NotificationManagerCompat.from(context).areNotificationsEnabled()
}

/** Optional, silent progress notifications; ordinary background jobs do not become foreground services. */
internal object BrinkRefreshNotifications {
    private val sequence = AtomicInteger(20_000)
    const val CHANNEL = "brink-refresh"
    class Progress internal constructor(private val context: Context, private val id: Int, private val total: Int) : AutoCloseable {
        private var done = -1
        @SuppressLint("MissingPermission", "NotificationPermission") // allowed() checks permission and excludes Automotive, whose manifest omits this permission.
        fun advance() {
            if (!BrinkLocalNotifications.allowed(context)) return
            done = (done + 1).coerceAtMost(total)
            val builder = NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_brink)
                .setContentTitle(context.getString(R.string.brink_notification_refreshing))
                .setContentText(context.getString(R.string.brink_notification_refresh_progress, done, total))
                .setProgress(total, done, false).setSilent(true).setOnlyAlertOnce(true).setTimeoutAfter(15 * 60_000L)
                .setContentIntent(android.app.PendingIntent.getActivity(context, 19_002, Intent(context, MainActivity::class.java), android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE))
            context.getSystemService(NotificationManager::class.java).notify(id, builder.build())
        }
        override fun close() { context.getSystemService(NotificationManager::class.java).cancel(id) }
    }
    fun begin(context: Context, total: Int, enabled: Boolean): Progress? {
        if (!enabled || total <= 0 || !BrinkLocalNotifications.allowed(context)) return null
        val localized = BrinkAppLanguages.wrap(context.applicationContext)
        localized.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, localized.getString(R.string.brink_notification_refresh_channel), NotificationManager.IMPORTANCE_LOW))
        return Progress(localized, sequence.incrementAndGet(), total).also { it.advance() }
    }
}

internal object BrinkReminders {
    private const val WORK = "brink-listening-reminder"
    const val CHANNEL = "brink-listening-reminders"
    private var listener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var restoreListener: (() -> Unit)? = null
    fun nextDelay(now: Long, settings: BrinkReminderSettings, zone: ZoneId): Long {
        settings.validated()
        val current = Instant.ofEpochMilli(now).atZone(zone)
        var target = current.toLocalDate().atTime(settings.hour, settings.minute).atZone(zone)
        if (!target.isAfter(current)) target = current.toLocalDate().plusDays(1).atTime(settings.hour, settings.minute).atZone(zone)
        return (target.toInstant().toEpochMilli() - now).coerceAtLeast(1)
    }
    fun install(context: Context) {
        val app = context.applicationContext
        if (listener == null) {
            listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key == BrinkLibrarySettingsStore.KEY) BrinkPersistenceExecutor.submit { reconcile(app) }
            }.also { BrinkStorage.preferences(app, "brink-native").registerOnSharedPreferenceChangeListener(it) }
            restoreListener = { BrinkPersistenceExecutor.submit { reconcile(app) }; Unit }.also { BrinkShowPreferencesEvents.addRestoreListener(it) }
        }
        reconcile(app)
    }
    fun reconcile(context: Context) {
        if (BrinkStorage.restoring) return
        val settings = BrinkLibrarySettingsStore(context).snapshot().reminder
        val work = WorkManager.getInstance(context)
        if (!settings.enabled || context.packageManager.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) {
            work.cancelUniqueWork(WORK); return
        }
        work.enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request(settings))
    }
    private fun request(settings: BrinkReminderSettings) = OneTimeWorkRequestBuilder<BrinkListeningReminderWorker>()
        .setInitialDelay(nextDelay(System.currentTimeMillis(), settings, ZoneId.systemDefault()), TimeUnit.MILLISECONDS)
        .setInputData(workDataOf("hour" to settings.hour, "minute" to settings.minute)).build()

    @SuppressLint("MissingPermission", "NotificationPermission") // allowed() rechecks permission and excludes Automotive, whose manifest omits it.
    fun deliver(context: Context, expectedHour: Int, expectedMinute: Int) {
        if (BrinkStorage.restoring) return
        val settings = BrinkLibrarySettingsStore(context).snapshot().reminder
        if (!settings.enabled || settings.hour != expectedHour || settings.minute != expectedMinute) return
        if (BrinkLocalNotifications.allowed(context)) {
            val localized = BrinkAppLanguages.wrap(context)
            val manager = context.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(CHANNEL,
                localized.getString(R.string.brink_notification_reminder_channel), NotificationManager.IMPORTANCE_DEFAULT))
            manager.notify(19_001, NotificationCompat.Builder(context, CHANNEL).setSmallIcon(R.drawable.ic_stat_brink)
                .setContentTitle(localized.getString(R.string.brink_notification_reminder_title))
                .setContentText(localized.getString(R.string.brink_notification_reminder_body))
                .setContentIntent(android.app.PendingIntent.getActivity(context, 19_001, BrinkLauncherShortcuts.intent(context, BrinkShortcutTarget.UpNext), android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE)).setAutoCancel(true).build())
        }
        // Append after this running job; REPLACE would cancel its own worker before completion.
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.APPEND_OR_REPLACE, request(settings))
    }
}

class BrinkListeningReminderWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try {
            BrinkPersistenceExecutor.submit { BrinkReminders.deliver(applicationContext, inputData.getInt("hour", -1), inputData.getInt("minute", -1)) }.get()
            Result.success()
        } catch (cancelled: java.util.concurrent.CancellationException) { throw cancelled }
        catch (_: Exception) { Result.retry() }
    }
}

class BrinkReminderClockReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIMEZONE_OFFSET_CHANGED -> Unit
            else -> return
        }
        val pending = goAsync()
        BrinkPersistenceExecutor.submit { BrinkReminders.reconcile(context.applicationContext) }.whenComplete { _, _ -> pending.finish() }
    }
}
