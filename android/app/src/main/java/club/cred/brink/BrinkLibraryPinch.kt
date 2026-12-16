@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.unit.Dp
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

/** A new detent starts at the last snap, so a small reversal won't chatter. */
internal class LibraryPinch(private var layout: BrinkLibraryLayout, private val slop: Float) {
    private var baseline = 0f

    fun move(span: Float): BrinkLibraryLayout? {
        if (baseline == 0f) baseline = span
        val threshold = maxOf(slop * 2, baseline * .2f)
        val columns = when {
            span >= baseline + threshold -> layout.columns - 1
            span <= baseline - threshold -> layout.columns + 1
            else -> return null
        }
        baseline = span
        if (columns !in 2..4) return null
        layout = BrinkLibraryLayout.entries.first { it.columns == columns }
        return layout
    }
}

@Composable
internal fun Modifier.libraryPinch(
    grid: LazyGridState,
    layout: BrinkLibraryLayout,
    enabled: Boolean,
    resize: (BrinkLibraryLayout) -> Unit,
): Modifier {
    if (!enabled) return this
    // Keep the same pointer handler alive through both snaps of a single pinch.
    val currentLayout by rememberUpdatedState(layout)
    val onResize by rememberUpdatedState(resize)
    return pointerInput(grid) {
        val gutter = BrinkSpacing.space200.toPx()
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var pinch: LibraryPinch? = null
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val changes = event.changes
                if (pinch != null && changes.count { it.pressed } != 2) {
                    changes.forEach { it.consume() }
                    return@awaitEachGesture
                }
                if (changes.size == 2 && changes.all { it.pressed }) {
                    val a = changes[0].position
                    val b = changes[1].position
                    val center = (a + b) / 2f
                    val info = grid.layoutInfo
                    val focus = center - Offset(gutter, info.beforeContentPadding.toFloat())
                    if (pinch == null) {
                        if (info.visibleItemsInfo.none { it.contentType == "library-tile" &&
                                focus.y in it.offset.y.toFloat()..(it.offset.y + it.size.height).toFloat() + info.mainAxisItemSpacing }) {
                            return@awaitEachGesture
                        }
                        pinch = LibraryPinch(currentLayout, viewConfiguration.touchSlop)
                    }
                    pinch.move((a - b).getDistance())?.let { next ->
                        // Keep the nearest cover at the same height when rows rewrap deep in a library.
                        if (grid.firstVisibleItemIndex > 0) {
                            val anchor = info.visibleItemsInfo.asSequence().filter { it.contentType == "library-tile" }
                                .minByOrNull {
                                    val dx = it.offset.x + it.size.width / 2f - focus.x
                                    val dy = it.offset.y + it.size.height / 2f - focus.y
                                    dx * dx + dy * dy
                                }
                            if (anchor != null) {
                                val width = (info.viewportSize.width - 2 * gutter + info.mainAxisItemSpacing) /
                                    next.columns - info.mainAxisItemSpacing
                                grid.requestScrollToItem(anchor.index, ((width - anchor.size.height) / 2 - anchor.offset.y).roundToInt())
                            }
                        }
                        onResize(next)
                    }
                }
                // Claim only multi-touch, including the final up so it cannot open a show.
                if (pinch != null) changes.forEach { it.consume() }
            } while (changes.any { it.pressed })
        }
    }
}

private class TilePlacement {
    var previous = Offset.Zero
    var width = 0
    val translation = Animatable(Offset.Zero, Offset.VectorConverter)
}

// Anchoring with requestScrollToItem resets LazyGrid's placement animator. Track only composed
// covers and animate the change in position on resize, never the movement from normal scrolling.
@Composable
internal fun Modifier.libraryTileResize(animatedWidth: State<Dp>, target: Dp): Modifier {
    val placement = remember { TilePlacement() }
    val scope = rememberCoroutineScope()
    val spring = MaterialTheme.motionScheme.defaultSpatialSpec<Offset>()
    return onPlaced { coordinates ->
        val position = coordinates.positionInParent()
        val width = coordinates.size.width
        if (placement.width > 0 && placement.width != width) {
            val delta = placement.previous - position + placement.translation.value
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                placement.translation.snapTo(delta)
                placement.translation.animateTo(Offset.Zero, spring)
            }
        }
        placement.previous = position
        placement.width = width
    }.graphicsLayer {
        transformOrigin = TransformOrigin(0f, 0f)
        val scale = if (target.value > 0f) animatedWidth.value / target else 1f
        scaleX = scale
        scaleY = scale
        translationX = placement.translation.value.x
        translationY = placement.translation.value.y
    }
}
