@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import kotlin.math.roundToInt

/** Preserve the chosen density as the usable pane grows. Bound the number of live covers per row. */
internal fun BrinkLibraryLayout.columnsForPane(availableDp: Float): Int {
    if (this == BrinkLibraryLayout.List) return 1
    return (availableDp.coerceIn(360f, 900f) * columns / 360f).toInt()
}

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
    anchorMoves: BrinkGridAnchorMoves,
    layout: BrinkLibraryLayout,
    availableDp: Float,
    enabled: Boolean,
    resize: (BrinkLibraryLayout) -> Unit,
): Modifier {
    if (!enabled) return this
    // Keep the same pointer handler alive through both snaps of a single pinch.
    val currentLayout by rememberUpdatedState(layout)
    val onResize by rememberUpdatedState(resize)
    return pointerInput(grid, anchorMoves, availableDp) {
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
                                    next.columnsForPane(availableDp) - info.mainAxisItemSpacing
                                val offset = ((width - anchor.size.height) / 2 - anchor.offset.y).roundToInt()
                                if (anchor.index != grid.firstVisibleItemIndex || offset != grid.firstVisibleItemScrollOffset) {
                                    anchorMoves.revision++
                                    grid.requestScrollToItem(anchor.index, offset)
                                }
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
