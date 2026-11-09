@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import club.cred.brink.thirdparty.PocketCastsQueueScroll
import kotlinx.coroutines.isActive

private data class QueueEpisodeRead(val epoch: Long, val requested: Set<String>, val episodes: Map<String, Episode>, val failed: Boolean = false)

/** Drag previews are local; dropping commits exactly one pending-timeline move. */
@Composable
internal fun BrinkUpNext(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    var sortVisible by rememberSaveable { mutableStateOf(false) }
    var visibleCount by rememberSaveable { mutableIntStateOf(50) }
    var metadataAttempt by remember { mutableIntStateOf(0) }
    var historyVisible by remember { mutableStateOf(false) }
    var clearConfirm by remember { mutableStateOf(false) }
    val selection = rememberBrinkEpisodeSelection("upnext")
    LaunchedEffect(state.queue) { selection.prune(state.queue.toSet()) }
    val currentQueue by rememberUpdatedState(state.queue)
    var order by remember { mutableStateOf(state.queue) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var startTop by remember { mutableFloatStateOf(0f) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    var startedAt by remember { mutableLongStateOf(0) }
    var dragQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    val renderedIds = remember(order, visibleCount) { order.take(visibleCount) }
    // One index per order change; rows otherwise scan the full queue several times each.
    val positions = remember(order) { HashMap<String, Int>(order.size).apply { order.forEachIndexed { index, id -> put(id, index) } } }
    val wantedIds = remember(renderedIds) { renderedIds.toSet() }
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val metadata by produceState<QueueEpisodeRead?>(null, wantedIds, epoch, readable, state.shows, metadataAttempt) {
        if (!readable) { value = null; return@produceState }
        try {
            value = withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val found = linkedMapOf<String, Episode>()
                for (chunk in wantedIds.chunked(32)) BrinkStorage.transaction(context) {
                    for (id in chunk) {
                        val episode = BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                            task.ensureActive(); check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                        }, readPreview = { BrinkCatalogStore.preview(context, it) })
                        if (episode != null) found[id] = episode
                    }
                }
                QueueEpisodeRead(epoch, wantedIds, found)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { value = QueueEpisodeRead(epoch, wantedIds, value?.takeIf { it.epoch == epoch }?.episodes.orEmpty(), failed = true) }
    }
    val readyMetadata = metadata?.takeIf { readable && it.epoch == epoch }
    val episodes = readyMetadata?.episodes.orEmpty()
    val feedback = LocalBrinkFeedback.current
    val list = rememberLazyListState()
    val density = LocalDensity.current.density
    val placement = MaterialTheme.motionScheme.fastSpatialSpec<IntOffset>()
    LaunchedEffect(state.queue, dragged) {
        val moving = dragged
        if (moving != null && state.queue != dragQueue) {
            dragged = null; order = state.queue; feedback(BrinkHaptic.DragEnd)
        }
        if (dragged == null) order = state.queue
    }
    LaunchedEffect(dragged) {
        val id = dragged ?: return@LaunchedEffect
        while (isActive) {
            withFrameNanos { }
            val layout = list.layoutInfo
            val moving = layout.visibleItemsInfo.firstOrNull { it.key == "queue:$id" } ?: continue
            val top = startTop + dragDistance
            val center = top + moving.size / 2f
            val target = layout.visibleItemsInfo.firstOrNull { item ->
                item.key is String && (item.key as String).startsWith("queue:") && item.key != moving.key &&
                    center >= item.offset && center <= item.offset + item.size
            }
            if (target != null) {
                val targetId = (target.key as String).removePrefix("queue:")
                val from = order.indexOf(id); val to = order.indexOf(targetId)
                if (from >= 0 && to >= 0 && from != to) {
                    order = order.toMutableList().apply { add(to, removeAt(from)) }
                    feedback(BrinkHaptic.Reorder)
                }
            }
            val edge = 48 * density
            val outside = when {
                top < layout.viewportStartOffset + edge -> top - layout.viewportStartOffset - edge
                top + moving.size > layout.viewportEndOffset - edge -> top + moving.size - layout.viewportEndOffset + edge
                else -> 0f
            }
            if (outside != 0f) list.scrollBy(PocketCastsQueueScroll.amount(moving.size.toFloat(), outside,
                android.os.SystemClock.uptimeMillis() - startedAt, density))
        }
    }
    Column(Modifier.fillMaxSize()) {
    if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
        BrinkBulkSelectionBar(selection, state, model, renderedIds)
    }
    LazyColumn(Modifier.weight(1f), state = list,
        contentPadding = PaddingValues(top = if (selection.active) 0.dp else LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + 32.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        state.current?.let { current ->
            item(key = "playing-heading") { SectionHeading("Now playing") }
            item(key = "now-playing") { EpisodeRow(current, state, { play(current) }, { show(current.showId) }, {},
                { model.like(current.id) }, { model.requestPlaylist(current.id) }, model) }
        }
        item(key = "queue-heading") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Up next", style = MaterialTheme.typography.titleLarge)
                    Text("${order.size} episodes · Hold an episode to reorder", style = MaterialTheme.typography.bodySmall)
                }
                if (!selection.active) BrinkIconActionGroup(listOf(
                    BrinkIconAction(if (state.playbackSettings.upNextShuffle) Icons.Default.ShuffleOn else Icons.Default.Shuffle,
                        if (state.playbackSettings.upNextShuffle) "Turn shuffle off" else "Turn shuffle on",
                        state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking) { feedback(BrinkHaptic.Selection); model.toggleUpNextShuffle() },
                    BrinkIconAction(Icons.Default.Sort, "Sort Up Next", state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking && order.size > 1) { sortVisible = true },
                    BrinkIconAction(Icons.Default.History, "Queue history", state.loaded && !state.restoring && !state.loadFailed) { historyVisible = true },
                    BrinkIconAction(Icons.Default.Checklist, "Select episodes", order.isNotEmpty() && !state.bulkWorking) { feedback(BrinkHaptic.Selection); selection.start() },
                ))
            }
        }
        items(renderedIds, key = { "queue:$it" }) { id ->
            val episode = episodes[id]
            if (episode == null) {
                val loading = readyMetadata == null || id !in readyMetadata.requested
                ListItem(content = { Text(if (loading) "Loading episode…" else "Episode unavailable") },
                    supportingContent = if (loading) null else ({ Text(if (readyMetadata?.failed == true) "Details could not load. Try again." else "This saved queue entry is no longer in your library.") }),
                    leadingContent = { if (loading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Podcasts, null) },
                    trailingContent = {
                        FilledTonalIconButton(onClick = { if (readyMetadata?.failed == true) metadataAttempt++ else model.removeQueued(id) },
                            shapes = IconButtonDefaults.shapes(), enabled = readable && !state.bulkWorking && !loading) {
                            Icon(if (readyMetadata?.failed == true) Icons.Default.Refresh else Icons.Default.Close,
                                if (readyMetadata?.failed == true) "Retry episode details" else "Remove unavailable episode")
                        }
                    })
            } else if (selection.active) EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
            else {
            val lifted = dragged == episode.id
            Surface(shape = MaterialTheme.shapes.large,
                color = if (lifted) MaterialTheme.colorScheme.surfaceContainerHigh else MaterialTheme.colorScheme.surface,
                shadowElevation = if (lifted) BrinkElevation.level3 else BrinkElevation.level0,
                modifier = Modifier.animateItem(placementSpec = placement).zIndex(if (lifted) 1f else 0f)
                    .graphicsLayer {
                        if (dragged == episode.id) {
                            val current = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "queue:${episode.id}" }
                            translationY = startTop + dragDistance - (current?.offset ?: startTop.toInt())
                        }
                    }.padding(horizontal = 8.dp)) {
                BrinkEpisodeSwipe(enabled = readable && !state.bulkWorking && dragged == null, episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(),
                    leading = if ((positions[episode.id] ?: -1) > 0) listOf(BrinkSwipeAction("Move to top", Icons.Default.VerticalAlignTop) { model.moveQueuedTo(episode.id, 0) }) else emptyList(),
                    trailing = listOfNotNull(BrinkSwipeAction("Remove", Icons.Default.RemoveCircleOutline) { model.removeQueued(episode.id) },
                        if ((positions[episode.id] ?: -1) < order.lastIndex) BrinkSwipeAction("Move to bottom", Icons.Default.VerticalAlignBottom) { model.moveQueuedTo(episode.id, order.lastIndex) } else null)) {
                Column {
                    var menu by remember(episode.id) { mutableStateOf(false) }
                    ListItem(onClick = {
                        feedback(BrinkHaptic.Press)
                        if (state.playbackSettings.upNextTapToPlay) play(episode) else openEpisode(episode.id)
                    }, enabled = readable && !state.bulkWorking && (!state.playbackSettings.upNextTapToPlay || state.connected),
                        modifier = Modifier.semantics {
                            customActions = buildList {
                                if ((positions[episode.id] ?: -1) > 0) add(CustomAccessibilityAction("Move earlier") { model.moveQueue(episode.id, -1); true })
                                if ((positions[episode.id] ?: -1) in 0 until order.lastIndex) add(CustomAccessibilityAction("Move later") { model.moveQueue(episode.id, 1); true })
                            }
                        }.pointerInput(episode.id) {
                            detectDragGesturesAfterLongPress(onDragStart = { position ->
                                // Cover and overflow retain their own interactions. The rest of
                                // the native row is the reorder target, without a permanent handle.
                                val inset = 80.dp.toPx()
                                if (position.x >= inset && position.x < size.width - 64.dp.toPx()) {
                                    list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "queue:${episode.id}" }?.let {
                                        dragQueue = currentQueue.toList()
                                        startTop = it.offset.toFloat(); dragDistance = 0f
                                        startedAt = android.os.SystemClock.uptimeMillis(); dragged = episode.id
                                        feedback(BrinkHaptic.DragStart)
                                    }
                                }
                            }, onDrag = { change, amount ->
                                if (dragged == episode.id) { change.consume(); dragDistance += amount.y }
                            }, onDragEnd = {
                                if (dragged == episode.id) {
                                    BrinkQueueDragPolicy.dropIndex(dragQueue, currentQueue, order, episode.id)?.let {
                                        model.moveQueuedTo(episode.id, it)
                                    }
                                    dragged = null; order = currentQueue; feedback(BrinkHaptic.DragEnd)
                                }
                            }, onDragCancel = {
                                if (dragged == episode.id) {
                                    dragged = null; order = currentQueue; feedback(BrinkHaptic.DragEnd)
                                }
                            })
                        },
                        content = { Text(episode.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                        overlineContent = { Text(episode.showTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text("${episode.durationSeconds / 60} min") },
                        leadingContent = {
                            Cover(episode.artwork, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.UpNext), size = 48.dp,
                                onClick = { show(episode.showId) })
                        }, trailingContent = {
                            Box {
                                IconButton(onClick = { feedback(BrinkHaptic.Press); menu = true }) {
                                    Icon(Icons.Default.MoreVert, "More options for ${episode.title}")
                                }
                                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(text = { Text("Play episode") }, enabled = readable && state.connected && !state.bulkWorking,
                                        onClick = { menu = false; feedback(BrinkHaptic.Press); play(episode) })
                                    DropdownMenuItem(text = { Text("Episode details") }, enabled = readable,
                                        onClick = { menu = false; feedback(BrinkHaptic.Press); openEpisode(episode.id) })
                                    DropdownMenuItem(text = { Text("Remove from Up Next") }, leadingIcon = { Icon(Icons.Default.Close, null) },
                                        onClick = { menu = false; feedback(BrinkHaptic.Confirm); model.removeQueued(episode.id) })
                                }
                            }
                        }, colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
                    EpisodeListeningProgress(episode, state, Modifier.padding(start = 80.dp, end = 24.dp, bottom = 8.dp))
                }
                }
            }
            }
        }
        if (visibleCount < order.size) item(key = "queue-more") {
            TextButton(onClick = { feedback(BrinkHaptic.Selection); visibleCount = (visibleCount + 50).coerceAtMost(order.size) }, modifier = Modifier.fillMaxWidth()) {
                Text("Load more · ${renderedIds.size} of ${order.size}")
            }
        }
        if (order.isEmpty()) item(key = "empty-queue") { EmptyCollection("Your queue is clear", "Add episodes to Up Next from their menus.") }
    }
    }
    if (sortVisible) BrinkPlaybackModalSheet("Up Next order", { sortVisible = false }) { dismiss ->
        item { Text("Reorders waiting episodes while keeping the current episode and playback state. Equal or unknown values keep their queue order.",
            Modifier.padding(bottom = 24.dp), style = MaterialTheme.typography.bodyMedium) }
        item { BrinkSettingsSection("Queue order", "Duration orders account for time already listened.") {
            BrinkQueueSort.entries.forEach { mode -> BrinkSettingsAction(mode.label, "", Icons.Default.Sort,
                readable && !state.bulkWorking && order.size > 1) { feedback(BrinkHaptic.Confirm); model.sortQueue(mode); dismiss() } }
        } }
        item { BrinkSettingsSection("Clear", "Remove every waiting episode. The playing episode stays, and queue history keeps a copy.") {
            BrinkSettingsAction("Clear Up Next", "${order.size} episodes", Icons.Default.ClearAll,
                readable && !state.bulkWorking && order.isNotEmpty()) { feedback(BrinkHaptic.Press); dismiss(); clearConfirm = true }
        } }
        item { BrinkSettingsSection("Save", "Keep a copy of the current episode and Up Next as a playlist. Up Next itself does not change.") {
            BrinkSettingsAction("Save as playlist", "${order.size + if (state.current != null) 1 else 0} episodes", Icons.Default.PlaylistAdd,
                readable && !state.bulkWorking && (order.isNotEmpty() || state.current != null)) { feedback(BrinkHaptic.Confirm); model.saveUpNextAsPlaylist(); dismiss() }
        } }
    }
    if (clearConfirm) BrinkClearQueueDialog(order.size, onConfirm = { clearConfirm = false; feedback(BrinkHaptic.Confirm); model.clearQueue() },
        onDismiss = { clearConfirm = false })
    if (historyVisible) BrinkQueueHistorySheet(enabled = state.loaded && !state.restoring && !state.loadFailed,
        onRestore = model::restoreQueueHistory, onDismiss = { historyVisible = false })
}

/** A drop is valid only against the exact queue snapshot where its preview began. */
internal object BrinkQueueDragPolicy {
    fun dropIndex(start: List<String>, current: List<String>, preview: List<String>, id: String): Int? {
        if (start != current || preview.size != start.size || preview.toSet() != start.toSet()) return null
        val from = start.indexOf(id)
        val target = preview.indexOf(id)
        return target.takeIf { from >= 0 && it >= 0 && it != from }
    }
}

@Composable
internal fun BrinkClearQueueDialog(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(onDismissRequest = onDismiss, title = { Text("Clear Up Next?") },
        text = { Text("Remove $count waiting episodes. The playing episode keeps playing, and you can restore the list from queue history.") },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Clear") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}
