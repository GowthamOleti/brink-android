package club.cred.brink

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import androidx.core.app.NotificationCompat

/** Route a background playback request to the existing foreground episode screen. */
internal object BrinkPlaybackPrompt {
    private const val CHANNEL = "brink-playback-requests"

    @SuppressLint("MissingPermission", "NotificationPermission") // allowed() checks the active variant's permission before posting.
    fun post(context: Context, episodeId: String, title: CharSequence?): Boolean {
        if (!BrinkLocalNotifications.allowed(context) || !BrinkEpisodeLaunchIntents.validId(episodeId)) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return try {
            manager.createNotificationChannel(NotificationChannel(CHANNEL,
                context.getString(R.string.brink_assistant_playback_channel), NotificationManager.IMPORTANCE_DEFAULT))
            if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
            val open = PendingIntent.getActivity(context, 0, BrinkEpisodeLaunchIntents.intent(context, episodeId),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            manager.notify(CHANNEL, 0, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_brink)
                .setContentTitle(context.getString(R.string.brink_assistant_playback_title))
                .setContentText(title)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(60_000).build())
            true
        } catch (_: SecurityException) {
            false
        }
    }
}
