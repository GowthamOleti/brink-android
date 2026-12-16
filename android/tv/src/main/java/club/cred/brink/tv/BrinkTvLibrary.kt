package club.cred.brink.tv

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkQueueSort
import club.cred.brink.BrinkStorage
import club.cred.brink.rememberQueueListeningEstimate
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import club.cred.brink.BrinkState
import club.cred.brink.BrinkViewModel
import club.cred.brink.Episode
import kotlinx.coroutines.CancellationException

// ---------------------------------------------------------------- Library

@Composable
internal fun TvLibrary(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit, findPodcasts: () -> Unit) {
    val followed = remember(state.shows, state.followed) {
        state.shows.filter { it.id in state.followed && it.id != "local-files" }.sortedBy { it.title.lowercase() }
    }
    val focus = rememberInitialFocus()
    LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = TvHorizontalMargin, end = TvHorizontalMargin, top = BrinkSpacing.space200, bottom = BrinkSpacing.space600),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Column(Modifier.weight(1f)) {
                    Text("Your podcasts", style = MaterialTheme.typography.headlineMedium)
                    Text(when {
                        state.refreshing -> "Checking for new episodes…"
                        followed.size == 1 -> "1 podcast"
                        else -> "${followed.size} podcasts"
                    }, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (followed.isNotEmpty()) TvAction("Check for new episodes", { model.refreshLibrary() }, Modifier.focusRequester(focus),
                    enabled = !state.refreshing)
                TvAction("Find podcasts", findPodcasts, if (followed.isEmpty()) Modifier.focusRequester(focus) else Modifier, primary = followed.isEmpty())
            }
        }
        if (followed.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Text("Podcasts you follow appear here. Sign in from Settings to bring over the ones you follow on your phone.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(followed, key = { it.id }) { show -> ShowCard(show, { navigate(TvRoute.Show(show.id)) }) }
    }
}

// ---------------------------------------------------------------- Up Next

/**
 * The queue after the current episode. Select opens an episode; a long press picks it up so Up and Down
 * move it, and Select or Back drops it. Each move is one queue write, as on the phone.
 */
