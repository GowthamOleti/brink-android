package club.cred.brink

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import org.json.JSONObject

data class BrinkBroadcast(val key: String, val title: String, val url: String, val start: Long, val end: Long) {
    fun active(now: Long) = start <= now && (end <= 0 || now < end)
}

internal object BrinkLiveAlerts {
    const val OPEN = "club.cred.brink.OPEN_LIVE"
    private fun prefs(context: Context) = context.getSharedPreferences("brink-live-alerts", Context.MODE_PRIVATE)

    @Synchronized fun refresh(app: Context, show: Show) {
        val store = prefs(app)
        val key = BrinkFeedParser.stableId(show.id)
        if (show.liveBroadcasts.isEmpty() && !store.contains(key)) return
        val now = System.currentTimeMillis()
        val item = show.liveBroadcasts.firstOrNull { it.active(now) }
        val manager = app.getSystemService(NotificationManager::class.java)
        if (item == null || !BrinkPlaybackSettingsStore(app).snapshot().liveAlerts || show.id !in BrinkShowUpdates.alertingShows(app)) {
            store.edit().remove(key).apply()
            manager.cancel("live:$key", 0)
            return
        }
        val old = store.getString(key, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val sent = old?.optString("id") == item.key && old.optBoolean("sent")
        val post = !sent && BrinkShowUpdates.alertsAllowed(app)
        val expires = minOf(item.end.takeIf { it > 0 } ?: Long.MAX_VALUE, now + 6 * 3600_000L)
        val row = JSONObject().put("id", item.key).put("show", show.id).put("title", show.title.take(120) + " · " + item.title)
            .put("url", item.url).put("expires", expires).put("sent", sent || post)
        if (post) {
            val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java).setAction(OPEN)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val alert = NotificationCompat.Builder(app, BrinkShowUpdates.CHANNEL_ID).setSmallIcon(R.drawable.ic_stat_brink)
                .setContentTitle(app.getString(R.string.brink_live_now, show.title)).setContentText(item.title)
                .setTimeoutAfter(expires - now).setAutoCancel(true).setContentIntent(open).build()
            manager.notify("live:$key", 0, alert)
        }
        val edit = store.edit()
        store.all.forEach { (k,v) -> if (v is String && runCatching { JSONObject(v).optLong("expires") }.getOrDefault(0L) <= now) edit.remove(k) }
        edit.putString(key, row.toString()).apply()
    }

    fun streams(context: Context, followed: Set<String>, now: Long): List<RadioStation> =
        prefs(context).all.values.asSequence().filterIsInstance<String>().mapNotNull {
            val row = runCatching { JSONObject(it) }.getOrNull() ?: return@mapNotNull null
            if (row.optString("show") !in followed || row.optLong("expires") <= now || !BrinkStreams.valid(row.optString("url"))) null
            else RadioStation(row.getString("id"), row.getString("title"), row.getString("url"), "")
        }.take(24).toList()
}
