package club.cred.brink

import androidx.compose.ui.unit.dp
import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp

@Stable
internal class BrinkPlayerZoomAnchor {
    private var expanded: LayoutCoordinates? = null
    private var compact: LayoutCoordinates? = null

    fun Modifier.zoomAnchor(isCompact: Boolean = false): Modifier = onPlaced {
        if (isCompact) compact = it else expanded = it
    }

    fun bounds(isCompact: Boolean): Rect? {
        val coordinates = (if (isCompact) compact else expanded)?.takeIf { it.isAttached } ?: return null
        // The mini-player is in the activity and the full player is in a dialog.
        // Screen coordinates put both layouts in the same coordinate space.
        val start = coordinates.localToScreen(Offset.Zero)
        val end = coordinates.localToScreen(Offset(coordinates.size.width.toFloat(), coordinates.size.height.toFloat()))
        if (!start.isFinite || !end.isFinite || start.x >= end.x || start.y >= end.y) return null
        return Rect(start, end)
    }
}

/** Hand off the entire departing player surface before the clip reaches the compact strip. */
internal fun brinkPlayerZoomAlpha(fraction: Float): Float =
    ((fraction - .55f) / (.85f - .55f)).coerceIn(0f, 1f)

/** Zoom the laid-out page as a layer. Its controls and scroll viewport keep their final sizes. */
internal fun Modifier.brinkPlayerZoom(
    source: () -> Rect?,
    destinationOrigin: () -> Offset,
    progress: () -> Float,
    poster: Boolean = false,
): Modifier = graphicsLayer {
    val fraction = progress().coerceIn(0f, 1f)
    if (fraction == 1f) return@graphicsLayer

    // Fade the sheet and its contents together. Per-draw alpha exposes the controls layered
    // over the shrinking sheet, and fading the controls alone leaves an oversized plate.
    alpha = if (poster) (fraction / .38f).coerceIn(0f, 1f) else brinkPlayerZoomAlpha(fraction)
    if (alpha == 0f) return@graphicsLayer

    val origin = destinationOrigin()
    if (!origin.isFinite) {
        alpha = 0f
        return@graphicsLayer
    }

    val anchor = source()?.translate(-origin)
    if (anchor == null || !Rect(Offset.Zero, size).contains(anchor.center)) return@graphicsLayer

    val pageCenter = size.center
    // Keep the player content proportional as the capsule opens vertically.
    val scale = lerp(anchor.width / size.width, 1f, fraction)
    scaleX = scale
    scaleY = scale
    translationX = lerp(anchor.center.x - pageCenter.x, 0f, fraction)
    translationY = lerp(anchor.center.y - pageCenter.y, 0f, fraction)

    val halfHeight = (lerp(anchor.height, size.height, fraction) / (2f * scale)).coerceAtMost(pageCenter.y)
    val radius = ((if (poster) 48.dp.toPx() else anchor.minDimension) * (1f - fraction) / (2f * scale)).coerceAtMost(halfHeight)
    shape = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
            Outline.Rounded(RoundRect(0f, pageCenter.y - halfHeight, size.width, pageCenter.y + halfHeight,
                CornerRadius(radius)))
    }
    clip = true
}

// A one-shot screen-space anchor, never persisted across activity recreation.
internal class BrinkPosterLaunch {
    var pending: Rect? = null
    var source: Rect? = null
}

internal val LocalBrinkPosterLaunch = androidx.compose.runtime.staticCompositionLocalOf<BrinkPosterLaunch?> { null }

@androidx.compose.runtime.Composable
internal fun rememberEpisodeOrigin(): BrinkEpisodeOrigin {
    val host = LocalBrinkPosterLaunch.current.takeIf { rememberBrinkDeviceProfile().decorativeEffects }
    return androidx.compose.runtime.remember(host) { BrinkEpisodeOrigin(host) }
}

internal class BrinkEpisodeOrigin(private val host: BrinkPosterLaunch?) {
    private val anchor = host?.let { BrinkPlayerZoomAnchor() }
    val modifier = anchor?.run { Modifier.zoomAnchor() } ?: Modifier

    fun open(action: () -> Unit) {
        // Only a navigation triggered by this tap may consume the bounds.
        host?.pending = anchor?.bounds(false)
        try {
            action()
        } finally {
            host?.pending = null
        }
    }
}
