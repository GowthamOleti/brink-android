@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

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
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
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
internal data class BrinkSwipeAction(val label: String, val icon: ImageVector, val dismisses: Boolean = false, val allowFullSwipe: Boolean = true, val run: () -> Unit)

internal enum class BrinkSwipeTray { EndCommit, EndOpen, Closed, StartOpen, StartCommit }

internal object BrinkSwipeTrayPolicy {
    /** Share of the row width a drag must pass before releasing commits the first action. */
    const val FULL = .6f

    // Round down before Compose measures each button so their combined width fits the open anchor.
    fun actionWidth(width: Float, preferred: Float, count: Int): Int =
        minOf(preferred, width * FULL / count).toInt()

    // At the default type size a two-line label needs about 68dp including button padding.
    fun fitsLabels(actionWidthDp: Float, fontScale: Float): Boolean = actionWidthDp >= 68f * fontScale

    /** Anchors in drag pixels: trays open to their button width; a full swipe commits the primary action. */
    fun anchors(width: Float, buttonWidth: Float, leading: Int, trailing: Int,
        leadingFull: Boolean = true, trailingFull: Boolean = true): Map<BrinkSwipeTray, Float> = buildMap {
        put(BrinkSwipeTray.Closed, 0f)
        if (width <= 0f) return@buildMap
        if (leading > 0) {
            put(BrinkSwipeTray.StartOpen, (buttonWidth * leading).coerceAtMost(width * FULL))
            if (leadingFull) put(BrinkSwipeTray.StartCommit, width)
        }
        if (trailing > 0) {
            put(BrinkSwipeTray.EndOpen, -(buttonWidth * trailing).coerceAtMost(width * FULL))
            if (trailingFull) put(BrinkSwipeTray.EndCommit, -width)
        }
    }
}

/** Native horizontal drag arbitration; transient gesture state is never restored as an action.
 * The row content keeps one composition structure whether or not swiping is enabled: toggling it
 * (connection, bulk work, selection, an Up Next drag) must not rebuild the row and drop its state. */
