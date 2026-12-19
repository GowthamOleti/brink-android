package club.cred.brink

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.os.Build
import android.view.View
import android.widget.RemoteViews

class BrinkSearchWidgetProvider : BrinkShortcutWidgetProvider(R.layout.brink_widget_search)
class BrinkQuickActionsWidgetProvider : BrinkShortcutWidgetProvider(R.layout.brink_widget_actions)

internal fun widgetDestination(context: Context, view: Int, target: BrinkShortcutTarget): PendingIntent =
    // Shortcut destinations are extras, which Android ignores when matching PendingIntents.
    PendingIntent.getActivity(context, view, BrinkLauncherShortcuts.intent(context, target),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

abstract class BrinkShortcutWidgetProvider(private val layout: Int) : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val views = RemoteViews(context.packageName, layout)
        fun bind(view: Int, target: BrinkShortcutTarget) {
            views.setOnClickPendingIntent(view, widgetDestination(context, view, target))
        }
        bind(R.id.widget_search, BrinkShortcutTarget.Search)
        if (layout == R.layout.brink_widget_actions) {
            bind(R.id.widget_go_resume, BrinkShortcutTarget.Resume)
            bind(R.id.widget_go_inbox, BrinkShortcutTarget.Inbox)
            bind(R.id.widget_go_queue, BrinkShortcutTarget.UpNext)
            bind(R.id.widget_go_downloads, BrinkShortcutTarget.Downloads)
        }
        manager.updateAppWidget(ids, views)
    }
}

class BrinkRecentWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) {
        val pending = goAsync()
        BrinkRecentWidgets.refresh(context) { pending.finish() }
    }
}

internal object BrinkRecentWidgets {
    private val tiles = intArrayOf(R.id.widget_recent_0, R.id.widget_recent_1, R.id.widget_recent_2)
    private val covers = intArrayOf(R.id.widget_cover_0, R.id.widget_cover_1, R.id.widget_cover_2)
    private val captions = intArrayOf(R.id.widget_caption_0, R.id.widget_caption_1, R.id.widget_caption_2)

    private val updates = BrinkWidgetUpdateGate()

    fun refresh(context: Context) {
        updates.request { render(context.applicationContext, updates) {} }
    }

    // Provider broadcasts each own a completion callback, even during a sync burst.
    fun refresh(context: Context, finished: () -> Unit) = render(context.applicationContext, null, finished)

    private fun render(app: Context, gate: BrinkWidgetUpdateGate?, finished: () -> Unit) {
        BrinkPersistenceExecutor.submit {
            gate?.consume()
            try {
                val manager = AppWidgetManager.getInstance(app) ?: return@submit
                val ids = manager.getAppWidgetIds(ComponentName(app, BrinkRecentWidgetProvider::class.java))
                if (ids.isEmpty() || BrinkStorage.restoring) return@submit
                val epoch = BrinkStorage.restoreEpoch()
                val history = BrinkProgress(app).widgetHistory().filter(BrinkEpisodeLaunchIntents::validId)
                val entries = BrinkCatalogStore.previews(app, history).filterNotNull().take(tiles.size)
                val views = RemoteViews(app.packageName, R.layout.brink_widget_recent)
                views.setViewVisibility(R.id.widget_recent_tiles, if (entries.isEmpty()) View.GONE else View.VISIBLE)
                views.setViewVisibility(R.id.widget_recent_empty, if (entries.isEmpty()) View.VISIBLE else View.GONE)
                views.setOnClickPendingIntent(R.id.widget_recent,
                    if (entries.isEmpty()) widgetDestination(app, R.id.widget_search, BrinkShortcutTarget.Search)
                    else widgetDestination(app, R.id.widget_recent, BrinkShortcutTarget.Player))
                var lead: Bitmap? = null
                tiles.forEachIndexed { i, tile ->
                    val episode = entries.getOrNull(i)
                    views.setViewVisibility(tile, if (episode == null) View.GONE else View.VISIBLE)
                    if (episode != null) {
                        views.setTextViewText(captions[i], episode.title)
                        views.setContentDescription(tile, app.getString(R.string.brink_ui_play_9507b9, episode.title))
                        views.setOnClickPendingIntent(tile, BrinkHomeWidgetPlayActivity.pending(app, episode.id, recent = true))
                        val art = views.bindCover(app, covers[i], episode)
                        if (i == 0) lead = art
                    }
                }
                if (Build.VERSION.SDK_INT >= 31) BrinkWidgetArt.colors(app, lead)?.let { colors ->
                    views.tintBackground(R.id.widget_recent, colors.surface)
                    views.setTextColor(R.id.widget_recent_heading, colors.ink)
                    views.tintBackground(R.id.widget_recent_empty, colors.container)
                    views.setTextColor(R.id.widget_recent_empty, colors.ink)
                }
                val scale = app.resources.configuration.fontScale.coerceAtLeast(1f)
                for (id in ids) {
                    if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) break
                    val (_, height) = BrinkPlayerWidgets.widgetSizeDp(app, manager.getAppWidgetOptions(id))
                    val lines = if (height >= 72 + 56 * scale) 2 else 1
                    @Suppress("DEPRECATION") // Android 8 lacks the public copy constructor.
                    val sized = if (Build.VERSION.SDK_INT >= 28) RemoteViews(views) else views.clone()
                    captions.forEach { sized.setInt(it, "setMaxLines", lines) }
                    manager.updateAppWidget(id, sized)
                }
            } finally { finished() }
        }
    }
}

internal fun RemoteViews.bindCover(context: Context, view: Int, episode: Episode): Bitmap? {
    val art = BrinkSurfaceArtwork.load(context, episode.artworkUrl, episode.artwork, 128)
    if (art == null) setImageViewResource(view, R.drawable.brink_widget_art_placeholder)
    else setImageViewBitmap(view, art)
    return art
}

@androidx.annotation.RequiresApi(31)
internal fun RemoteViews.tintBackground(view: Int, color: Int) =
    setColorStateList(view, "setBackgroundTintList", ColorStateList.valueOf(color))
