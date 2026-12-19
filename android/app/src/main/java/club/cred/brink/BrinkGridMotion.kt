@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlin.math.abs

/** requestScrollToItem clears the lazy grid's placement history during an anchored pinch. */
internal class BrinkGridAnchorMoves { var revision = 0 }

private class GridCardPlacement {
    var revision = 0
    var position = Offset.Zero
    var size = IntSize.Zero
    val delta = Animatable(Rect.Zero, Rect.VectorConverter)
}

// An interrupted resize starts at the bounds still on screen. Ordinary scroll and sort
// offsets belong to LazyGrid, which accounts for scroll consumption in animateItem.
internal fun brinkGridResizeDelta(previous: IntSize, next: IntSize, offset: Offset, running: Rect): Rect {
    val x = offset.x + running.left
    val y = offset.y + running.top
    return Rect(x, y, x + previous.width - next.width + running.width,
        y + previous.height - next.height + running.height)
}

@Composable
internal fun Modifier.brinkAnimateGridItem(scope: LazyGridItemScope, anchor: BrinkGridAnchorMoves? = null): Modifier {
    if (rememberBrinkDeviceProfile().calmMotion) return this
    val motion = MaterialTheme.motionScheme
    val placement = remember { GridCardPlacement() }
    val jobs = rememberCoroutineScope()
    val spring = motion.defaultSpatialSpec<Rect>()
    val item = with(scope) {
        this@brinkAnimateGridItem.animateItem(fadeInSpec = motion.defaultEffectsSpec(),
            placementSpec = motion.defaultSpatialSpec(), fadeOutSpec = motion.defaultEffectsSpec())
    }
    return item.onPlaced { coordinates ->
        val size = coordinates.size
        val position = if (anchor == null) Offset.Zero else coordinates.positionInParent()
        val revision = anchor?.revision ?: 0
        val old = placement.size
        // Equal columns can differ by a rounding pixel when the grid splits the available width.
        if (old != IntSize.Zero && (abs(size.width - old.width) > 1 || abs(size.height - old.height) > 1)) {
            val offset = if (revision == placement.revision) Offset.Zero else placement.position - position
            val delta = brinkGridResizeDelta(old, size, offset, placement.delta.value)
            jobs.launch(start = CoroutineStart.UNDISPATCHED) {
                placement.delta.snapTo(delta)
                placement.delta.animateTo(Rect.Zero, spring)
            }
        }
        placement.size = size
        placement.position = position
        placement.revision = revision
    }.graphicsLayer {
        val delta = placement.delta.value
        transformOrigin = TransformOrigin(0f, 0f)
        scaleX = (1f + delta.width / size.width.coerceAtLeast(1f)).coerceAtLeast(0f)
        scaleY = (1f + delta.height / size.height.coerceAtLeast(1f)).coerceAtLeast(0f)
        translationX = delta.left
        translationY = delta.top
    }
}
