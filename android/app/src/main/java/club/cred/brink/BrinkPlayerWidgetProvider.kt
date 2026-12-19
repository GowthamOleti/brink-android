package club.cred.brink

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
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
class BrinkLargePlayerWidgetProvider : BrinkPlayerWidgetProvider()

open class BrinkPlayerWidgetProvider : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = BrinkPlayerWidgets.refresh(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: Bundle) = BrinkPlayerWidgets.refresh(context)
    override fun onEnabled(context: Context) = BrinkPlayerWidgets.refresh(context)
    override fun onDisabled(context: Context) = BrinkPlayerWidgets.refresh(context)
    override fun onRestored(context: Context, oldWidgetIds: IntArray, newWidgetIds: IntArray) = BrinkPlayerWidgets.refresh(context)
}

/** One coalesced renderer for Pocket Casts-style Small, Medium, and Large player widgets. */
internal object BrinkPlayerWidgets {
    private const val MAIN_ART_PX = 232
    private const val QUEUE_ART_PX = 116
    private const val PRE_API31_CORNER_DP = 12f

    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean()
    private val revision = AtomicLong()
    private val gate = BrinkWidgetUpdateGate()
    private data class Live(val state: BrinkWidgetLiveState, val at: Long)
    private data class ArtCacheKey(val url: String, val res: Int, val restoring: Boolean)
    private data class CachedArt(val key: ArtCacheKey, val art: Bitmap?, val rounded: Bitmap?)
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
    fun liveSnapshot(): BrinkWidgetLiveState? = live?.let {
        it.state.copy(positionMs = projectedPosition(it.state, SystemClock.elapsedRealtime() - it.at))
    }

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
        val position = if (Long.MAX_VALUE - value.positionMs.coerceAtLeast(0) < advance) Long.MAX_VALUE
        else value.positionMs.coerceAtLeast(0) + advance
        return if (value.durationMs > 0) position.coerceAtMost(value.durationMs) else position
    }

    private fun registerScreenOn(context: Context) {
        if (screenOnRegistered.compareAndSet(false, true)) {
            runCatching {
                context.applicationContext.registerReceiver(
                    screenOnReceiver,
                    android.content.IntentFilter(android.content.Intent.ACTION_SCREEN_ON),
                )
            }.onFailure { screenOnRegistered.set(false) }
        }
    }

    private fun updateProgress(context: Context) {
        val playing = live ?: return
        val ticket = revision.get()
        if (!playing.state.isPlaying || blocked || BrinkStorage.restoring || playing.state.durationMs <= 0) return
        scope.launch {
            val manager = AppWidgetManager.getInstance(context) ?: return@launch
            val large = manager.getAppWidgetIds(ComponentName(context, BrinkLargePlayerWidgetProvider::class.java))
            if (large.isEmpty() || ticket != revision.get() || playing.state.restoreEpoch != BrinkStorage.restoreEpoch()) return@launch
            if (context.getSystemService(android.os.PowerManager::class.java)?.isInteractive == false) {
                registerScreenOn(context)
                return@launch
            }
            val position = projectedPosition(playing.state, SystemClock.elapsedRealtime() - playing.at)
            val label = timeLeft(context, position, playing.state.durationMs)
            for (id in large) {
                if (ticket != revision.get() || BrinkStorage.restoring) return@launch
                val changes = RemoteViews(context.packageName, R.layout.brink_widget_large).apply {
                    setTextViewText(R.id.widget_detail, label)
                }
                manager.partiallyUpdateAppWidget(id, changes)
            }
            main.post {
                if (ticket == revision.get()) main.postDelayed(tick, 15_000)
            }
        }
    }

    private fun cornerPx(context: Context): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, PRE_API31_CORNER_DP, context.resources.displayMetrics)

    private fun shapeArt(context: Context, source: Bitmap?): Bitmap? {
        if (source == null) return null
        return if (Build.VERSION.SDK_INT >= 31) source else BrinkWidgetArt.rounded(source, cornerPx(context)) ?: source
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
                    val small = manager.getAppWidgetIds(ComponentName(context, BrinkCompactPlayerWidgetProvider::class.java))
                    val medium = manager.getAppWidgetIds(ComponentName(context, BrinkWidePlayerWidgetProvider::class.java))
                    val large = manager.getAppWidgetIds(ComponentName(context, BrinkLargePlayerWidgetProvider::class.java))
                    if (small.isEmpty() && medium.isEmpty() && large.isEmpty()) { completed = ticket; break }
                    val forced = forceNext
                    forceNext = false
                    val interactive = context.getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
                    if (!forced && !interactive) {
                        registerScreenOn(context)
                        completed = ticket
                        break
                    }
                    val largeSizes = large.associateWith { widgetSizeDp(context, manager.getAppWidgetOptions(it)) }
                    val maxRows = largeSizes.values.maxOfOrNull { BrinkWidgetStateReader.rows(it.second) } ?: 0
                    val latest = live
                    val captured = latest?.state?.copy(positionMs = projectedPosition(latest.state, SystemClock.elapsedRealtime() - latest.at))
                    val state = try {
                        BrinkWidgetStateReader.read(context, captured, blocked, maxRows).let {
                            if (commandFailed && it.enabled) it.copy(phase = BrinkWidgetPhase.Error) else it
                        }
                    } catch (_: Exception) {
                        BrinkWidgetState(
                            title = context.getString(R.string.brink_ui_open_brink_e18465),
                            showTitle = context.getString(R.string.brink_ui2_widget_player_unavailable),
                            phase = BrinkWidgetPhase.Error,
                        )
                    }
                    val artKey = ArtCacheKey(state.artworkUrl, state.artworkRes, state.phase == BrinkWidgetPhase.Restoring)
                    val artBundle = cachedArt?.takeIf { it.key == artKey } ?: run {
                        val loaded = if (artKey.restoring) null else BrinkSurfaceArtwork.load(context, state.artworkUrl, state.artworkRes, MAIN_ART_PX)
                        if (epoch != BrinkStorage.restoreEpoch() || ticket != revision.get()) null
                        else CachedArt(artKey, loaded, shapeArt(context, loaded)).also { cachedArt = it }
                    }
                    if (artBundle == null || epoch != BrinkStorage.restoreEpoch() || ticket != revision.get()) continue
                    val art = artBundle.rounded ?: artBundle.art
                    val palette = BrinkWidgetArt.colors(context, artBundle.art)
                    small.forEach { id ->
                        val (width, height) = widgetSizeDp(context, manager.getAppWidgetOptions(id))
                        if (epoch == BrinkStorage.restoreEpoch() && ticket == revision.get()) {
                            updateWidget(manager, id, art) { bitmap ->
                                views(context, id, state, bitmap, compact = true, tall = false, palette = palette).apply {
                                    if (Build.VERSION.SDK_INT >= 31 && state.episodeId != null) {
                                        val btn = (minOf(width, height) / 2.3f).coerceIn(28f, 48f)
                                        setViewLayoutWidth(R.id.widget_play, btn, TypedValue.COMPLEX_UNIT_DIP)
                                        setViewLayoutHeight(R.id.widget_play, btn, TypedValue.COMPLEX_UNIT_DIP)
                                    }
                                }
                            }
                        }
                    }
                    medium.forEach { id ->
                        val (_, height) = widgetSizeDp(context, manager.getAppWidgetOptions(id))
                        if (epoch == BrinkStorage.restoreEpoch() && ticket == revision.get()) {
                            updateWidget(manager, id, art) { bitmap ->
                                views(context, id, state, bitmap, compact = false, tall = false, palette = palette).apply {
                                    if (Build.VERSION.SDK_INT >= 31) {
                                        val cover = if (height >= 90) 56f else (height - 24).coerceIn(36, 56).toFloat()
                                        setViewLayoutWidth(R.id.widget_art_container, cover, TypedValue.COMPLEX_UNIT_DIP)
                                        setViewLayoutHeight(R.id.widget_art_container, cover, TypedValue.COMPLEX_UNIT_DIP)
                                        setViewLayoutHeight(R.id.widget_controls, cover, TypedValue.COMPLEX_UNIT_DIP)
                                        setViewLayoutHeight(R.id.widget_root, minOf(90, height).coerceAtLeast(60).toFloat(), TypedValue.COMPLEX_UNIT_DIP)
                                    }
                                }
                            }
                        }
                    }
                    val queueArt = if (large.isEmpty() || state.upcoming.isEmpty() || state.phase == BrinkWidgetPhase.Restoring) {
                        emptyMap()
                    } else {
                        state.upcoming.associate { episode ->
                            episode.id to shapeArt(
                                context,
                                BrinkSurfaceArtwork.load(context, episode.artworkUrl, episode.artworkRes, QUEUE_ART_PX),
                            )
                        }
                    }
                    large.forEach { id ->
                        val (_, height) = largeSizes.getValue(id)
                        if (epoch == BrinkStorage.restoreEpoch() && ticket == revision.get()) {
                            val rows = state.upcoming.take(BrinkWidgetStateReader.rows(height))
                            updateLargeWidget(manager, id, art, queueArt) { bitmap, rowArt ->
                                views(context, id, state, bitmap, compact = false, tall = true, palette = palette).apply {
                                    bindQueue(context, id, rows, palette, rowArt)
                                }
                            }
                        }
                    }
                    completed = ticket
                    if (large.isNotEmpty() && latest?.state?.isPlaying == true && !blocked && !BrinkStorage.restoring) {
                        main.postDelayed(tick, 15_000)
                    }
                } while (completed != revision.get())
            } catch (_: Exception) {
                completed = revision.get()
            } finally {
                running.set(false)
                if (completed != revision.get()) main.post(render)
            }
        }
    }

    /**
     * Launchers report portrait size as MIN_WIDTH × MAX_HEIGHT and landscape as MAX_WIDTH × MIN_HEIGHT.
     */
    internal fun widgetSizeDp(context: Context, options: Bundle): Pair<Int, Int> {
        val landscape = context.resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
        val width = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH else AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 320)
        val height = options.getInt(if (landscape) AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT else AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 90)
        return width to height
    }

    private inline fun updateWidget(
        manager: AppWidgetManager,
        id: Int,
        bitmap: Bitmap?,
        render: (Bitmap?) -> RemoteViews,
    ) {
        try {
            manager.updateAppWidget(id, render(bitmap))
        } catch (error: IllegalArgumentException) {
            if (bitmap == null) throw error
            manager.updateAppWidget(id, render(null))
        }
    }

    private inline fun updateLargeWidget(
        manager: AppWidgetManager,
        id: Int,
        bitmap: Bitmap?,
        queueBitmaps: Map<String, Bitmap?>,
        render: (Bitmap?, Map<String, Bitmap?>) -> RemoteViews,
    ) {
        try {
            manager.updateAppWidget(id, render(bitmap, queueBitmaps))
        } catch (_: IllegalArgumentException) {
            try {
                manager.updateAppWidget(id, render(bitmap, emptyMap()))
            } catch (error: IllegalArgumentException) {
                if (bitmap == null) throw error
                manager.updateAppWidget(id, render(null, emptyMap()))
            }
        }
    }

    private fun RemoteViews.bindQueue(
        context: Context,
        id: Int,
        episodes: List<BrinkWidgetEpisode>,
        palette: BrinkWidgetPalette?,
        rowArt: Map<String, Bitmap?>,
    ) {
        removeAllViews(R.id.widget_queue)
        setViewVisibility(R.id.widget_queue, if (episodes.isEmpty()) View.GONE else View.VISIBLE)
        setViewVisibility(R.id.widget_queue_empty, if (episodes.isEmpty()) View.VISIBLE else View.GONE)
        val colors = palette?.takeIf { Build.VERSION.SDK_INT >= 31 }
        val open = BrinkWidgetIntents.open(context, id, null)
        episodes.forEach { episode ->
            val row = RemoteViews(context.packageName, R.layout.brink_widget_large_queue_row).apply {
                setTextViewText(R.id.queue_widget_title, episode.title)
                setTextViewText(
                    R.id.queue_widget_remaining,
                    if (episode.remainingMs > 0) timeLeft(context, 0, episode.remainingMs) else "",
                )
                val cover = rowArt[episode.id]
                if (cover != null) {
                    setViewVisibility(R.id.queue_widget_art, View.VISIBLE)
                    setImageViewBitmap(R.id.queue_widget_art, cover)
                } else {
                    setViewVisibility(R.id.queue_widget_art, View.GONE)
                }
                setContentDescription(R.id.queue_widget_play, context.getString(R.string.brink_ui_play_9507b9, episode.title))
                setOnClickPendingIntent(R.id.queue_widget_row, open)
                setOnClickPendingIntent(R.id.queue_widget_play, BrinkWidgetIntents.target(context, id, BrinkWidgetAction.Queue, episode.id))
                colors?.let {
                    if (Build.VERSION.SDK_INT >= 31) {
                        val csl = android.content.res.ColorStateList.valueOf(it.container)
                        val inkCsl = android.content.res.ColorStateList.valueOf(it.ink)
                        setColorStateList(R.id.queue_widget_art_container, "setBackgroundTintList", csl)
                        setColorStateList(R.id.queue_widget_play, "setBackgroundTintList", csl)
                        setColorStateList(R.id.queue_widget_play, "setImageTintList", inkCsl)
                        setColorStateList(R.id.queue_widget_logo_bg, "setImageTintList", csl)
                        setColorStateList(R.id.queue_widget_logo_fg, "setImageTintList", inkCsl)
                    }
                    setTextColor(R.id.queue_widget_title, it.ink)
                    setTextColor(R.id.queue_widget_remaining, it.muted)
                }
            }
            addView(R.id.widget_queue, row)
        }
    }

    @androidx.annotation.RequiresApi(31)
    private fun RemoteViews.tint(palette: BrinkWidgetPalette, compact: Boolean, tall: Boolean) {
        fun tint(view: Int, method: String, color: Int) =
            setColorStateList(view, method, android.content.res.ColorStateList.valueOf(color))
        tint(R.id.widget_root, "setBackgroundTintList", palette.surface)
        tint(R.id.widget_logo_bg, "setImageTintList", palette.container)
        tint(R.id.widget_logo_fg, "setImageTintList", palette.ink)
        tint(R.id.widget_play, "setBackgroundTintList", palette.accent)
        tint(R.id.widget_play, "setImageTintList", palette.onAccent)
        if (compact) return
        tint(R.id.widget_art_container, "setBackgroundTintList", palette.container)
        setTextColor(R.id.widget_title, palette.ink)
        setTextColor(R.id.widget_detail, palette.muted)
        listOf(R.id.widget_back, R.id.widget_forward).forEach {
            tint(it, "setBackgroundTintList", palette.container)
            tint(it, "setImageTintList", palette.ink)
        }
        if (tall) {
            tint(R.id.widget_art_logo_bg, "setImageTintList", palette.container)
            tint(R.id.widget_art_logo_fg, "setImageTintList", palette.ink)
            setTextColor(R.id.widget_queue_empty_title, palette.ink)
            setTextColor(R.id.widget_queue_empty_subtitle, palette.muted)
        }
    }

    /** "18m left" in the app language, reusing the Up Next row string. */
    private fun timeLeft(context: Context, positionMs: Long, durationMs: Long): String =
        context.getString(
            R.string.brink_queue_row_time_left,
            brinkDuration((durationMs - positionMs).coerceAtLeast(0), context.resources.configuration.locales[0]),
        )

    private fun RemoteViews.setTransportEnabled(view: Int, enabled: Boolean) {
        setBoolean(view, "setEnabled", enabled)
        if (Build.VERSION.SDK_INT >= 31) {
            setFloat(view, "setAlpha", if (enabled) 1f else .4f)
        } else {
            setInt(view, "setImageAlpha", if (enabled) 255 else 102)
        }
    }

    internal fun views(
        context: Context,
        id: Int,
        state: BrinkWidgetState,
        bitmap: Bitmap?,
        compact: Boolean,
        tall: Boolean,
        palette: BrinkWidgetPalette? = null,
    ): RemoteViews {
        val layout = when {
            compact -> R.layout.brink_widget_compact
            tall -> R.layout.brink_widget_large
            else -> R.layout.brink_widget_wide
        }
        return RemoteViews(context.packageName, layout).apply {
            val open = BrinkWidgetIntents.open(context, id, state.episodeId)
            val playIntent = if (state.episodeId == null) open
            else BrinkWidgetIntents.action(context, id, BrinkWidgetAction.PlayPause)
            if (palette != null && Build.VERSION.SDK_INT >= 31) tint(palette, compact, tall)

            if (bitmap != null) {
                setViewVisibility(R.id.widget_art, View.VISIBLE)
                setImageViewBitmap(R.id.widget_art, bitmap)
            } else {
                setViewVisibility(R.id.widget_art, View.GONE)
            }
            setContentDescription(
                R.id.widget_art,
                if (state.episodeId == null) context.getString(R.string.brink_ui_open_brink_e18465)
                else context.getString(R.string.brink_ui_open_416b51, state.title),
            )
            setImageViewResource(
                R.id.widget_play,
                if (state.pause) R.drawable.brink_widget_pause_icon else R.drawable.brink_widget_play_icon,
            )
            setInt(
                R.id.widget_play,
                "setBackgroundResource",
                if (state.pause) R.drawable.brink_widget_pause_shape else R.drawable.brink_widget_play,
            )
            setContentDescription(
                R.id.widget_play,
                context.getString(
                    when {
                        state.phase == BrinkWidgetPhase.Restoring -> R.string.brink_ui_library_restoring_896307
                        state.episodeId == null -> R.string.brink_ui_open_brink_e18465
                        state.pause -> R.string.brink_ui_pause_podcast_c5e314
                        state.phase == BrinkWidgetPhase.Error -> R.string.brink_ui_retry_playback_090c88
                        else -> R.string.brink_ui_play_podcast_94aeb8
                    },
                ),
            )
            setTransportEnabled(R.id.widget_play, state.phase != BrinkWidgetPhase.Restoring)

            if (compact) {
                setOnClickPendingIntent(R.id.widget_root, playIntent)
                setOnClickPendingIntent(R.id.widget_art, playIntent)
                setOnClickPendingIntent(R.id.widget_play, playIntent)
                setViewVisibility(R.id.widget_play, if (state.episodeId != null && state.phase != BrinkWidgetPhase.Restoring) View.VISIBLE else View.GONE)
                return@apply
            }

            setOnClickPendingIntent(R.id.widget_root, open)
            setOnClickPendingIntent(R.id.widget_art, open)
            setOnClickPendingIntent(R.id.widget_play, playIntent)
            setOnClickPendingIntent(R.id.widget_title, open)
            setOnClickPendingIntent(R.id.widget_detail, open)
            listOf(R.id.widget_back to BrinkWidgetAction.Back, R.id.widget_forward to BrinkWidgetAction.Forward).forEach { (view, action) ->
                setTransportEnabled(view, state.enabled)
                setOnClickPendingIntent(view, BrinkWidgetIntents.action(context, id, action))
            }

            if (!tall) {
                val hasEpisode = state.episodeId != null && state.phase != BrinkWidgetPhase.Restoring
                setViewVisibility(R.id.widget_controls, if (hasEpisode) View.VISIBLE else View.GONE)
                setViewVisibility(R.id.widget_empty, if (hasEpisode) View.GONE else View.VISIBLE)
                setTextViewText(
                    R.id.widget_title,
                    if (state.phase == BrinkWidgetPhase.Restoring) context.getString(R.string.brink_ui_restoring_your_library_61bde3)
                    else context.getString(R.string.brink_widget_no_episode),
                )
                setTextViewText(
                    R.id.widget_detail,
                    context.getString(R.string.brink_ui_choose_an_episode_in_brink_906343),
                )
            } else {
                setTextViewText(
                    R.id.widget_title,
                    if (state.episodeId != null) state.title else context.getString(R.string.brink_widget_no_episode),
                )
                val detail = when {
                    state.phase == BrinkWidgetPhase.Restoring -> context.getString(R.string.brink_ui_restoring_your_library_61bde3)
                    state.phase == BrinkWidgetPhase.Buffering -> context.getString(R.string.brink_ui_loading_audio_011ae4)
                    state.phase == BrinkWidgetPhase.Error -> state.detail(context)
                    state.episodeId != null && state.durationMs > 0 -> timeLeft(context, state.positionMs, state.durationMs)
                    state.episodeId != null -> state.showTitle
                    else -> ""
                }
                setTextViewText(R.id.widget_detail, detail)
                bindQueue(context, id, state.upcoming, palette, emptyMap())
            }
        }
    }
}