@Composable
internal fun BrinkEpisodeSwipe(enabled: Boolean, episodeId: String, epoch: Long,
    leading: List<BrinkSwipeAction>, trailing: List<BrinkSwipeAction>, shape: Shape = RectangleShape,
    containerColor: Color = Color.Transparent,
    announceActions: Boolean = true,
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
        val leadingFull = leading.firstOrNull()?.allowFullSwipe == true
        val trailingFull = trailing.firstOrNull()?.allowFullSwipe == true
        fun applyAnchors() {
            val anchors = BrinkSwipeTrayPolicy.anchors(width, buttonWidth, latestLeading.size, latestTrailing.size,
                leadingFull = latestLeading.firstOrNull()?.allowFullSwipe == true,
                trailingFull = latestTrailing.firstOrNull()?.allowFullSwipe == true)
            state.updateAnchors(DraggableAnchors { anchors.forEach { (value, position) -> value at position } })
        }
        LaunchedEffect(leading.size, trailing.size, leadingFull, trailingFull, buttonWidth) { applyAnchors() }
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
        // A quick flick past the open tray settled on the commit anchor and ran the first action, though the row never
        // reached the full-swipe point where the tray shows it will (a 400 px flick moved an Up Next episode to the
        // end). Only a drag past that point commits; a flick opens the tray.
        var dragging by remember { mutableStateOf(false) }
        var draggedFull by remember { mutableStateOf(false) }
        val drags = remember { MutableInteractionSource() }
        LaunchedEffect(drags) {
            drags.interactions.collect { interaction ->
                when (interaction) {
                    is DragInteraction.Start -> {
                        dragging = true
                        draggedFull = width > 0f && !state.offset.isNaN() &&
                            kotlin.math.abs(state.offset) > width * BrinkSwipeTrayPolicy.FULL
                    }
                    // Where the finger lifted, before any fling: the fling's own travel doesn't count.
                    is DragInteraction.Stop -> {
                        if (width > 0f && !state.offset.isNaN() &&
                            kotlin.math.abs(state.offset) > width * BrinkSwipeTrayPolicy.FULL) {
                            draggedFull = true
                        }
                        dragging = false
                    }
                    is DragInteraction.Cancel -> { dragging = false; draggedFull = false }
                }
            }
        }
        LaunchedEffect(state, width) {
            snapshotFlow { state.offset }.collect { offset ->
                if (dragging && width > 0f && !offset.isNaN()) {
                    draggedFull = kotlin.math.abs(offset) > width * BrinkSwipeTrayPolicy.FULL
                }
            }
        }
        LaunchedEffect(state.settledValue) {
            if (dismissing) return@LaunchedEffect
            val commit = state.settledValue == BrinkSwipeTray.StartCommit || state.settledValue == BrinkSwipeTray.EndCommit
            if (commit && !draggedFull) kotlinx.coroutines.yield()
            if (commit && !draggedFull) {
                val open = if (state.settledValue == BrinkSwipeTray.StartCommit) BrinkSwipeTray.StartOpen else BrinkSwipeTray.EndOpen
                state.animateTo(open, settle)
                return@LaunchedEffect
            }
            draggedFull = false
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
        val full by remember(state) { derivedStateOf { kotlin.math.abs(state.offset) > width * BrinkSwipeTrayPolicy.FULL } }
        val labelContext = androidx.compose.ui.platform.LocalContext.current
        Box(Modifier.fillMaxWidth().onSizeChanged {
            val next = it.width.toFloat()
            if (next != width) { width = next; applyAnchors() }
        }.then(if (!announceActions) Modifier else Modifier.semantics {
            if (active) customActions = (leading + trailing).map { action ->
                CustomAccessibilityAction(brinkUiLabel(labelContext, action.label)) { feedback(BrinkHaptic.Confirm); action.run(); true }
            }
        })) {
            // Tray buttons sit behind the row; leading actions on the start edge, trailing on the end.
            val showingLeading = side > 0
            val actions = if (showingLeading) leading else trailing
            // A dismissing row keeps its tray behind it while bulk work disables swiping, rather than leaving a gap.
            if ((active || dismissing) && side != 0 && actions.isNotEmpty()) Row(Modifier.matchParentSize().clip(shape)
                .drawWithContent {
                    // Expose only the actions the drag has uncovered, even for a transparent or inset row.
                    val reveal = kotlin.math.abs(state.offset).coerceIn(0f, size.width)
                    val left = if (showingLeading != rtl) 0f else size.width - reveal
                    clipRect(left = left, right = left + reveal) { this@drawWithContent.drawContent() }
                },
                horizontalArrangement = if (showingLeading) Arrangement.Start else Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                val visible = if (full && (if (showingLeading) leadingFull else trailingFull)) actions.take(1) else actions
                val actionWidth = with(density) {
                    BrinkSwipeTrayPolicy.actionWidth(width, buttonWidth, visible.size).toDp()
                }
                val colors = MaterialTheme.colorScheme
                visible.forEachIndexed { index, action ->
                    val primary = index == 0
                    val shapes = when {
                        visible.size == 1 -> ButtonDefaults.shapes()
                        primary -> ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape,
                            ButtonGroupDefaults.connectedLeadingButtonPressShape)
                        else -> ButtonDefaults.shapes(ButtonGroupDefaults.connectedTrailingButtonShape,
                            ButtonGroupDefaults.connectedTrailingButtonPressShape)
                    }
                    val label = brinkUiLabel(action.label)
                    val iconsOnly = !BrinkSwipeTrayPolicy.fitsLabels(actionWidth.value, density.fontScale)
                    val button: @Composable () -> Unit = {
                        FilledTonalButton(onClick = { run(action) }, shapes = shapes,
                            modifier = Modifier.width(actionWidth).fillMaxHeight().padding(horizontal = BrinkSpacing.space25, vertical = BrinkSpacing.space50),
                            contentPadding = PaddingValues(horizontal = BrinkSpacing.space25),
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = if (primary) colors.inverseSurface else colors.surfaceContainerHighest,
                                contentColor = if (primary) colors.inverseOnSurface else colors.onSurface,
                            )) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                                Icon(action.icon, if (iconsOnly) label else null)
                                if (!iconsOnly) Text(label, style = MaterialTheme.typography.labelSmallEmphasized,
                                    maxLines = 2, textAlign = TextAlign.Center)
                            }
                        }
                    }
                    if (iconsOnly) TooltipBox(
                        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
                        tooltip = { PlainTooltip { Text(label) } }, state = rememberTooltipState(),
                        content = button,
                    ) else button()
                }
            }
            Box(Modifier.fillMaxWidth()
                .offset {
                    val offset = state.offset.takeUnless(Float::isNaN) ?: 0f
                    IntOffset(offset.roundToInt(), 0) // offset already places relative to layout direction
                }
                .anchoredDraggable(state = state, reverseDirection = rtl, orientation = Orientation.Horizontal, enabled = active,
                    interactionSource = drags,
                    flingBehavior = AnchoredDraggableDefaults.flingBehavior(state,
                        positionalThreshold = { distance -> distance * .5f }, animationSpec = settle))
                .then(if (containerColor != Color.Transparent) Modifier.background(containerColor, shape) else Modifier)) { content() }
        }
    }
}
