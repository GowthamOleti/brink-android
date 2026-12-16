package club.cred.brink

import androidx.core.net.toUri

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionToken
import java.security.MessageDigest

/** New-episode notification buttons. Explicit immutable broadcasts to a non-exported receiver. */
internal object BrinkEpisodeNotificationActions {
    private const val ACTION = "club.cred.brink.NEW_EPISODE_ACTION"
    private const val EPISODE = "club.cred.brink.releaseEpisode"
    private fun digest(value: String) = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it.toInt() and 255) }
    internal fun available(actions: List<BrinkNewEpisodeAction>, episode: Episode): List<BrinkNewEpisodeAction> =
        actions.filter { it != BrinkNewEpisodeAction.Download ||
            episode.audio.startsWith("https://", ignoreCase = true) && BrinkPublisherVideo.canDownload(episode) }
            .take(BrinkNewEpisodeAction.MAX)

    fun add(builder: NotificationCompat.Builder, context: Context, actions: List<BrinkNewEpisodeAction>, episode: Episode, tag: String) {
        val episodeId = episode.id
        if (!BrinkEpisodeLaunchIntents.validId(episodeId)) return
        val episodeKey = digest(episodeId)
        builder.addExtras(android.os.Bundle().apply { putString(EPISODE, episodeKey) })
        available(actions, episode).forEach { action ->
            val intent = Intent(context, BrinkEpisodeNotificationActionReceiver::class.java).setAction(ACTION)
                // Distinct data keeps each episode/action PendingIntent separate; it carries no raw ID.
                .setData("brink-notification://action/${action.name}/$episodeKey".toUri())
                .putExtra("action", action.name).putExtra("id", episodeId).putExtra("tag", tag)
            val pending = PendingIntent.getBroadcast(context, 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            builder.addAction(NotificationCompat.Action.Builder(null, brinkUiLabel(context, action.label), pending).build())
        }
    }
    data class Request(val action: BrinkNewEpisodeAction, val episodeId: String, val tag: String)
    fun dismiss(context: Context, request: Request) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val notice = manager.activeNotifications.firstOrNull { it.tag == request.tag && it.id == 0 } ?: return
        val latest = notice.notification.extras.getString(EPISODE)
        if (latest == null || latest == digest(request.episodeId)) manager.cancel(request.tag, 0)
    }
    fun parse(intent: Intent): Request? = runCatching {
        if (intent.action != ACTION) return null
        val action = BrinkNewEpisodeAction.valueOf(intent.getStringExtra("action") ?: return null)
        val id = intent.getStringExtra("id")?.takeIf(BrinkEpisodeLaunchIntents::validId) ?: return null
        val tag = intent.getStringExtra("tag")?.takeIf { it.startsWith("brink-show-release:") && it.length <= 200 } ?: return null
        Request(action, id, tag)
    }.getOrNull()
}

class BrinkEpisodeNotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val request = BrinkEpisodeNotificationActions.parse(intent) ?: return
        val app = context.applicationContext
        if (BrinkStorage.restoring) return
        fun dismiss() = BrinkEpisodeNotificationActions.dismiss(app, request)
        val epoch = BrinkStorage.restoreEpoch()
        val pending = goAsync()
        if (request.action == BrinkNewEpisodeAction.Download) {
            BrinkPersistenceExecutor.mutate(app, epoch) {
                val episode = BrinkCatalogStore.preview(app, request.episodeId) ?: return@mutate false
                if (BrinkEpisodeNotificationActions.available(listOf(request.action), episode).isEmpty()) return@mutate false
                BrinkArchiveStore(app).unarchive(listOf(request.episodeId)); BrinkDownloads(app).request(episode); true
            }.whenComplete { accepted, failure ->
                try { if (accepted == true && failure == null) dismiss() }
                finally { pending.finish() }
            }
            return
        }
        val command = when (request.action) {
            BrinkNewEpisodeAction.Play -> BrinkEpisodeCommand.Play
            BrinkNewEpisodeAction.PlayNext -> BrinkEpisodeCommand.PlayNext
            BrinkNewEpisodeAction.PlayLast -> BrinkEpisodeCommand.PlayLast
            else -> BrinkEpisodeCommand.Archive
        }
        val main = Handler(Looper.getMainLooper())
        val future = try {
            MediaController.Builder(app, SessionToken(app, ComponentName(app, BrinkPlaybackService::class.java))).buildAsync()
        } catch (_: Exception) { pending.finish(); return }
        var finished = false
        var timeout: Runnable? = null
        var sent: com.google.common.util.concurrent.ListenableFuture<SessionResult>? = null
        fun finish() {
            if (finished) return
            finished = true
            timeout?.let(main::removeCallbacks)
            sent?.cancel(false)
            try { MediaController.releaseFuture(future) } finally { pending.finish() }
        }
        timeout = Runnable { finish() }.also { main.postDelayed(it, 8_000) }
        future.addListener({
            if (finished) return@addListener
            try {
                val controller = future.get()
                val commandResult = controller.sendCustomCommand(BrinkEpisodeCommands.command, BrinkEpisodeCommands.args(command, request.episodeId, epoch))
                sent = commandResult
                commandResult.addListener({
                    if (!finished) try {
                        val reply = runCatching { commandResult.get() }.getOrNull()
                        if (reply?.resultCode == SessionResult.RESULT_SUCCESS) dismiss()
                        else android.widget.Toast.makeText(app, reply?.extras?.getString("message")
                            ?: app.getString(R.string.brink_ui2_notification_action_failed), android.widget.Toast.LENGTH_SHORT).show()
                    } finally { finish() }
                }, ContextCompat.getMainExecutor(app))
            } catch (_: Exception) { finish() }
        }, ContextCompat.getMainExecutor(app))
    }
}

