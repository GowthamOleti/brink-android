package club.cred.brink

import android.app.Activity
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

class BrinkInboxWidgetProvider : BrinkHomeWidgetProvider()
class BrinkUpNextWidgetProvider : BrinkHomeWidgetProvider()

open class BrinkHomeWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = render(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = render(context)
    private fun render(context: Context) {
        val wake = goAsync()
        BrinkHomeWidgets.refresh(context) { wake.finish() }
    }
}

/** An immutable launcher grant reaches this private activity before playback reaches the public entry point. */
class BrinkHomeWidgetPlayActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val id = intent.getStringExtra(ID)?.takeIf(BrinkEpisodeLaunchIntents::validId)
        if (id != null) {
            val token = UUID.randomUUID().toString()
            grant.set(Grant(token, id, SystemClock.elapsedRealtime() + 15_000))
            startActivity(BrinkLauncherShortcuts.intent(this, BrinkShortcutTarget.Inbox).putExtra(TOKEN, token))
        }
        finish()
    }

    companion object {
        private const val ID = "brink.widget.play.id"
        private const val TOKEN = "brink.widget.play.grant"
        private data class Grant(val token: String, val id: String, val expiry: Long)
        private val grant = AtomicReference<Grant?>()
        internal fun consume(intent: Intent): BrinkShortcutRequest? {
            val token = runCatching { intent.getStringExtra(TOKEN) }.getOrNull() ?: return null
            val current = grant.get() ?: return null
            if (current.token != token || current.expiry < SystemClock.elapsedRealtime() ||
                !grant.compareAndSet(current, null)) return null
            return BrinkShortcutRequest(token, BrinkShortcutTarget.WidgetPlay(current.id))
        }
        internal fun pending(context: Context, id: String): PendingIntent = PendingIntent.getActivity(
            context, 0, Intent(context, BrinkHomeWidgetPlayActivity::class.java)
                .setData(Uri.Builder().scheme("brink-widget").authority("play").appendPath(BrinkEpisodeLaunchIntents.notificationTag(id)).build())
                .putExtra(ID, id), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

internal object BrinkHomeWidgets {
    private data class Target(val provider: Class<*>, val inbox: Boolean)
    private val targets = listOf(Target(BrinkInboxWidgetProvider::class.java, true), Target(BrinkUpNextWidgetProvider::class.java, false))
    private val rowIds = intArrayOf(R.id.brink_home_widget_row_one, R.id.brink_home_widget_row_two)
    private const val MAX_ROWS = 3
    internal fun visibleRows(minHeight: Int, fontScale: Float): Int = when {
        minHeight >= (168 * maxOf(fontScale, 1f)).toInt() -> 3
        minHeight >= (132 * maxOf(fontScale, 1f)).toInt() -> 2
        else -> 1
    }

    fun refresh(context: Context, finished: () -> Unit = {}) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app)
        val installed = targets.mapNotNull { target ->
            val ids = manager.getAppWidgetIds(ComponentName(app, target.provider))
            ids.takeIf { it.isNotEmpty() }?.let { target to it }
        }
        if (installed.isEmpty()) { finished(); return }
        BrinkPersistenceExecutor.submit {
            try {
                if (BrinkStorage.restoring) return@submit
                val saved = BrinkPlaybackStore(app).existingSnapshot() ?: PlaybackSnapshot()
                installed.forEach { (target, ids) ->
                    val rows = if (target.inbox) inbox(app, saved) else
                        saved.queue.asSequence().take(MAX_ROWS).mapNotNull { BrinkCatalogStore.preview(app, it) }.toList()
                    ids.forEach { id ->
                        val options = manager.getAppWidgetOptions(id)
                        val maxRows = visibleRows(options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT),
                            app.resources.configuration.fontScale)
                        manager.updateAppWidget(id, views(app, id, target.inbox, rows.take(maxRows)))
                    }
                }
            } catch (_: RuntimeException) {
                // Preserve the last usable render during storage/launcher transitions.
            } finally { finished() }
        }
    }

    private fun inbox(context: Context, playback: PlaybackSnapshot): List<Episode> {
        val followed = BrinkStorage.stringSet(context, "brink-native", "followed")
        if (followed.isEmpty()) return emptyList()
        val settings = BrinkLibrarySettingsStore(context).snapshot().inbox
        val archived = BrinkArchiveStore(context).snapshot()
        val progress = BrinkProgress(context).snapshot()
        val queued = playback.queue.toHashSet()
        val zone = ZoneId.systemDefault()
        val since = LocalDate.now(zone).minusDays(settings.windowDays - 1L).atStartOfDay(zone).toInstant().toEpochMilli()
        val now = System.currentTimeMillis()
        val newest = ArrayList<Episode>(MAX_ROWS + 1)
        val order = compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }
        for (show in followed) {
            if (show == "local-files" || show in settings.hiddenShows) continue
            val seen = HashSet<String>()
            for (i in 0 until MAX_ROWS) {
                val row = runCatching {
                    BrinkCatalogStore.latestEligiblePreview(context, show, now, {}) { id ->
                        id !in seen && id !in archived && id !in progress.completed &&
                            (id == playback.currentId || (id !in queued && (progress.resumes[id]?.positionMs ?: 0) == 0L))
                    }
                }.getOrNull() ?: break
                if (row.publishedAt < since) break
                seen += row.id
                newest += row
                newest.sortWith(order)
                if (newest.size > MAX_ROWS) newest.removeAt(MAX_ROWS)
            }
        }
        return newest
    }

    internal fun views(context: Context, widgetId: Int, inbox: Boolean, entries: List<Episode>): RemoteViews =
        RemoteViews(context.packageName, R.layout.brink_widget_home_list).apply {
            val destination = if (inbox) BrinkShortcutTarget.Inbox else BrinkShortcutTarget.UpNext
            val open = PendingIntent.getActivity(context, widgetId, BrinkLauncherShortcuts.intent(context, destination),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val lead = entries.firstOrNull()
            setTextViewText(R.id.brink_home_widget_heading, context.getString(
                if (inbox) R.string.brink_widget_inbox_label else R.string.brink_widget_queue_label))
            setTextViewText(R.id.brink_home_widget_title, lead?.title ?: context.getString(
                if (inbox) R.string.brink_widget_inbox_empty else R.string.brink_widget_queue_empty))
            setViewVisibility(R.id.brink_home_widget_action, View.VISIBLE)
            if (inbox && lead != null && BrinkEpisodeLaunchIntents.validId(lead.id)) {
                setImageViewResource(R.id.brink_home_widget_action, R.drawable.brink_widget_play_icon)
                setContentDescription(R.id.brink_home_widget_action, context.getString(R.string.brink_home_widget_play_title, lead.title))
                setOnClickPendingIntent(R.id.brink_home_widget_action, BrinkHomeWidgetPlayActivity.pending(context, lead.id))
            } else {
                setImageViewResource(R.id.brink_home_widget_action, R.drawable.brink_home_widget_open)
                setContentDescription(R.id.brink_home_widget_action, context.getString(
                    if (inbox) R.string.brink_home_widget_open_inbox else R.string.brink_ui_open_up_next_560237))
                setOnClickPendingIntent(R.id.brink_home_widget_action, open)
            }
            setOnClickPendingIntent(R.id.brink_home_widget_root, open)
            rowIds.forEachIndexed { i, view ->
                val episode = entries.getOrNull(i + 1)
                setViewVisibility(view, if (episode == null) View.GONE else View.VISIBLE)
                if (episode != null) setTextViewText(view, episode.title)
            }
        }
}
