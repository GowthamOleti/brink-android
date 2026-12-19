package club.cred.brink

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitLongPressOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private class QueueDrag(val playing: String, val drop: (Episode) -> Unit) {
    var host: LayoutCoordinates? = null
    var player: LayoutCoordinates? = null
    var point by mutableStateOf(Offset.Zero)
    var bounds by mutableStateOf(Rect.Zero)
    var hovering by mutableStateOf(false)
    var title by mutableStateOf<String?>(null)

    fun update(source: LayoutCoordinates, position: Offset): Boolean {
        val root = host?.takeIf { it.isAttached } ?: return false
        val target = player?.takeIf { it.isAttached } ?: return false
        if (!source.isAttached) return false
        val tree = root.findRootCoordinates()
        if (source.findRootCoordinates() !== tree || target.findRootCoordinates() !== tree) return false
        bounds = root.localBoundingBoxOf(target)
        point = root.localPositionOf(source, position)
        hovering = bounds.contains(point)
        return !bounds.isEmpty
    }
}

private val LocalQueueDrag = compositionLocalOf<QueueDrag?> { null }

@Composable
internal fun BrinkQueueDragHost(state: BrinkState, model: BrinkViewModel, snackbar: SnackbarHostState, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    var undo by remember { mutableStateOf<Job?>(null) }
    val playing = state.current?.id?.takeIf { state.connected && state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking }
    val playingNext = stringResource(R.string.brink_msg_playing_next_b23445)
    val undoLabel = stringResource(R.string.brink_ui_undo_39fc72)
    val drag = remember(playing, model, context, feedback, playingNext, undoLabel) {
        playing?.let { id ->
            QueueDrag(id) { episode ->
                val change = model.dropEpisodeNext(episode, id)
                if (change != null) {
                    feedback(BrinkHaptic.Confirm)
                    undo?.cancel()
                    undo = scope.launch {
                        val result = showUndoSnackbar(snackbar, context, playingNext, undoLabel)
                        if (result == SnackbarResult.ActionPerformed) model.undoEpisodeDrop(change)
                    }
                }
            }
        }
    }
    Box(Modifier.fillMaxSize().onGloballyPositioned { drag?.host = it }) {
        CompositionLocalProvider(LocalQueueDrag provides drag, content = content)
        if (drag != null) QueueDragOverlay(drag)
    }
}

@Composable
private fun QueueDragOverlay(drag: QueueDrag) {
    val title = drag.title ?: return
    val bounds = drag.bounds
    val density = androidx.compose.ui.platform.LocalDensity.current
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.absoluteOffset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
        .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() }),
        shape = CircleShape, color = if (drag.hovering) colors.inverseSurface else colors.surfaceContainerHighest) {
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(BrinkSymbols.PlaylistPlay, null)
            Text(stringResource(R.string.brink_ui_play_next_994ffa), style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
    Surface(Modifier.width(232.dp).absoluteOffset {
        val x = drag.point.x - 116.dp.toPx()
        val max = ((drag.host?.size?.width ?: 0) - 232.dp.roundToPx()).coerceAtLeast(0)
        IntOffset(x.roundToInt().coerceIn(0, max), (drag.point.y - 88.dp.toPx()).roundToInt().coerceAtLeast(0))
    }, shape = MaterialTheme.shapes.large, color = colors.inverseSurface, shadowElevation = 4.dp) {
        Text(title, Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150),
            style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun Modifier.queueDropTarget(): Modifier {
    val drag = LocalQueueDrag.current ?: return this
    return onPlaced { drag.player = it }
}

@Composable
internal fun canDragToQueue(episode: Episode): Boolean {
    val drag = LocalQueueDrag.current ?: return false
    return episode.id != drag.playing && !BrinkYouTubeFeedUrl.isWatch(episode)
}

@Composable
internal fun Modifier.dragToQueue(episode: Episode, onHold: (() -> Unit)? = null): Modifier {
    val drag = LocalQueueDrag.current ?: return this
    val feedback = LocalBrinkFeedback.current
    val latest by rememberUpdatedState(episode)
    val hold by rememberUpdatedState(onHold)
    var source by remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onPlaced { source = it }.pointerInput(drag, episode.id) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val pressed = awaitLongPressOrCancellation(down.id) ?: return@awaitEachGesture
            val coordinates = source ?: return@awaitEachGesture
            if (drag.title != null || !drag.update(coordinates, pressed.position)) return@awaitEachGesture
            feedback(BrinkHaptic.DragStart)
            var moved = false
            try {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    val change = event.changes.singleOrNull() ?: break
                    if (change.id != pressed.id || change.isConsumed) break
                    change.consume()
                    val wasOver = drag.hovering
                    if (!drag.update(coordinates, change.position)) break
                    if (!moved && (change.position - pressed.position).getDistance() > viewConfiguration.touchSlop) {
                        moved = true
                        drag.title = latest.title
                    }
                    if (moved && drag.hovering && !wasOver) feedback(BrinkHaptic.Selection)
                    if (!change.pressed) {
                        if (!moved) hold?.invoke() else if (drag.hovering) drag.drop(latest)
                        break
                    }
                }
            } finally {
                drag.title = null
                drag.hovering = false
            }
        }
    }
}