@Composable
internal fun TvUpNext(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit) {
    val current = state.current
    val ids = remember(state.queue, current?.id) { state.queue.filter { it != current?.id } }
    val estimate = rememberQueueListeningEstimate(state, BrinkStorage.restoreEpoch(), state.loaded && !state.restoring && !state.loadFailed)
    var sorting by remember { mutableStateOf(false) }
    val sortFocus = remember { FocusRequester() }
    val firstChoice = remember { FocusRequester() }
    var restoreSort by remember { mutableStateOf(false) }
    fun closeSort() { sorting = false; restoreSort = true }
    LaunchedEffect(sorting, state.bulkWorking, ids.size) {
        if (ids.size < 2) { sorting = false; restoreSort = false }
        else if (sorting) firstChoice.focusWhenAttached()
        else if (restoreSort && !state.bulkWorking) { sortFocus.focusWhenAttached(); restoreSort = false }
    }
    BackHandler(enabled = sorting) { closeSort() }
    var moving by remember { mutableStateOf<String?>(null) }
    BackHandler(enabled = moving != null) { moving = null }
    val listState = rememberLazyListState()
    val headerFocus = rememberInitialFocus()

    LaunchedEffect(moving, ids) {
        val id = moving ?: return@LaunchedEffect
        val index = ids.indexOf(id)
        if (index < 0) { moving = null; return@LaunchedEffect }
        // Keep the picked-up row on screen with a neighbour visible on each side (list index = queue index + 1).
        val visible = listState.layoutInfo.visibleItemsInfo.map { it.index }
        if (index + 1 !in visible.drop(1).dropLast(1)) listState.animateScrollToItem(index.coerceAtLeast(0))
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
        contentPadding = PaddingValues(start = TvHorizontalMargin, end = TvHorizontalMargin, top = BrinkSpacing.space200, bottom = BrinkSpacing.space600)) {
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    Column(Modifier.weight(1f)) {
                        Text("Up Next", style = MaterialTheme.typography.headlineMedium)
                        Text(when {
                            moving != null -> "Press up or down to move, then Select to drop it."
                            ids.isEmpty() -> "Nothing queued. Choose Play next on any episode."
                            else -> listOfNotNull(if (ids.size == 1) "1 episode" else "${ids.size} episodes",
                                minutes(estimate.remainingMs / 1000).takeIf { estimate.knownEpisodes == ids.size },
                                "Long-press an episode to move it".takeIf { ids.size > 1 }).joinToString(" · ")
                        }, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    if (current != null) TvAction("Now playing", { navigate(TvRoute.NowPlaying) }, Modifier.focusRequester(headerFocus), primary = true)
                    if (ids.size > 1) TvAction("Sort", { sorting = !sorting },
                        (if (current == null) Modifier.focusRequester(headerFocus) else Modifier).focusRequester(sortFocus), enabled = !state.bulkWorking)
                    if (ids.isEmpty()) TvAction("Find podcasts", { navigate(TvRoute.Search) },
                        if (current == null) Modifier.focusRequester(headerFocus) else Modifier)
                    else TvAction("Clear Up Next", { model.clearQueue() },
                        if (current == null && ids.size == 1) Modifier.focusRequester(headerFocus) else Modifier)
                }
                if (sorting && ids.size > 1) Row(Modifier.horizontalScroll(rememberScrollState()).padding(BrinkSpacing.space100),
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    BrinkQueueSort.entries.forEach { mode ->
                        TvAction(mode.label, { model.sortQueue(mode); closeSort() },
                            if (mode == BrinkQueueSort.entries.first()) Modifier.focusRequester(firstChoice) else Modifier,
                            enabled = !state.bulkWorking)
                    }
                }
            }
        }
        items(ids, key = { it }) { id ->
            // Lazy composition owns the preview and requester, so a long queue retains only visible rows.
            val preview by produceState<Episode?>(null, id, state.catalogVersion) {
                try { value = model.readEpisodePreviews(listOf(id)).firstOrNull() }
                catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { value = null }
            }
            val requester = remember(id) { FocusRequester() }
            val episode = preview
            LaunchedEffect(moving == id, episode) { if (moving == id && episode != null) requester.focusWhenAttached() }
            if (episode == null) Spacer(Modifier.fillMaxWidth().height(88.dp))
            else QueueRow(episode, state, moving == id, Modifier.focusRequester(requester).tvRestorable("queue:$id"),
                play = { model.play(episode); if (model.state.value.streamWarning == null) navigate(TvRoute.NowPlaying) },
                open = { if (moving == id) moving = null else navigate(TvRoute.EpisodeDetails(id, episode)) },
                pickUp = { moving = id },
                move = { direction -> model.moveQueue(id, direction) },
                remove = { model.removeQueued(id) })
        }
    }
}

@Composable
private fun QueueRow(episode: Episode, state: BrinkState, moving: Boolean, modifier: Modifier,
    play: () -> Unit, open: () -> Unit, pickUp: () -> Unit, move: (Int) -> Unit, remove: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        TvTile(onClick = open, onLongClick = pickUp, modifier = modifier.weight(1f).onPreviewKeyEvent { event ->
                if (!moving || event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                when (event.nativeKeyEvent.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> { move(-1); true }
                    KeyEvent.KEYCODE_DPAD_DOWN -> { move(1); true }
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> true
                    else -> false
                }
            }, container = if (moving) scheme.onSurface else scheme.surfaceVariant, focusedScale = 1.02f,
            shape = RoundedCornerShape(16.dp)) {
            val ink = if (moving) scheme.surface else scheme.onSurface
            Row(Modifier.padding(BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                Artwork(episode.art(), Modifier.size(64.dp), corner = 10.dp)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                    Text(episode.title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink)
                    Text(listOf(episode.showTitle, episodeStatus(episode, state)).filter { it.isNotBlank() }.joinToString(" · "),
                        style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink.copy(alpha = .72f))
                    progressOf(episode, state)?.let { TvProgress(it, Modifier.fillMaxWidth(.3f)) }
                }
                if (moving) {
                    Icon(Icons.Filled.KeyboardArrowUp, null, tint = ink)
                    Icon(Icons.Filled.KeyboardArrowDown, null, tint = ink)
                }
            }
        }
        if (!moving) TvRoundAction(Icons.Filled.PlayArrow, "Play ${episode.title}", play)
        if (!moving) TvRoundAction(Icons.Filled.Close, "Remove ${episode.title} from Up Next", remove)
    }
}
