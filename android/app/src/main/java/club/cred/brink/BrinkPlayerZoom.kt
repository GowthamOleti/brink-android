package club.cred.brink

import androidx.compose.runtime.Stable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.geometry.isFinite
import androidx.compose.ui.graphics.CompositingStrategy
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

/** Zoom the laid-out page as a layer. Its controls and scroll viewport keep their final sizes. */
internal fun Modifier.brinkPlayerZoom(
    source: () -> Rect?,
    destinationOrigin: () -> Offset,
    progress: () -> Float,
): Modifier = graphicsLayer {
    val fraction = progress().coerceIn(0f, 1f)
    if (fraction == 1f) return@graphicsLayer

    compositingStrategy = CompositingStrategy.ModulateAlpha
    if (fraction == 0f) {
        alpha = 0f
        return@graphicsLayer
    }

    val origin = destinationOrigin()
    if (!origin.isFinite) {
        alpha = 0f
        return@graphicsLayer
    }

    val anchor = source()?.translate(-origin)
    if (anchor == null || !Rect(Offset.Zero, size).contains(anchor.center)) {
        alpha = fraction
        return@graphicsLayer
    }

    val pageCenter = size.center
    // Keep the player content proportional as the capsule opens vertically.
    val scale = lerp(anchor.width / size.width, 1f, fraction)
    scaleX = scale
    scaleY = scale
    translationX = lerp(anchor.center.x - pageCenter.x, 0f, fraction)
    translationY = lerp(anchor.center.y - pageCenter.y, 0f, fraction)
    alpha = (fraction / .18f).coerceAtMost(1f)

    val halfHeight = (lerp(anchor.height, size.height, fraction) / (2f * scale)).coerceAtMost(pageCenter.y)
    val radius = (anchor.minDimension * (1f - fraction) / (2f * scale)).coerceAtMost(halfHeight)
    shape = object : Shape {
        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
            Outline.Rounded(RoundRect(0f, pageCenter.y - halfHeight, size.width, pageCenter.y + halfHeight,
                CornerRadius(radius)))
    }
    clip = true
}
