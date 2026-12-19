package club.cred.brink

import androidx.compose.animation.core.animate
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.CoroutineScope
import androidx.compose.ui.unit.toSize
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal enum class PlayerPiece { Cover, Title, Transport }
internal val LocalPlayerPull = compositionLocalOf<BrinkPlayerPull?> { null }

internal fun brinkPullOpens(progress: Float, upwardDpPerSecond: Float): Boolean = when {
    upwardDpPerSecond < -750f -> false
    upwardDpPerSecond > 750f && progress >= .035f -> true
    else -> progress >= .38f
}

internal fun brinkPullTravel(height: Int, density: Float) = (height * .74f).coerceAtLeast(180f * density)

internal fun brinkPullFrame(start: Rect, end: Rect, progress: Float): Rect {
    val t = progress.coerceIn(0f, 1f)
    return Rect(lerp(start.left, end.left, t), lerp(start.top, end.top, t),
        lerp(start.right, end.right, t), lerp(start.bottom, end.bottom, t))
}

internal fun brinkPullEase(progress: Float, start: Float, end: Float): Float {
    val t = ((progress - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

// Use the page transform until the controls fade, then dock in the measured thumbnail.
internal fun brinkPullCover(mini: Rect, full: Rect, frame: Rect, screen: Size, progress: Float): Rect {
    val scale = frame.height / screen.height
    val center = frame.center + (full.center - screen.center) * scale
    val scaled = Rect(center - Offset(full.width, full.height) * (scale / 2f), full.size * scale)
    val travel = brinkPullEase(progress, .06f, .45f)
    return brinkPullFrame(mini, scaled, travel)
}

private class PullLayer(val layer: GraphicsLayer) {
    var bounds by mutableStateOf(Rect.Zero)
}

@Stable
internal class BrinkPlayerPull(private val settleSpec: FiniteAnimationSpec<Float>, private val onCollapsed: () -> Unit) {
    var miniBounds: Rect? = null
    private var miniColor = Color.Black
    var collapsing by mutableStateOf(false)
        private set
    var active by mutableStateOf(false)
        private set
    var fraction by mutableFloatStateOf(0f)
        private set
    var start = Rect.Zero
        private set
    private var startColor = Color.Black
    private var settle: Job? = null
    private val mini = mutableStateMapOf<PlayerPiece, PullLayer>()
    private var fullCover by mutableStateOf<PullLayer?>(null)

    fun reset() {
        settle?.cancel()
        settle = null
        active = false
        collapsing = false
        fraction = 0f
    }

    fun beginCollapse(): Boolean {
        if (active || settle?.isActive == true) return false
        start = miniBounds ?: return false
        startColor = miniColor
        fraction = 1f
        collapsing = true
        active = true
        return true
    }

    fun collapseTo(progress: Float) {
        if (collapsing) fraction = 1f - progress.coerceIn(0f, 1f)
    }

    fun finishCollapse(scope: CoroutineScope, close: Boolean, velocity: Float, feedback: () -> Unit) {
        if (!collapsing) return
        settleTo(scope, !close, -velocity) {
            if (close) {
                feedback()
                onCollapsed()
            }
        }
    }

    private fun settleTo(scope: CoroutineScope, expanded: Boolean, velocity: Float, finish: () -> Unit) {
        settle?.cancel()
        settle = scope.launch {
            animate(fraction, if (expanded) 1f else 0f,
                initialVelocity = velocity.coerceIn(-4f, 4f),
                animationSpec = settleSpec) { value, _ ->
                fraction = value.coerceIn(0f, 1f)
            }
            finish()
            active = false
            collapsing = false
            fraction = 0f
        }
    }

    fun gesture(modifier: Modifier, animatePull: Boolean, color: Color, onOpen: () -> Unit): Modifier = modifier.composed {
        val open by rememberUpdatedState(onOpen)
        val scope = rememberCoroutineScope()
        val view = LocalView.current
        SideEffect { miniColor = color }
        DisposableEffect(this@BrinkPlayerPull, animatePull) {
            onDispose { miniBounds = null; reset() }
        }
        onGloballyPositioned {
            val bounds = Rect(it.localToScreen(Offset.Zero), it.size.toSize())
            miniBounds = bounds.takeIf { animatePull && !it.isEmpty && it.topLeft.isFinite }
        }.pointerInput(this@BrinkPlayerPull, animatePull) {
            val velocity = VelocityTracker()
            var distance = 0f
            var travel = 1f
            var pulling = false
            fun release(cancelled: Boolean) {
                if (!pulling || (animatePull && !active)) return
                pulling = false
                val speed = if (cancelled) 0f else -velocity.calculateVelocity().y
                val expand = !cancelled && brinkPullOpens(distance / travel, speed / density)
                if (!active) {
                    if (expand) open()
                    return
                }
                settleTo(scope, expand, speed / travel) { if (expand) open() }
            }
            detectVerticalDragGestures(
                onDragStart = {
                    velocity.resetTracking()
                    pulling = false
                    travel = brinkPullTravel(view.height, density)
                    distance = 0f
                },
                onVerticalDrag = { change, delta ->
                    if (!pulling) {
                        if (delta >= 0f || active || settle?.isActive == true) return@detectVerticalDragGestures
                        velocity.addPosition(change.previousUptimeMillis, change.previousPosition)
                        pulling = true
                    }
                    velocity.addPosition(change.uptimeMillis, change.position)
                    distance = (distance - delta).coerceIn(0f, travel)
                    val bounds = miniBounds
                    if (distance > 0f && !active && bounds != null) {
                        start = bounds
                        startColor = miniColor
                        active = true
                    }
                    if (active) fraction = distance / travel
                },
                onDragCancel = { release(true) },
                onDragEnd = { release(false) },
            )
        }
    }

    @Composable
    fun capture(modifier: Modifier, piece: PlayerPiece, expanded: Boolean): Modifier {
        if (!active) return modifier
        val layer = rememberGraphicsLayer()
        val entry = remember(layer) { PullLayer(layer) }
        DisposableEffect(entry, piece, expanded) {
            if (expanded) fullCover = entry else mini[piece] = entry
            onDispose {
                if (expanded) {
                    if (fullCover === entry) fullCover = null
                } else if (mini[piece] === entry) mini.remove(piece)
            }
        }
        return modifier.onGloballyPositioned {
            val a = it.localToScreen(Offset.Zero)
            val b = it.localToScreen(Offset(it.size.width.toFloat(), it.size.height.toFloat()))
            if (a.isFinite && b.isFinite) entry.bounds = Rect(a, b)
        }.drawWithContent {
            // Replay the actual child above its scroll viewport. No bitmaps or extra artwork loads.
            layer.record { this@drawWithContent.drawContent() }
        }
    }

    fun overlay(modifier: Modifier, origin: () -> Offset, color: Color): Modifier {
        if (!active) return modifier
        val path = Path()
        val artworkPath = Path()
        return modifier.drawWithContent {
            val offset = origin()
            if (!offset.isFinite || size.isEmpty()) return@drawWithContent drawContent()
            val p = fraction
            val from = start.translate(-offset)
            val frame = brinkPullFrame(from, Rect(Offset.Zero, size), p)
            val radius = from.minDimension * .5f * (1f - p)
            path.reset()
            path.addRoundRect(RoundRect(frame, CornerRadius(radius)))
            clipPath(path) {
                drawRect(brinkArtworkBlend(startColor, color, brinkPullEase(p, .04f, .62f)))
                // Transform the whole full-player layout as one unit. Its controls never morph
                // into the much smaller, differently shaped mini playback button.
                val pageScale = frame.height / size.height
                withTransform({
                    translate(frame.center.x - size.center.x, frame.center.y - size.center.y)
                    scale(pageScale, pageScale, size.center)
                }) { this@drawWithContent.drawContent() }

                val source = mini[PlayerPiece.Cover]
                val target = fullCover
                val a = source?.bounds?.takeUnless { it.isEmpty }?.translate(-offset)
                val b = target?.bounds?.takeUnless { it.isEmpty }?.translate(-offset)
                if (a != null && b != null) {
                    val rect = brinkPullCover(a, b, frame, size, p)
                    val corner = a.minDimension * (13f / 44f) * (1f - brinkPullEase(p, .1f, .76f))
                    artworkPath.reset()
                    artworkPath.addRoundRect(RoundRect(rect, CornerRadius(corner)))
                    clipPath(artworkPath) {
                        // Keep the high-resolution cover until it is almost docked.
                        val detail = brinkPullEase(p, .02f, .13f)
                        if (detail < 1f) drawPart(source, rect, 1f)
                        drawPart(target, rect, detail, crop = true)
                    }
                } else if (b != null) {
                    drawPart(target, brinkPullCover(b, b, frame, size, 1f), brinkPullEase(p, .3f, .8f))
                } else if (a != null) {
                    drawPart(source, a, 1f - brinkPullEase(p, .05f, .32f))
                }
                // Reveal the actual mini layout at its measured size, without squashing the
                // title or moving the controls out of their slots on the final frame.
                for ((piece, entry) in mini) {
                    if (piece == PlayerPiece.Cover || entry.bounds.isEmpty) continue
                    val stop = if (piece == PlayerPiece.Title) .12f else .32f
                    val opacity = 1f - brinkPullEase(p, .035f, stop)
                    val rect = entry.bounds.translate(-offset)
                    drawPart(entry, rect, opacity)
                }
            }
        }
    }

    private fun DrawScope.drawPart(entry: PullLayer?, rect: Rect, opacity: Float, crop: Boolean = false) {
        val layer = entry?.layer ?: return
        if (opacity <= 0f || rect.isEmpty || layer.isReleased || layer.size.width == 0 || layer.size.height == 0) return
        val sx = rect.width / layer.size.width
        val sy = rect.height / layer.size.height
        val scale = if (crop) maxOf(sx, sy) else minOf(sx, sy)
        layer.alpha = opacity
        withTransform({
            translate(rect.center.x, rect.center.y)
            scale(scale, scale, Offset.Zero)
            translate(-layer.size.width / 2f, -layer.size.height / 2f)
        }) { drawLayer(layer) }
    }
}

@Composable
internal fun Modifier.playerPiece(piece: PlayerPiece, expanded: Boolean = false): Modifier =
    LocalPlayerPull.current?.capture(this, piece, expanded) ?: this

/** One distance for direct pulls and the unconsumed scroll after a list reaches its top. */
internal class PlayerCollapseDrag(
    val pull: BrinkPlayerPull?,
    val scope: CoroutineScope,
    val density: Float,
    val travel: Float,
    val feedback: () -> Unit,
    val dismiss: () -> Unit,
) : NestedScrollConnection {
    private var distance = 0f
    private var elastic = false
    private var closing = false
    private var rebound: Job? = null
    var translation by mutableFloatStateOf(0f)
        private set

    fun dragBy(dy: Float): Float {
        if (closing || dy == 0f) return 0f
        if (distance == 0f) {
            if (dy < 0f || pull?.active == true) return 0f
            rebound?.cancel()
            elastic = pull?.beginCollapse() == true
        }
        val before = distance
        distance = (distance + dy).coerceIn(0f, travel)
        if (elastic) {
            pull?.collapseTo(distance / travel)
            if (distance == 0f) pull?.reset()
        } else translation = distance
        return distance - before
    }

    fun release(speed: Float, cancelled: Boolean = false) {
        if (distance == 0f) return
        val progress = distance / travel
        val close = !cancelled && if (elastic) brinkPullOpens(progress, speed / density)
            else distance >= 80f * density || speed >= 900f * density
        distance = 0f
        if (elastic) {
            pull?.finishCollapse(scope, close, speed / travel, feedback)
        } else if (close) {
            closing = true
            feedback()
            dismiss()
        } else {
            rebound = scope.launch {
                animate(translation, 0f, animationSpec = spring()) { value, _ -> translation = value }
            }
        }
    }

    override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && distance > 0f && available.y < 0f)
            Offset(0f, dragBy(available.y)) else Offset.Zero

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset =
        if (source == NestedScrollSource.UserInput && available.y > 0f)
            Offset(0f, dragBy(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        if (distance == 0f) return Velocity.Zero
        release(available.y)
        return Velocity(0f, available.y)
    }
}

@Composable
internal fun Modifier.playerCollapse(onClose: () -> Unit): Modifier {
    val pull = LocalPlayerPull.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current.density
    val height = LocalView.current.height
    val close by rememberUpdatedState(onClose)
    val feedback by rememberUpdatedState(LocalBrinkFeedback.current)
    val drag = remember(pull, density, height) {
        PlayerCollapseDrag(pull, scope, density, brinkPullTravel(height, density),
            { feedback(BrinkHaptic.Selection) }, { close() })
    }
    DisposableEffect(drag) {
        onDispose { if (pull?.collapsing == true) pull.reset() }
    }
    return graphicsLayer { translationY = drag.translation }
        .nestedScroll(drag)
        .pointerInput(drag) {
            val tracker = VelocityTracker()
            var first = true
            detectVerticalDragGestures(
                onDragStart = { tracker.resetTracking(); first = true },
                onVerticalDrag = { change, dy ->
                    if (first) {
                        tracker.addPosition(change.previousUptimeMillis, change.previousPosition)
                        first = false
                    }
                    tracker.addPosition(change.uptimeMillis, change.position)
                    drag.dragBy(dy)
                },
                onDragEnd = { drag.release(tracker.calculateVelocity().y) },
                onDragCancel = { drag.release(0f, cancelled = true) },
            )
        }
}