/** Headphone bookmarks: a quiet confirmation with Open bookmarks and Delete (Pocket Casts bookmark deep links). */
internal object BrinkBookmarkNotifications {
    const val CHANNEL = "brink-bookmarks"
    private const val ACTION_DELETE = "club.cred.brink.BOOKMARK_DELETE"
    private const val TAG = "brink-bookmark"
    fun show(context: Context, bookmark: Bookmark, episodeTitle: String?) {
        val app = context.applicationContext
        if (!BrinkLocalNotifications.allowed(app)) return
        val manager = app.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(android.app.NotificationChannel(CHANNEL, app.getString(R.string.brink_ui_bookmarks_96316f), NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(app, 0x4253, BrinkLauncherShortcuts.intent(app, BrinkShortcutTarget.Bookmarks),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val delete = PendingIntent.getBroadcast(app, 0x4254, Intent(app, BrinkBookmarkActionReceiver::class.java).setAction(ACTION_DELETE)
            .setData("brink-bookmark://delete/${bookmark.positionMs}".toUri()).putExtra("id", bookmark.episodeId).putExtra("position", bookmark.positionMs),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_stat_brink)
            .setContentTitle(app.getString(R.string.brink_ui2_bookmark_added_at, BrinkShareLinks.clock(bookmark.positionMs))).setContentText(episodeTitle.orEmpty())
            .setContentIntent(open).setAutoCancel(true).setTimeoutAfter(60_000)
            .addAction(NotificationCompat.Action.Builder(null, app.getString(R.string.brink_ui2_add_a_note), open).build())
            .addAction(NotificationCompat.Action.Builder(null, app.getString(R.string.brink_ui_delete_e2d0a5), delete).build()).build()
        manager.notify(TAG, 0, notification)
    }
    fun parseDelete(intent: Intent): Bookmark? = runCatching {
        if (intent.action != ACTION_DELETE) return null
        val id = intent.getStringExtra("id")?.takeIf(BrinkEpisodeLaunchIntents::validId) ?: return null
        val position = intent.getLongExtra("position", -1).takeIf { it >= 0 } ?: return null
        Bookmark(id, position)
    }.getOrNull()
    fun dismiss(context: Context) = context.getSystemService(NotificationManager::class.java).cancel(TAG, 0)
}

class BrinkBookmarkActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val target = BrinkBookmarkNotifications.parseDelete(intent) ?: return
        val app = context.applicationContext
        BrinkBookmarkNotifications.dismiss(app)
        if (BrinkStorage.restoring) return
        val pending = goAsync()
        BrinkPersistenceExecutor.mutate(app, BrinkStorage.restoreEpoch()) {
            val store = BrinkBookmarksStore(app)
            store.snapshot().firstOrNull { it.episodeId == target.episodeId && it.positionMs == target.positionMs }?.let(store::remove)
        }.whenComplete { _, _ -> pending.finish() }
    }
}
