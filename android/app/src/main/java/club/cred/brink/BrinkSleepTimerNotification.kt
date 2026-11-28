package club.cred.brink

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.os.Build
import android.os.SystemClock
import androidx.annotation.RequiresApi

/** System UI owns the countdown rendering. Brink only posts when a deadline changes. */
internal class BrinkSleepTimerNotification(private val context: Context) {
    private var postedGeneration: String? = null

    fun update(timer: BrinkSleepTimerState, elapsedDeadline: Long) {
        if (Build.VERSION.SDK_INT < 37) return
        val remaining = elapsedDeadline - SystemClock.elapsedRealtime()
        if (timer.mode != BrinkSleepMode.Time || remaining <= 0 || !BrinkLocalNotifications.allowed(context)) {
            cancel()
            return
        }
        if (postedGeneration == timer.generation) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            post(manager, elapsedDeadline, remaining)
            postedGeneration = timer.generation
        } catch (_: SecurityException) {
            // Notification settings can change between the permission check and the post.
        }
    }

    fun cancel() {
        if (postedGeneration == null) return
        context.getSystemService(NotificationManager::class.java)?.cancel(CHANNEL, 0)
        postedGeneration = null
    }

    @RequiresApi(37)
    @SuppressLint("MissingPermission", "NotificationPermission") // update checks notification permission and device eligibility.
    private fun post(manager: NotificationManager, elapsedDeadline: Long, remaining: Long) {
        val title = context.getString(R.string.brink_sleep_timer_notification)
        manager.createNotificationChannel(NotificationChannel(CHANNEL, title, NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(context, 0,
            BrinkLauncherShortcuts.intent(context, BrinkShortcutTarget.Player),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val countdown = Notification.Metric.TimeDifference.forTimer(elapsedDeadline, Notification.Metric.TimeDifference.FORMAT_CHRONOMETER)
        val metric = Notification.Metric(countdown, context.getString(R.string.brink_sleep_timer_remaining))
        manager.notify(CHANNEL, 0, Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_brink)
            .setContentTitle(title)
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setStyle(Notification.MetricStyle().addMetric(metric).setCriticalMetric(0))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setTimeoutAfter(remaining)
            .setRequestPromotedOngoing(manager.canPostPromotedNotifications())
            .build())
    }

    private companion object { const val CHANNEL = "brink-sleep-timer" }
}
