@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.AnchoredDraggableDefaults
import androidx.compose.foundation.gestures.AnchoredDraggableState
import androidx.compose.foundation.gestures.DraggableAnchors
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.anchoredDraggable
import androidx.compose.foundation.gestures.animateTo
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * One swipe tray button. The first action on each side also runs on a full swipe. A [dismisses] action removes the
 * row (archive): the row stays swiped away until the list drops it instead of springing back first.
 */
internal data class BrinkSwipeAction(val label: String, val icon: ImageVector, val dismisses: Boolean = false, val run: () -> Unit)

internal enum class BrinkSwipeTray { EndCommit, EndOpen, Closed, StartOpen, StartCommit }

internal object BrinkSwipeTrayPolicy {
    /** Anchors in drag pixels: trays open to their button width; a full swipe commits the primary action. */
    fun anchors(width: Float, buttonWidth: Float, leading: Int, trailing: Int): Map<BrinkSwipeTray, Float> = buildMap {
        put(BrinkSwipeTray.Closed, 0f)
        if (width <= 0f) return@buildMap
        if (leading > 0) { put(BrinkSwipeTray.StartOpen, (buttonWidth * leading).coerceAtMost(width * .6f)); put(BrinkSwipeTray.StartCommit, width) }
        if (trailing > 0) { put(BrinkSwipeTray.EndOpen, -(buttonWidth * trailing).coerceAtMost(width * .6f)); put(BrinkSwipeTray.EndCommit, -width) }
    }
}

/** Native horizontal drag arbitration; transient gesture state is never restored as an action.
 * The row content keeps one composition structure whether or not swiping is enabled: toggling it
 * (connection, bulk work, selection, an Up Next drag) must not rebuild the row and drop its state. */
@Composable
internal fun BrinkEpisodeSwipe(enabled: Boolean, episodeId: String, epoch: Long,
    leading: List<BrinkSwipeAction>, trailing: List<BrinkSwipeAction>, shape: Shape = RectangleShape,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    content: @Composable () -> Unit) {
    val active = enabled && (leading.isNotEmpty() || trailing.isNotEmpty())
    key(episodeId, epoch) {
        val feedback = LocalBrinkFeedback.current
        val settle = MaterialTheme.motionScheme.fastSpatialSpec<Float>()
        val density = LocalDensity.current
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val latestLeading by rememberUpdatedState(leading)
        val latestTrailing by rememberUpdatedState(trailing)
        // Intentionally remember, not rememberSaveable: a completed gesture must not run again after
        // process restoration/rotation or in another library generation.
        val state = remember { AnchoredDraggableState(BrinkSwipeTray.Closed) }
        val scope = rememberCoroutineScope()
        val buttonWidth = with(density) { 84.dp.toPx() }
        // Width arrives from layout and is read only by derived state and anchor updates, so a newly
        // placed row is not composed a second time just to learn its width.
        var width by remember { mutableFloatStateOf(0f) }
        fun applyAnchors() {
            val anchors = BrinkSwipeTrayPolicy.anchors(width, buttonWidth, latestLeading.size, latestTrailing.size)
            state.updateAnchors(DraggableAnchors { anchors.forEach { (value, position) -> value at position } })
        }
        LaunchedEffect(leading.size, trailing.size, buttonWidth) { applyAnchors() }
        // Archiving waits for its write before the row leaves the list. Closing at once sprang the row back, then
        // the bulk-work flag disabled every row, then the row vanished. A dismissing row stays out of view instead;
        // if the list keeps it (the write failed or was refused), it comes back after a few seconds.
        var dismissing by remember { mutableStateOf(false) }
        LaunchedEffect(dismissing) {
            if (!dismissing) return@LaunchedEffect
            kotlinx.coroutines.delay(4_000)
            dismissing = false
            state.animateTo(BrinkSwipeTray.Closed, settle)
        }
        LaunchedEffect(active) {
            if (!active && !dismissing && state.currentValue != BrinkSwipeTray.Closed) state.animateTo(BrinkSwipeTray.Closed, settle)
        }
        fun close() { scope.launch { state.animateTo(BrinkSwipeTray.Closed, settle) } }
        fun run(action: BrinkSwipeAction) {
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) { close(); return }
            feedback(BrinkHaptic.Confirm); action.run()
            if (!action.dismisses) { close(); return }
            dismissing = true
            val out = if (action in latestLeading) BrinkSwipeTray.StartCommit else BrinkSwipeTray.EndCommit
            if (state.currentValue != out) scope.launch { state.animateTo(out, settle) }
        }
        LaunchedEffect(state.settledValue) {
            if (dismissing) return@LaunchedEffect
            when (state.settledValue) {
                BrinkSwipeTray.StartCommit -> latestLeading.firstOrNull()?.let(::run) ?: close()
                BrinkSwipeTray.EndCommit -> latestTrailing.firstOrNull()?.let(::run) ?: close()
                else -> Unit
            }
        }
        val side by remember(state) {
            derivedStateOf {
                val offset = state.offset
                when { offset > 0f -> 1; offset < 0f -> -1; else -> 0 }
            }
        }
        val full by remember(state) { derivedStateOf { kotlin.math.abs(state.offset) > width * .6f } }
        Box(Modifier.fillMaxWidth().onSizeChanged {
            val next = it.width.toFloat()
            if (next != width) { width = next; applyAnchors() }
        }.semantics {
            if (active) customActions = (leading + trailing).map { action ->
                CustomAccessibilityAction(action.label) { feedback(BrinkHaptic.Confirm); action.run(); true }
            }
        }) {
            // Tray buttons sit behind the row; leading actions on the start edge, trailing on the end.
            val showingLeading = side > 0
            val actions = if (showingLeading) leading else trailing
            // A dismissing row keeps its tray behind it while bulk work disables swiping, rather than leaving a gap.
            if ((active || dismissing) && side != 0 && actions.isNotEmpty()) Row(Modifier.matchParentSize().clip(shape)
                .background(if (showingLeading) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh),
                horizontalArrangement = if (showingLeading) Arrangement.Start else Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                (if (full) actions.take(1) else actions).forEach { action ->
                    val ink = if (showingLeading) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurface
                    TextButton(onClick = { run(action) }, modifier = Modifier.width(84.dp).fillMaxHeight(),
                        colors = ButtonDefaults.textButtonColors(contentColor = ink)) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Icon(action.icon, null)
                            Text(brinkUiLabel(action.label), style = MaterialTheme.typography.labelSmall, maxLines = 2)
                        }
                    }
                }
            }
            Box(Modifier.fillMaxWidth()
                .offset {
                    val offset = state.offset.takeUnless(Float::isNaN) ?: 0f
                    IntOffset((if (rtl) -offset else offset).roundToInt(), 0)
                }
                .anchoredDraggable(state = state, reverseDirection = rtl, orientation = Orientation.Horizontal, enabled = active,
                    flingBehavior = AnchoredDraggableDefaults.flingBehavior(state,
                        positionalThreshold = { distance -> distance * .5f }, animationSpec = settle))
                .then(if (active) Modifier.background(containerColor, shape) else Modifier)) { content() }
        }
    }
}
