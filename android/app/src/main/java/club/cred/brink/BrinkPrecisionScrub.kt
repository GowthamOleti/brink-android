package club.cred.brink

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.pow

/** Full sensitivity across the touch target, then halve the rate every 36 dp. */
internal fun brinkScrubRate(distanceDp: Float): Float =
    2f.pow(-((abs(distanceDp) - 24f) / 36f).coerceIn(0f, 5f))

/** Integrate each horizontal movement once. Moving vertically never remaps the travelled distance. */
internal class BrinkPrecisionScrub(start: Float, private val chapters: BrinkChapterScrub) {
    private var raw = start.toDouble().coerceIn(0.0, 1.0)
    var fraction = raw.toFloat()
        private set
    var held: Long? = null
        private set
    var rate = 1f
        private set

    fun move(delta: Float, distanceDp: Float) {
        val nextRate = brinkScrubRate(distanceDp)
        // Retain the physical distance already travelled inside a magnet when sensitivity changes.
        if (held != null && rate != nextRate) raw = fraction + (raw - fraction) * nextRate / rate
        rate = nextRate
        if (delta == 0f) return
        raw = (raw + delta.toDouble() * rate).coerceIn(0.0, 1.0)
        held = chapters.magnet(raw.toFloat(), held, rate)
        fraction = held?.let { (it.toDouble() / checkNotNull(chapters.timeline.durationMs)).toFloat() } ?: raw.toFloat()
    }
}

@Composable
internal fun Modifier.precisionScrub(
    episodeId: String,
    durationMs: Long,
    trackWidth: Int,
    chapters: BrinkChapterScrub,
    current: () -> Float,
    preview: (BrinkPrecisionScrub) -> Unit,
    finish: (Boolean) -> Unit,
): Modifier {
    if (durationMs <= 0 || trackWidth <= 0) return this
    val position by rememberUpdatedState(current)
    val latestChapters by rememberUpdatedState(chapters)
    val width by rememberUpdatedState(trackWidth)
    val update by rememberUpdatedState(preview)
    val end by rememberUpdatedState(finish)
    val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
    return pointerInput(episodeId, durationMs, rtl) {
        awaitEachGesture {
            // Leave taps and accessibility actions to the Material slider. Claim a drag before
            // the slider, enclosing scroll container or player dismissal sees its first move.
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.isConsumed) return@awaitEachGesture
            val track = width.toFloat()
            val inset = (size.width - track) / 2f
            val x = (down.position.x - inset) / track
            val touched = (if (rtl) 1f - x else x).coerceIn(0f, 1f)
            val initial = position()
            val onThumb = abs(touched - initial) * track <= 18.dp.toPx()
            var drag: BrinkPrecisionScrub? = null
            var commit = false
            var moved = false
            try {
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    if (!change.pressed) {
                        if (drag != null) change.consume()
                        commit = moved
                        break
                    }
                    val delta = change.position - down.position
                    val first = drag == null
                    if (first) {
                        if (delta.getDistance() < viewConfiguration.touchSlop) continue
                        // A vertical pull elsewhere in the player still scrolls or collapses it.
                        if (!onThumb && abs(delta.y) > abs(delta.x)) break
                        drag = BrinkPrecisionScrub(if (onThumb) initial else touched, latestChapters)
                    }
                    change.consume()
                    val dx = when {
                        !first -> change.position.x - change.previousPosition.x
                        abs(delta.y) > abs(delta.x) -> 0f
                        else -> delta.x
                    }
                    val verticalDp = (change.position.y - size.height / 2f) / density
                    val gesture = checkNotNull(drag)
                    if (dx != 0f) moved = true
                    gesture.move((if (rtl) -dx else dx) / track, verticalDp)
                    update(gesture)
                }
            } finally {
                if (drag != null) end(commit)
            }
        }
    }
}
