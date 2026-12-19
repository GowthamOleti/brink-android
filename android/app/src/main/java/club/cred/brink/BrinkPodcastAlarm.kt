// SPDX-License-Identifier: GPL-3.0-only
// Adapted from Podcini.A TimerHandler.kt, 2026-12-17. See assets/licenses/podcast-tools/NOTICE.txt.
package club.cred.brink

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.*
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import java.time.ZonedDateTime
import org.json.JSONObject

internal data class BrinkAlarm(val episode: String, val title: String, val at: Long) {
    data class Conflict(val owner: String, val name: String, val requested: BrinkAlarm)

    companion object {
        fun next(now: ZonedDateTime, hour: Int, minute: Int): Long {
            val today = now.toLocalDate().atTime(hour, minute)
            val time = today.atZone(now.zone)
            return (if (time.isAfter(now)) time else today.plusDays(1).atZone(now.zone)).toInstant().toEpochMilli()
        }

        private fun prefs(app: Context) = app.getSharedPreferences("podcast-alarm", Context.MODE_PRIVATE)
        private const val PREFIX = "show:"
        // Existing episode alarms still have the original pending intent and no show key.
        fun read(app: Context, show: String = ""): BrinkAlarm? {
            val p = prefs(app)
            if (show.isEmpty()) return BrinkAlarm(p.getString("id", null) ?: return null,
                p.getString("title", "").orEmpty(), p.getLong("at", 0))
            val row = JSONObject(p.getString(PREFIX + show, null) ?: return null)
            return BrinkAlarm(row.getString("id"), row.getString("title"), row.getLong("at"))
        }

        private fun legacyFor(app: Context, show: String): BrinkAlarm? =
            read(app)?.takeIf { BrinkCatalogStore.preview(app, it.episode)?.showId == show }

        @Synchronized fun forShow(app: Context, show: String): BrinkAlarm? =
            read(app, show) ?: legacyFor(app, show)

        fun allowed(app: Context) = Build.VERSION.SDK_INT < 31 || app.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
        private fun intent(app: Context, at: Long, show: String): PendingIntent {
            val uri = if (show.isEmpty()) Uri.parse("brink-alarm://episode/$at")
                else Uri.parse("brink-alarm://show").buildUpon().appendPath(show).appendPath(at.toString()).build()
            return PendingIntent.getBroadcast(app, 0, Intent(app, BrinkPodcastAlarmReceiver::class.java)
                .setAction("club.cred.brink.ALARM").setData(uri), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }

        private fun schedule(app: Context, show: String, alarm: BrinkAlarm) {
            check(allowed(app) && alarm.at > System.currentTimeMillis())
            app.getSystemService(AlarmManager::class.java).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP,
                alarm.at, intent(app, alarm.at, show))
        }

        /** Check and save under the same lock. Only an explicitly confirmed clash may be scheduled. */
        @Synchronized fun saveForShow(app: Context, show: String, alarm: BrinkAlarm?, confirmed: Conflict? = null): Conflict? {
            require(show.isNotEmpty())
            if (alarm != null) {
                val now = System.currentTimeMillis()
                fun overlaps(other: BrinkAlarm) = other.at > now && other.at / 60_000 == alarm.at / 60_000
                val legacy = read(app)?.takeIf(::overlaps)
                val preview = legacy?.let { BrinkCatalogStore.preview(app, it.episode) }
                val clash = if (legacy != null && preview?.showId != show) {
                    Conflict(preview?.showId.orEmpty(), preview?.showTitle?.takeIf { it.isNotBlank() } ?: legacy.title, alarm)
                } else prefs(app).all.keys.asSequence().filter { it.startsWith(PREFIX) && it != PREFIX + show }
                    .map { it.removePrefix(PREFIX) }.firstNotNullOfOrNull { id ->
                        val other = read(app, id)?.takeIf(::overlaps) ?: return@firstNotNullOfOrNull null
                        val name = BrinkStorage.transaction(app) {
                            if (BrinkCatalogStore.containsShow(app, id)) BrinkCatalogStore.header(app, id).optString("title") else ""
                        }
                        Conflict(id, name.ifBlank { other.title }, alarm)
                    }
                if (clash != null && clash != confirmed) return clash
            }
            replace(app, alarm, show)
            return null
        }

        @Synchronized fun replace(app: Context, alarm: BrinkAlarm?, show: String = "") {
            val old = read(app, show)
            val legacy = if (show.isNotEmpty() && old == null) legacyFor(app, show) else null
            val manager = app.getSystemService(AlarmManager::class.java)
            if (alarm != null) schedule(app, show, alarm)
            val edit = prefs(app).edit()
            if (show.isEmpty() || legacy != null) edit.remove("id").remove("title").remove("at")
            if (show.isEmpty()) {
                if (alarm != null) edit.putString("id", alarm.episode).putString("title", alarm.title.take(180)).putLong("at", alarm.at)
            } else if (alarm == null) edit.remove(PREFIX + show)
            else edit.putString(PREFIX + show, JSONObject().put("id", alarm.episode)
                .put("title", alarm.title.take(180)).put("at", alarm.at).toString())
            check(edit.commit())
            if (old != null && old.at != alarm?.at) manager.cancel(intent(app, old.at, show))
            if (legacy != null) manager.cancel(intent(app, legacy.at, ""))
        }

        @Synchronized fun claim(app: Context, at: Long?, now: Long, show: String = ""): BrinkAlarm? {
            if (at == null) {
                val keys = prefs(app).all.keys.filter { it.startsWith(PREFIX) }.map { it.removePrefix(PREFIX) }
                for (id in keys + "") {
                    val saved = read(app, id) ?: continue
                    if (saved.at <= now) replace(app, null, id)
                    else if (allowed(app)) schedule(app, id, saved)
                }
                return null
            }
            val saved = read(app, show) ?: return null
            if (saved.at != at || now < at) return null
            replace(app, null, show)
            return saved.takeIf { now - at < 10 * 60_000L }
        }

        // A blank episode id is the explicit "latest" choice. Resolve it only when the alarm fires.
        fun resolve(app: Context, show: String, alarm: BrinkAlarm, now: Long): BrinkAlarm? {
            if (show.isEmpty()) return alarm
            val target = if (alarm.episode.isEmpty()) {
                BrinkCatalogStore.latestEligiblePreview(app, show, now, {}) { true }
                    ?: BrinkCatalogStore.showPreviewPage(app, show, 0, 1).episodes.firstOrNull()?.takeIf { it.publishedAt <= now }
            } else BrinkCatalogStore.preview(app, alarm.episode)
            if (target == null || target.showId != show || BrinkYouTubeFeedUrl.isWatch(target)) return null
            return alarm.copy(episode = target.id, title = target.title)
        }
    }
}

class BrinkPodcastAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        val app = context.applicationContext
        val main = Handler(Looper.getMainLooper())
        val executor = ContextCompat.getMainExecutor(app)
        val at = intent.data?.lastPathSegment?.toLongOrNull()
        val show = intent.data?.takeIf { it.host == "show" }?.pathSegments?.firstOrNull().orEmpty()
        val epoch = BrinkStorage.restoreEpoch()
        var finished = false
        var release: (() -> Unit)? = null
        fun finish() {
            if (finished) return
            finished = true
            try { release?.invoke() } finally { pending.finish() }
        }
        main.postDelayed({ finish() }, 8500)
        BrinkPersistenceExecutor.submit {
            val now = System.currentTimeMillis()
            BrinkAlarm.claim(app, at, now, show)?.let { BrinkAlarm.resolve(app, show, it, now) }
        }.whenComplete { alarm, _ ->
            main.post {
                if (finished || alarm == null || BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) {
                    finish()
                    return@post
                }
                try {
                    val future = MediaController.Builder(app, SessionToken(app, ComponentName(app, BrinkPlaybackService::class.java))).buildAsync()
                    release = { MediaController.releaseFuture(future) }
                    future.addListener({
                        if (!finished) try {
                            val result = future.get().sendCustomCommand(BrinkEpisodeCommands.command,
                                BrinkEpisodeCommands.args(BrinkEpisodeCommand.Play, alarm.episode, epoch))
                            result.addListener({ finish() }, executor)
                        } catch (_: Exception) { finish() }
                    }, executor)
                } catch (_: Exception) { finish() }
            }
        }
    }
}
