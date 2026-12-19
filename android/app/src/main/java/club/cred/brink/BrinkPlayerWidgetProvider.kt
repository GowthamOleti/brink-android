package club.cred.brink

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

internal class BrinkWidgetUpdateGate {
    private var queued = false
    @Synchronized fun request(schedule: () -> Unit) { if (!queued) { queued = true; schedule() } }
    @Synchronized fun consume() { queued = false }
}

class BrinkCompactPlayerWidgetProvider : BrinkPlayerWidgetProvider()
class BrinkTurntableWidgetProvider : BrinkPlayerWidgetProvider()
class BrinkWidePlayerWidgetProvider : BrinkPlayerWidgetProvider()
open class BrinkPlayerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = BrinkPlayerWidgets.refresh(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = BrinkPlayerWidgets.refresh(context)
    override fun onEnabled(context: Context) = BrinkPlayerWidgets.refresh(context)
    override fun onDisabled(context: Context) = BrinkPlayerWidgets.refresh(context)
    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) = BrinkPlayerWidgets.refresh(context)
}

/** One coalesced renderer for all widget instances. No clock runs when no widget or live playback exists. */
internal object BrinkPlayerWidgets {
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean()
    private val revision = AtomicLong()
    private val gate = BrinkWidgetUpdateGate()
    private data class Live(val state: BrinkWidgetLiveState, val at: Long)
    private data class ArtCacheKey(val url: String, val res: Int, val restoring: Boolean)
    private data class CachedArt(val key: ArtCacheKey, val art: android.graphics.Bitmap?, val palette: BrinkWidgetPalette?, val shaped: android.graphics.Bitmap?)
    @Volatile private var live: Live? = null
    @Volatile private var blocked = false
    @Volatile private var commandFailed = false
    @Volatile private var app: android.app.Application? = null
    @Volatile private var cachedArt: CachedArt? = null
    private val screenOnRegistered = AtomicBoolean()
    private val screenOnReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context, intent: android.content.Intent?) {
            if (screenOnRegistered.compareAndSet(true, false)) {
                runCatching { context.applicationContext.unregisterReceiver(this) }
            }
            refresh(context, force = true)
        }
    }
    @Volatile private var forceNext = false
    private val render = Runnable { gate.consume(); app?.let(::flush) }
    private val tick = Runnable { app?.let(::updateProgress) }

    fun publish(context: Context, liveState: BrinkWidgetLiveState) {
        commandFailed = false
        live = Live(liveState, SystemClock.elapsedRealtime())
        refresh(context, force = false)
    }
    /** Latest service-published state with its position projected to now; null when no service has published. */
    fun liveSnapshot(): BrinkWidgetLiveState? = live?.let { it.state.copy(positionMs = projectedPosition(it.state, SystemClock.elapsedRealtime() - it.at)) }
    fun actionFailed(context: Context) { commandFailed = true; refresh(context, force = true) }
    fun serviceStopped(context: Context, finalState: BrinkWidgetLiveState?) {
        live = (finalState ?: liveSnapshot())?.let {
            Live(it.copy(playWhenReady = false, isPlaying = false), SystemClock.elapsedRealtime())
        }
        refresh(context, force = false)
    }
    fun restoring(context: Context, active: Boolean) {
        blocked = active
        live = null
        cachedArt = null
        BrinkSurfaceArtwork.clear()
        refresh(context, force = true)
    }
    fun refresh(context: Context, force: Boolean = true) {
        app = context.applicationContext as? android.app.Application
        if (force) forceNext = true
        revision.incrementAndGet()
        main.removeCallbacks(tick)
        gate.request { main.postDelayed(render, 100) }
    }
    internal fun projectedPosition(value: BrinkWidgetLiveState, elapsed: Long): Long {
        if (!value.isPlaying || value.error) return value.positionMs.coerceAtLeast(0)
        val advance = (elapsed.coerceIn(0, 86_400_000) * value.playbackSpeed.coerceIn(.5f, 5f)).toLong()
        val position = if (Long.MAX_VALUE - value.positionMs.coerceAtLeast(0) < advance) Long.MAX_VALUE else value.positionMs.coerceAtLeast(0) + advance
        return if (value.durationMs > 0) position.coerceAtMost(value.durationMs) else position
    }
    // Keep full renders and partial updates on the same layout across resize and font changes.
    private fun expanded(context: Context, height: Int): Boolean =
        height >= 72 + 56 * context.resources.configuration.fontScale.coerceAtLeast(1f)

    private fun updateProgress(context: Context) {
        val playing = live ?: return
        val ticket = revision.get()
        if (!playing.state.isPlaying || blocked || BrinkStorage.restoring || playing.state.durationMs <= 0) return
        scope.launch {
            val manager = AppWidgetManager.getInstance(context) ?: return@launch
            val wide = manager.getAppWidgetIds(ComponentName(context, BrinkWidePlayerWidgetProvider::class.java))
            if (wide.isEmpty() || ticket != revision.get() || playing.state.restoreEpoch != BrinkStorage.restoreEpoch()) return@launch
            if (context.getSystemService(android.os.PowerManager::class.java)?.isInteractive == true) {
                val position = projectedPosition(playing.state, SystemClock.elapsedRealtime() - playing.at)
                val progress = (position.toDouble() / playing.state.durationMs * 1000).toInt()
                for (id in wide) {
                    if (ticket != revision.get() || BrinkStorage.restoring) return@launch
                    val tall = expanded(context, widgetSizeDp(context, manager.getAppWidgetOptions(id)).second)
                    val layout = if (tall) R.layout.brink_widget_wide_tall else R.layout.brink_widget_wide
                    val changes = RemoteViews(context.packageName, layout).apply {
                        setProgressBar(R.id.widget_progress, 1000, progress, false)
                        if (tall) setTextViewText(R.id.widget_time, timeLeft(context, position, playing.state.durationMs))
                    }
                    manager.partiallyUpdateAppWidget(id, changes)
                }
            }
            main.post {
                if (ticket == revision.get()) main.postDelayed(tick, 15_000)
            }
        }
    }
    private fun flush(context: Context) {
        if (!running.compareAndSet(false, true)) return
        scope.launch {
            var completed = -1L
            try {
                do {
                    val ticket = revision.get()
                    val epoch = BrinkStorage.restoreEpoch()
                    val manager = AppWidgetManager.getInstance(context)
                    if (manager == null) { completed = ticket; break }
                    val compact = manager.getAppWidgetIds(ComponentName(context, BrinkCompactPlayerWidgetProvider::class.java))
                    val wide = manager.getAppWidgetIds(ComponentName(context, BrinkWidePlayerWidgetProvider::class.java))
                    val records = manager.getAppWidgetIds(ComponentName(context, BrinkTurntableWidgetProvider::class.java))
                    if (compact.isEmpty() && wide.isEmpty() && records.isEmpty()) { completed = ticket; break }
                    val forced = forceNext
                    forceNext = false
                    val interactive = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
                    if (!forced && !interactive) {
                        if (screenOnRegistered.compareAndSet(false, true)) {
                            runCatching {
                                context.applicationContext.registerReceiver(
                                    screenOnReceiver,
                                    android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON),
                                )
                            }.onFailure { screenOnRegistered.set(false) }
                        }
                        completed = ticket
                        break
                    }
                    val sizes = wide.associateWith { widgetSizeDp(context, manager.getAppWidgetOptions(it)) }
                    val rows = sizes.values.maxOfOrNull { BrinkWidgetStateReader.rows(it.second) } ?: 0
                    val latest = live
                    val captured = latest?.state?.copy(positionMs = projectedPosition(latest.state, SystemClock.elapsedRealtime() - latest.at))
                    val state = try { BrinkWidgetStateReader.read(context, captured, blocked, rows).let { if (commandFailed && it.enabled) it.copy(phase = BrinkWidgetPhase.Error) else it } }
                        catch (_: Exception) { BrinkWidgetState(title = context.getString(R.string.brink_ui_open_brink_e18465),
                            showTitle = context.getString(R.string.brink_ui2_widget_player_unavailable), phase = BrinkWidgetPhase.Error) }
                    val artKey = ArtCacheKey(state.artworkUrl, state.artworkRes, state.phase == BrinkWidgetPhase.Restoring)
                    val artBundle = cachedArt?.takeIf { it.key == artKey } ?: run {
                        val loaded = if (artKey.restoring) null else BrinkSurfaceArtwork.load(context, state.artworkUrl, state.artworkRes, 160)
                        if (epoch != BrinkStorage.restoreEpoch() || ticket != revision.get()) null
                        else CachedArt(artKey, loaded, BrinkWidgetArt.colors(context, loaded), loaded?.let(BrinkWidgetArt::cookie)).also { cachedArt = it }
                    }
                    if (artBundle == null || epoch != BrinkStorage.restoreEpoch() || ticket != revision.get()) continue
                    val art = artBundle.art
                    val palette = artBundle.palette
                    val shaped = artBundle.shaped
                    records.forEach { id ->
                        if (epoch == BrinkStorage.restoreEpoch() && ticket == revision.get()) updateWidget(manager, id, shaped ?: art) {
                            views(context, id, state, it, compact = true, tall = false, palette = palette, record = true)
                        }
                    }
                    compact.forEach { id ->
                        val (width, height) = widgetSizeDp(context, manager.getAppWidgetOptions(id))
                        if (epoch == BrinkStorage.restoreEpoch() && ticket == revision.get()) updateWidget(manager, id, shaped ?: art) {
                            views(context, id, state, it, compact = true, tall = false, palette = palette, record = minOf(width, height) >= 112,
                                strip = width >= 176 && height < 112)
                        }
                    }
                    wide.forEach { id ->
                        val (width, height) = sizes.getValue(id)
                        val tall = expanded(context, height)
                        if (epoch == BrinkStorage.restoreEpoch() && ticket == revision.get()) {
                            val scale = context.resources.configuration.fontScale.coerceAtLeast(1f)
                            val showArt = tall || width >= 228 + 92 * scale
                            updateWidget(manager, id, (shaped ?: art).takeIf { showArt }) { bitmap ->
                                views(context, id, state, bitmap, compact = false, tall = tall, palette = palette).apply {
                                    if (tall) {
                                        val extraType = (56 * (scale - 1)).toInt()
                                        val rows = state.upcoming.take(BrinkWidgetStateReader.rows(height - extraType))
                                        bindQueue(context, id, rows, palette)
                                        val header = height - 72 - if (rows.isEmpty()) 0 else 24 + rows.size * 50
                                        setInt(R.id.widget_title, "setMaxLines", if (header >= 80 * scale) 2 else 1)
                                    } else {
                                        setInt(R.id.widget_title, "setMaxLines", if (height >= 26 + 60 * scale) 2 else 1)
                                    }
                                    setViewVisibility(R.id.widget_art, if (showArt) View.VISIBLE else View.GONE)
                                }
                            }
                        }
                    }
                    completed = ticket
                    if (wide.isNotEmpty() && latest?.state?.isPlaying == true && !blocked && !BrinkStorage.restoring)
                        main.postDelayed(tick, 15_000)
                } while (completed != revision.get())
            } catch (_: Exception) { completed = revision.get() }
            finally {
                running.set(false)
                if (completed != revision.get()) main.post(render)
            }
        }
    }
    /**
     * Launchers report portrait size as MIN_WIDTH × MAX_HEIGHT and landscape as MAX_WIDTH × MIN_HEIGHT. Reading
     * MIN_HEIGHT alone took the landscape height, so a 3×2 widget on a portrait home screen drew the one-row layout,
     * centred in empty space, with no cover.
     */
    private fun RemoteViews.bindQueue(context: Context, id: Int, episodes: List<BrinkWidgetEpisode>, palette: BrinkWidgetPalette?) {
        removeAllViews(R.id.widget_queue)
        setViewVisibility(R.id.widget_queue_header, if (episodes.isEmpty()) View.GONE else View.VISIBLE)
        val colors = palette?.takeIf { android.os.Build.VERSION.SDK_INT >= 31 }
        colors?.let { setTextColor(R.id.widget_queue_header, it.muted) }
        episodes.forEach { episode ->
            val row = RemoteViews(context.packageName, R.layout.brink_widget_queue_row).apply {
                setTextViewText(R.id.queue_widget_title, episode.title)
                setTextViewText(R.id.queue_widget_remaining, if (episode.remainingMs > 0) timeLeft(context, 0, episode.remainingMs) else "")
                setContentDescription(R.id.queue_widget_row, context.getString(R.string.brink_ui_play_9507b9, episode.title))
                setOnClickPendingIntent(R.id.queue_widget_row, BrinkWidgetIntents.target(context, id, BrinkWidgetAction.Queue, episode.id))
                colors?.let {
                    if (android.os.Build.VERSION.SDK_INT >= 31) tintBackground(R.id.queue_widget_row, it.container)
                    setTextColor(R.id.queue_widget_title, it.ink)
                    setTextColor(R.id.queue_widget_remaining, it.muted)
                    setInt(R.id.queue_widget_play, "setColorFilter", it.ink)
                }
            }
            addView(R.id.widget_queue, row)
        }
    }

    internal fun widgetSizeDp(context: Context, options: Bundle): Pair<Int, Int> {
        val landscape = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val width = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320)
        val height = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 90)
        return width to height
    }
    private inline fun updateWidget(manager: AppWidgetManager, id: Int, bitmap: android.graphics.Bitmap?,
        render: (android.graphics.Bitmap?) -> RemoteViews) {
        try {
            manager.updateAppWidget(id, render(bitmap))
        } catch (error: IllegalArgumentException) {
            // Android 17 can reject the RemoteViews bitmap budget. Retry just this widget with its resource icon.
            if (bitmap == null) throw error
            manager.updateAppWidget(id, render(null))
        }
    }

    @androidx.annotation.RequiresApi(31)
    private fun RemoteViews.tint(palette: BrinkWidgetPalette, record: Boolean, tall: Boolean, strip: Boolean) {
        fun tint(view: Int, method: String, color: Int) =
            setColorStateList(view, method, android.content.res.ColorStateList.valueOf(color))
        tint(R.id.widget_play, "setBackgroundTintList", palette.accent)
        tint(R.id.widget_play, "setImageTintList", palette.onAccent)
        tint(R.id.widget_root, "setBackgroundTintList", palette.surface)
        if (record) {
            tint(R.id.widget_play_halo, "setBackgroundTintList", palette.surface)
            return
        }
        setTextColor(R.id.widget_title, palette.ink)
        setTextColor(R.id.widget_detail, palette.muted)
        if (strip) return
        if (tall) {
            setTextColor(R.id.widget_time, palette.muted)
        }
        listOf(R.id.widget_back, R.id.widget_forward).forEach {
            tint(it, "setBackgroundTintList", palette.container)
            tint(it, "setImageTintList", palette.ink)
        }
        tint(R.id.widget_progress, "setProgressTintList", palette.accent)
        tint(R.id.widget_progress, "setProgressBackgroundTintList", palette.container)
    }

    /** "18m left" in the app language, reusing the Up Next row string. */
    private fun timeLeft(context: Context, positionMs: Long, durationMs: Long): String =
        context.getString(R.string.brink_queue_row_time_left, brinkDuration((durationMs - positionMs).coerceAtLeast(0),
            context.resources.configuration.locales[0]))

    private fun RemoteViews.setTransportEnabled(view: Int, enabled: Boolean) {
        setBoolean(view, "setEnabled", enabled)
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            setFloat(view, "setAlpha", if (enabled) 1f else .4f)
        } else {
            // Older hosts only allow setting the image alpha through RemoteViews.
            setInt(view, "setImageAlpha", if (enabled) 255 else 102)
        }
    }

    internal fun views(context: Context, id: Int, state: BrinkWidgetState, bitmap: android.graphics.Bitmap?, compact: Boolean, tall: Boolean,
        palette: BrinkWidgetPalette? = null, record: Boolean = false, strip: Boolean = false): RemoteViews {
        val layout = when {
            record -> R.layout.brink_widget_record
            strip -> R.layout.brink_widget_compact_strip
            compact -> R.layout.brink_widget_compact
            tall -> R.layout.brink_widget_wide_tall
            else -> R.layout.brink_widget_wide
        }
        return RemoteViews(context.packageName, layout).apply {
            val open = BrinkWidgetIntents.open(context, id, state.episodeId)
            setOnClickPendingIntent(R.id.widget_root, open)
            val overlay = layout == R.layout.brink_widget_compact
            if (!overlay && palette != null && android.os.Build.VERSION.SDK_INT >= 31) tint(palette, record, tall, strip)
            if (!overlay) setOnClickPendingIntent(R.id.widget_art, open)
            setContentDescription(R.id.widget_art, if (state.episodeId == null) context.getString(R.string.brink_ui_open_brink_e18465)
                else context.getString(R.string.brink_ui_open_416b51, state.title))
            if (bitmap != null) setImageViewBitmap(R.id.widget_art, bitmap) else setImageViewResource(R.id.widget_art, R.drawable.brink_widget_art_placeholder)
            setImageViewResource(R.id.widget_play, if (state.pause) R.drawable.brink_widget_pause_icon else R.drawable.brink_widget_play_icon)
            if (!overlay) {
                setInt(R.id.widget_play, "setBackgroundResource",
                    if (state.pause) R.drawable.brink_widget_pause_shape else R.drawable.brink_widget_play)
            }
            setContentDescription(R.id.widget_play, context.getString(when {
                state.phase == BrinkWidgetPhase.Restoring -> R.string.brink_ui_library_restoring_896307
                state.episodeId == null -> R.string.brink_ui_open_brink_e18465
                state.pause -> R.string.brink_ui_pause_podcast_c5e314
                state.phase == BrinkWidgetPhase.Error -> R.string.brink_ui_retry_playback_090c88
                else -> R.string.brink_ui_play_podcast_94aeb8
            }))
            setTransportEnabled(R.id.widget_play, state.phase != BrinkWidgetPhase.Restoring)
            setOnClickPendingIntent(R.id.widget_play, if (state.episodeId == null) open else BrinkWidgetIntents.action(context, id, BrinkWidgetAction.PlayPause))
            if (!compact || strip) {
                setTextViewText(R.id.widget_title, state.title(context))
                setTextViewText(R.id.widget_detail, state.detail(context))
                setOnClickPendingIntent(R.id.widget_title, open)
                setOnClickPendingIntent(R.id.widget_detail, open)
            }
            if (!compact) {
                setProgressBar(R.id.widget_progress, 1000, state.progress, state.phase == BrinkWidgetPhase.Buffering)
                val track = state.episodeId != null && state.phase != BrinkWidgetPhase.Restoring
                setViewVisibility(R.id.widget_progress, if (track) View.VISIBLE else View.GONE)
                if (tall) {
                    val showTime = track && state.durationMs > 0
                    setViewVisibility(R.id.widget_time, if (showTime) View.VISIBLE else View.GONE)
                    if (showTime) setTextViewText(R.id.widget_time, timeLeft(context, state.positionMs, state.durationMs))
                }
                listOf(R.id.widget_back to BrinkWidgetAction.Back, R.id.widget_forward to BrinkWidgetAction.Forward).forEach { (view, action) ->
                    setTransportEnabled(view, state.enabled)
                    setOnClickPendingIntent(view, BrinkWidgetIntents.action(context, id, action))
                }
            }
        }
    }
}
