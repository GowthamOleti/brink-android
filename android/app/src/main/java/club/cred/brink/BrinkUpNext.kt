@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import club.cred.brink.thirdparty.PocketCastsQueueScroll
import kotlinx.coroutines.isActive

private val QUEUE_FINISH_MINUTES = listOf(15, 30, 45, 60)

private data class QueueEpisodeRead(val epoch: Long, val requested: Set<String>, val episodes: Map<String, Episode>, val failed: Boolean = false,
    val catalog: Long = -1)
private data class QueueSearchRead(val query: String, val epoch: Long, val catalog: Long, val source: List<String>,
    val matches: List<String>, val durations: List<BrinkQueueDuration>?, val failed: Boolean = false)

private data class QueueDurationsRead(val epoch: Long, val ids: Set<String>, val rows: List<BrinkQueueDuration>)

@Composable
internal fun rememberQueueListeningEstimate(state: BrinkState, epoch: Long, readable: Boolean): BrinkQueueListeningEstimate {
    val context = LocalContext.current.applicationContext
    val ids = state.queueSet
    // Keep the last durations while re-reading (and across visits): clearing them on every queue or show change
    // (any background feed refresh) blanked the header's total listening time and brought it back.
    val durationsMemory = BrinkPageMemory.key("upnext:durations")
    val durations by produceState(BrinkPageMemory.get<QueueDurationsRead>(durationsMemory), epoch, readable, ids, state.shows) {
        if (!readable || ids.isEmpty()) { value = null; return@produceState }
        try {
            value = BrinkPageMemory.remember(durationsMemory, withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val rows = buildList {
                    for (batch in ids.asSequence().take(BrinkQueueHistoryPolicy.MAX_IDS).chunked(32)) {
                        BrinkStorage.transaction(context) {
                            task.ensureActive()
                            check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                            for (id in batch) BrinkCatalogStore.preview(context, id)?.let { episode ->
                                val duration = BrinkQueueListeningTime.duration(episode.durationSeconds)
                                if (duration > 0) add(BrinkQueueDuration(id, episode.showId, duration))
                            }
                        }
                    }
                }
                QueueDurationsRead(epoch, ids, rows)
            })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last durations; the next queue change reads again. */ }
    }
    // A read for an older queue still covers the episodes that remain, until the new read lands.
    val read = remember(durations, ids, readable, epoch) {
        durations?.takeIf { readable && it.epoch == epoch && ids.isNotEmpty() }
            ?.let { last -> if (last.ids == ids) last else last.copy(ids = ids, rows = last.rows.filter { it.id in ids }) }
    }
    val globalSpeed = state.playbackSettings.speed
    val adjust = state.playbackSettings.adjustRemainingTime
    val estimateMemory = BrinkPageMemory.key("upnext:estimate")
    val estimate by produceState(BrinkPageMemory.get(estimateMemory) ?: BrinkQueueListeningEstimate(), read, state.resumes, state.completed,
        globalSpeed, state.showPreferences, adjust) {
        value = if (read == null) BrinkQueueListeningEstimate() else BrinkPageMemory.remember(estimateMemory, withContext(Dispatchers.Default) {
            BrinkQueueListeningTime.estimate(read.rows, state.resumes, state.completed, globalSpeed, state.showPreferences, adjust)
        })
    }
    return if (read == null) BrinkQueueListeningEstimate() else estimate
}

@Composable
private fun BrinkQueueTimeSummary(state: BrinkState, pending: BrinkQueueListeningEstimate, includeCurrent: Boolean) {
    val livePosition = LocalBrinkPlaybackPosition.current
    val currentEpisode = state.current.takeIf { includeCurrent }
    val currentDuration = currentEpisode?.let { state.durationMs.takeIf { duration -> duration > 0 }
        ?: BrinkQueueListeningTime.duration(it.durationSeconds) } ?: 0L
    val settings = state.playbackSettings
    val label = remember(livePosition, pending, currentDuration, state.speed, settings) {
        derivedStateOf {
            val current = BrinkPlaybackTimeDisplay.remaining(livePosition.value, currentDuration, state.speed, settings)
            val total = pending.remainingMs + current.coerceAtMost(Long.MAX_VALUE - pending.remainingMs)
            brinkDuration(total)
        }
    }.value
    val count = state.queue.size + if (currentEpisode == null) 0 else 1
    val known = pending.knownEpisodes + if (currentDuration > 0) 1 else 0
    val episodeCount = pluralStringResource(R.plurals.brink_queue_episodes, count, count)
    val summary = when {
        known == 0 -> episodeCount
        known < count -> stringResource(R.string.brink_queue_time_known, episodeCount, label)
        else -> stringResource(R.string.brink_queue_time_left, episodeCount, label)
    }
    Text(summary, style = MaterialTheme.typography.bodySmall)
}

/** Only composed rows with missing text need a detail lookup. Keep rich notes out of list state. */
@Composable
private fun queuePreview(row: Episode, model: BrinkViewModel, epoch: Long, readable: Boolean,
    online: Boolean, version: Long): Episode {
    if (!readable || row.description.isNotBlank()) return row
    return key(epoch, row.id) {
        val text by produceState("", online, version) {
            value = model.recoverQueueDescription(row, epoch, online)
        }
        if (text.isBlank()) row else row.copy(description = text)
    }
}

/** Drag previews are local; dropping commits exactly one pending-timeline move. */
@Composable
internal fun BrinkUpNext(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit,
    openInbox: (() -> Unit)? = null, openProfile: (() -> Unit)? = null, onBack: (() -> Unit)? = null,
    openUpNextSettings: (() -> Unit)? = null, inPlayerSheet: Boolean = false) {
    val isRoot = openInbox != null
    val compactCards = !isRoot && !inPlayerSheet
    val context = LocalContext.current.applicationContext
    var sortVisible by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchText by rememberSaveable { mutableStateOf("") }
    // Opening search from the menu is a request to type: focus the field and raise the keyboard.
    var focusSearch by remember { mutableStateOf(false) }
    val query = if (isRoot && searchOpen) searchText.trim() else ""
    var minutes by rememberSaveable { mutableIntStateOf(0) }
    val timed = isRoot && searchOpen && minutes > 0
    var visibleCount by rememberSaveable(query, minutes) { mutableIntStateOf(50) }
    var metadataAttempt by remember { mutableIntStateOf(0) }
    var historyVisible by remember { mutableStateOf(false) }
    var clearConfirm by remember { mutableStateOf(false) }
    var markPlayedConfirm by remember { mutableStateOf(false) }
    val queueRevision by BrinkNamedQueues.changes.collectAsState()
    var editingMix by remember(queueRevision, searchOpen, state.queue.isEmpty()) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(editingMix) { editingMix = false }
    var actionsOpen by remember { mutableStateOf(false) }
    var toolbarSheet by remember { mutableStateOf(false) }
    // Offline availability takes precedence over the Auto Add label.
    val online = BrinkConnectivity.online.collectAsState().value != false
    val autoOwned by produceState(emptySet<String>(), context, state.queue) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { BrinkAutoQueueOwnership.ids(context) }
    }
    val autoAddedNote = stringResource(R.string.brink_p12_auto_added)
    val notDownloadedNote = stringResource(R.string.brink_p12_not_downloaded)
    val selection = rememberBrinkEpisodeSelection(if (timed) "upnext:fit:$minutes:$query" else if (query.isEmpty()) "upnext" else "upnext:$query")
    val closeSearch = { searchOpen = false; searchText = ""; minutes = 0 }
    androidx.activity.compose.BackHandler(isRoot && searchOpen && !selection.active, onBack = closeSearch)
    LaunchedEffect(state.queue) { selection.prune(state.queue.toSet()) }
    val currentQueue by rememberUpdatedState(state.queue)
    var order by remember { mutableStateOf(state.queue) }
    var dragged by remember { mutableStateOf<String?>(null) }
    var startTop by remember { mutableFloatStateOf(0f) }
    var dragDistance by remember { mutableFloatStateOf(0f) }
    var startedAt by remember { mutableLongStateOf(0) }
    var dragQueue by remember { mutableStateOf<List<String>>(emptyList()) }
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val search = remember(query) { BrinkQueueSearch(query) }
    val filtering = timed || search.isActive
    val searchRead by produceState<QueueSearchRead?>(null, query, timed, state.queue, epoch, readable, state.catalogVersion, metadataAttempt) {
        if (!readable || !filtering) { value = null; return@produceState }
        delay(180)
        try {
            val prior = value?.takeIf {
                !it.failed && it.query.isNotBlank() && it.epoch == epoch && it.catalog == state.catalogVersion && it.source == state.queue &&
                    search.refines(BrinkQueueSearch(it.query))
            }
            value = withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val durations = if (timed) mutableListOf<BrinkQueueDuration>() else null
                val found = buildList {
                    for (id in prior?.matches ?: state.queue) {
                        task.ensureActive()
                        check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && state.catalogVersion == BrinkStorage.playbackRevision().library)
                        val preview = BrinkCatalogStore.preview(context, id)
                        // A time-only search needs just the preview. Never load notes for it.
                        val match = when {
                            !search.isActive -> preview ?: continue
                            preview != null && search.matches(preview) -> preview
                            else -> {
                                val episode = BrinkCatalogStore.episode(context, id) ?: continue
                                task.ensureActive()
                                if (!search.matches(episode.title, episode.showTitle, episode.notesHtml.ifBlank { episode.description })) continue
                                episode
                            }
                        }
                        add(id)
                        durations?.add(BrinkQueueDuration(id, match.showId, BrinkQueueListeningTime.duration(match.durationSeconds)))
                    }
                }
                check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && state.catalogVersion == BrinkStorage.playbackRevision().library)
                QueueSearchRead(query, epoch, state.catalogVersion, state.queue, found, durations)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { value = QueueSearchRead(query, epoch, state.catalogVersion, state.queue, emptyList(), if (timed) emptyList() else null, failed = true) }
    }
    val readySearch = searchRead?.takeIf {
        readable && it.epoch == epoch && it.catalog == state.catalogVersion && it.query == query && it.source == state.queue && (it.durations != null) == timed
    }
    val filtered = if (!filtering) order else remember(readySearch, minutes, state.resumes, state.completed,
        state.playbackSettings.speed, state.showPreferences) {
        readySearch?.durations?.let { rows ->
            BrinkQueueListeningTime.fitting(rows, minutes, state.resumes, state.completed,
                state.playbackSettings.speed, state.showPreferences)
        } ?: readySearch?.matches.orEmpty()
    }
    val renderedIds = remember(filtered, visibleCount) { filtered.take(visibleCount) }
    LaunchedEffect(readySearch, filtered) {
        if (readySearch != null) selection.prune(filtered.toSet())
    }
    // One index per order change; rows otherwise scan the full queue several times each.
    val positions = remember(order) { HashMap<String, Int>(order.size).apply { order.forEachIndexed { index, id -> put(id, index) } } }
    val wantedIds = remember(renderedIds) { renderedIds.toSet() }
    val listeningEstimate = rememberQueueListeningEstimate(state, epoch, readable)
    val pageMemory = BrinkPageMemory.key("upnext")
    val metadata by produceState<QueueEpisodeRead?>(BrinkPageMemory.get(pageMemory), wantedIds, epoch, readable, state.catalogVersion, metadataAttempt) {
        if (!readable) { value = null; return@produceState }
        // A queue edit (auto-advance, add, remove, Load more) only needs the rows it hasn't read for this
        // catalogue revision. Re-reading every row replaced every Episode, so each visible card recomposed.
        val catalog = state.catalogVersion
        val prior = value?.takeIf { it.epoch == epoch && !it.failed }
        val reusable = prior?.takeIf { it.catalog == catalog }?.episodes.orEmpty()
        val previous = prior?.episodes.orEmpty()
        try {
            value = BrinkPageMemory.remember(pageMemory, withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val found = linkedMapOf<String, Episode>()
                for (chunk in wantedIds.chunked(32)) BrinkStorage.transaction(context) {
                    for (id in chunk) {
                        reusable[id]?.let { found[id] = it; continue }
                        val episode = BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                            task.ensureActive(); check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                        }, readPreview = { BrinkCatalogStore.preview(context, it) })
                        if (episode != null) found[id] = previous[id]?.takeIf { it == episode } ?: episode
                    }
                }
                QueueEpisodeRead(epoch, wantedIds, found, catalog = catalog)
            })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { value = QueueEpisodeRead(epoch, wantedIds, value?.takeIf { it.epoch == epoch }?.episodes.orEmpty(), failed = true) }
    }
    val readyMetadata = metadata?.takeIf { readable && it.epoch == epoch }
    val episodes = readyMetadata?.episodes.orEmpty()
    // iPhone "Earlier in Up Next": played rows kept apart from the live queue; collapsed, and read only when opened.
    val keepPlayed = state.playbackSettings.keepPlayedInUpNext
    var earlierOpen by rememberSaveable { mutableStateOf(false) }
    val keptVersion by BrinkKeptPlayed.version.collectAsState()
    val kept by produceState(emptyList<String>(), keptVersion, epoch, readable, keepPlayed, state.catalogVersion) {
        if (!readable || !keepPlayed) { value = emptyList(); return@produceState }
        value = try {
            withContext(Dispatchers.IO) { BrinkKeptPlayed.ids(context).filter { BrinkCatalogStore.containsEpisode(context, it, excludeLocalFiles = false) } }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
    }
    val earlier = remember(kept, state.queueSet, state.current?.id, state.completed) {
        BrinkKeptPlayedPolicy.visible(kept, state.queueSet, state.current?.id, state.completed)
    }
    val showEarlier = keepPlayed && earlier.isNotEmpty() && !filtering && !selection.active
    val earlierEpisodes by produceState(emptyMap<String, Episode>(), earlier, earlierOpen && showEarlier, epoch, state.catalogVersion) {
        if (!(earlierOpen && showEarlier)) { value = emptyMap(); return@produceState }
        value = try {
            withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val found = linkedMapOf<String, Episode>()
                BrinkStorage.transaction(context) {
                    for (id in earlier) BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                        task.ensureActive(); check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                    }, readPreview = { BrinkCatalogStore.preview(context, it) })?.let { found[id] = it }
                }
                found
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { value }
    }
    val feedback = LocalBrinkFeedback.current
    val list = rememberLazyListState()
    val density = LocalDensity.current.density
    val motion = MaterialTheme.motionScheme
    val device = rememberBrinkDeviceProfile()
    val placement = if (device.calmMotion) null else motion.fastSpatialSpec<IntOffset>()
    val fade = if (device.decorativeEffects) motion.fastEffectsSpec<Float>() else null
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
    val pageGutter = BrinkSpacing.space200
    Column(Modifier.fillMaxSize().then(if (isRoot) Modifier.imePadding() else Modifier)) {
    val selectionReady = !filtering || readySearch?.failed == false
    if (selection.active && !selectionReady) Box(Modifier.fillMaxWidth().padding(start = pageGutter, end = pageGutter,
        top = LocalBrinkPageTopInset.current, bottom = BrinkSpacing.space100)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Text(stringResource(R.string.brink_queue_searching), Modifier.weight(1f))
            TextButton(shapes = ButtonDefaults.shapes(), onClick = selection::clear) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
        }
    }
    val listGutter = if (isRoot) pageGutter else 0.dp
    val listPadding = brinkPageContentPadding(horizontal = listGutter, top = if (isRoot) BrinkSpacing.space100 else BrinkSpacing.space0,
        additionalBottom = if (selectionReady) selection.toolbarInset() else BrinkSpacing.space0)
    // Pushed from Library, Back floats over the queue, which scrolls the full height beneath a progressive blur.
    var menuTitleBottom by remember { mutableIntStateOf(0) }
    BrinkFloatingTopBarPage(rememberBrinkScrollEdge(list), Modifier.weight(1f), bar = {
        if (onBack != null && !selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)
            .onGloballyPositioned { menuTitleBottom = it.boundsInWindow().bottom.roundToInt() }) {
            if (inPlayerSheet) BrinkSheetHeader(brinkUiLabel("Up Next"), onBack, headerIcon = BrinkSymbols.UpNext)
            else BrinkDetailTopBar(brinkUiLabel("Up Next"), onBack, floating = true)
        }
    }) { scroll, barHeight ->
    val floatingBar = onBack != null && !selection.active
    CompositionLocalProvider(LocalBrinkPageTopInset provides if (floatingBar) barHeight else LocalBrinkPageTopInset.current) {
    val queueActions: @Composable () -> Unit = {
        if (order.isEmpty()) {
            BrinkIconActionGroup(listOf(BrinkIconAction(BrinkSymbols.History, "Queue history", readable) {
                historyVisible = true
            }))
        } else {
            val shuffle = state.playbackSettings.upNextShuffle
            val enabled = readable && !state.bulkWorking
            BrinkIconActionGroup(listOf(
                BrinkIconAction(if (shuffle) BrinkSymbols.ShuffleOn else BrinkSymbols.Shuffle,
                    stringResource(if (shuffle) R.string.brink_ui_turn_shuffle_off_3825ec else R.string.brink_ui_turn_shuffle_on_92c126),
                    enabled && !filtering, checked = shuffle) {
                    feedback(BrinkHaptic.Selection)
                    model.toggleUpNextShuffle()
                },
                BrinkIconAction(BrinkSymbols.MoreHoriz, "Queue actions", enabled) { actionsOpen = true },
            ), containerColor = brinkChromeControlColor(MaterialTheme.colorScheme)) {
                BrinkMoreMenu(expanded = actionsOpen && order.isNotEmpty(), onDismissRequest = { actionsOpen = false }) {
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_sort_up_next_07c9dc)) },
                        leadingIcon = { Icon(BrinkSymbols.Sort, null) }, enabled = !timed && search.canSort(order.size),
                        onClick = { actionsOpen = false; sortVisible = true })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_queue_history_4a7178)) },
                        leadingIcon = { Icon(BrinkSymbols.History, null) },
                        onClick = { actionsOpen = false; historyVisible = true })
                    if (isRoot) BrinkMoreItem(
                        text = { Text(stringResource(if (searchOpen) R.string.brink_queue_hide_search else R.string.brink_queue_search)) },
                        leadingIcon = { Icon(BrinkSymbols.Search, null) }, onClick = {
                            actionsOpen = false
                            if (searchOpen) closeSearch() else { searchOpen = true; focusSearch = true }
                        },
                    )
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_p12_shuffle_order_once)) },
                        leadingIcon = { Icon(BrinkSymbols.Shuffle, null) },
                        enabled = !timed && search.canSort(order.size), onClick = {
                            actionsOpen = false; feedback(BrinkHaptic.Selection); model.sortQueue(BrinkQueueSort.Shuffle)
                        })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_select_2a7802)) },
                        leadingIcon = { Icon(BrinkSymbols.Checklist, null) }, enabled = filtered.isNotEmpty(), onClick = {
                            actionsOpen = false; feedback(BrinkHaptic.Selection); selection.start()
                        })
                    // iPhone Up Next menu (12-13): fetch what is still waiting, or finish the whole queue.
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_download_upcoming)) },
                        leadingIcon = { Icon(BrinkSymbols.Download, null) }, enabled = !filtering, onClick = {
                            actionsOpen = false
                            val missing = order.filter { id ->
                                val status = state.downloads[id]?.status
                                status == null || status == android.app.DownloadManager.STATUS_FAILED
                            }
                            if (missing.isEmpty()) model.message(R.string.brink_p15_no_upcoming_downloads)
                            else { feedback(BrinkHaptic.Confirm); model.bulkEpisodes(missing, BrinkBulkAction.Download) }
                        })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_mark_up_next_played)) },
                        leadingIcon = { Icon(BrinkSymbols.DoneAll, null) }, enabled = !filtering, onClick = {
                            actionsOpen = false; markPlayedConfirm = true
                        })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_clear_up_next_c7598e)) },
                        leadingIcon = { Icon(BrinkSymbols.ClearAll, null) }, enabled = !filtering, onClick = {
                            actionsOpen = false; clearConfirm = true
                        })
                    if (openUpNextSettings != null) BrinkMoreItem(text = { Text(stringResource(R.string.brink_p12_up_next_settings)) },
                        leadingIcon = { Icon(BrinkSymbols.Tune, null) }, onClick = {
                            actionsOpen = false; openUpNextSettings()
                        })
                }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize().then(if (floatingBar) scroll else Modifier), state = list,
        contentPadding = if (floatingBar) brinkPageContentPadding(horizontal = listGutter, top = 0.dp) else listPadding,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        if (isRoot && !selection.active) item(key = "queue-page-header", contentType = "queue-page-header") {
            val queueEyebrow = order.size.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.brink_queue_episodes, it, it) }
            BrinkPageHeader(brinkUiLabel("Up Next"), onProfile = openProfile, eyebrow = queueEyebrow, actions = queueActions)
        }
        if (!selection.active && readable) item(key = "active-queue", contentType = "active-queue") {
            Box(Modifier.padding(horizontal = if (isRoot) BrinkSpacing.space0 else pageGutter)) {
                BrinkQueuePicker(model, state.connected && !state.bulkWorking, order.size, epoch, if (isRoot && !searchOpen) state else null,
                    editingMix, { editingMix = it }) {
                    editingMix = false
                    searchText = ""
                    minutes = 0
                    searchOpen = false
                }
            }
        }
        if (isRoot && searchOpen && !selection.active) item(key = "queue-search", contentType = "queue-search") {
            Column {
                BrinkCollectionSearch(searchText, stringResource(R.string.brink_queue_search_hint), focusSearch,
                    onFocusRequested = { focusSearch = false }) { searchText = it.take(160) }
                Text(stringResource(R.string.brink_queue_finish_in), style = MaterialTheme.typography.labelLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    items(QUEUE_FINISH_MINUTES, key = { it }, contentType = { "sleep-preset" }) { limit ->
                        FilterChip(selected = minutes == limit, onClick = {
                            minutes = if (minutes == limit) 0 else limit
                        }, label = { Text(stringResource(R.string.brink_queue_minutes, limit)) })
                    }
                }
            }
        }
        state.current.takeUnless { isRoot }?.let { current ->
            item(key = "playing-heading", contentType = "playing-heading") {
                Text(stringResource(R.string.brink_ui_now_playing_0906bc), Modifier.padding(horizontal = pageGutter).semantics { heading() },
                    style = MaterialTheme.typography.titleLargeEmphasized)
            }
            item(key = "now-playing", contentType = "now-playing") {
                val livePosition = LocalBrinkPlaybackPosition.current
                val duration = state.durationMs.takeIf { it > 0 } ?: BrinkQueueListeningTime.duration(current.durationSeconds)
                val speed = state.speed
                // The player's rule, so one episode never shows two different times left.
                val settings = state.playbackSettings
                val time by remember(livePosition, duration, speed, settings) { derivedStateOf {
                    brinkDuration(BrinkPlaybackTimeDisplay.remaining(livePosition.value, duration, speed, settings))
                } }
                CompositionLocalProvider(LocalBrinkGroupedMenuTitleBottom provides menuTitleBottom.takeIf { it > 0 }) {
                    EpisodeRow(queuePreview(current, model, epoch, readable, online, state.catalogVersion), state, { play(current) }, { show(current.showId) }, {},
                        { model.like(current.id) }, onPlaylist = { model.requestPlaylist(current.id) }, model = model,
                        durationLabel = if (duration > 0) stringResource(R.string.brink_queue_row_time_left, time) else null)
                }
            }
        }
        if (isRoot && order.isNotEmpty()) item(key = "queue-summary", contentType = "queue-summary") {
            when {
                !filtering -> BrinkQueueTimeSummary(state, listeningEstimate, includeCurrent = false)
                readySearch == null -> Text(stringResource(R.string.brink_queue_searching), style = MaterialTheme.typography.bodySmall)
                !readySearch.failed -> Text(stringResource(R.string.brink_queue_search_count, filtered.size, order.size),
                    style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!isRoot) item(key = "queue-heading", contentType = "queue-heading") {
            BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = pageGutter)) {
                val stackActions = !selection.active && (maxWidth < 300.dp || LocalDensity.current.fontScale >= 1.4f)
                val title: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                        Text(stringResource(R.string.brink_design_waiting), Modifier.semantics { heading() },
                            style = MaterialTheme.typography.titleLargeEmphasized)
                        BrinkQueueTimeSummary(state, listeningEstimate, includeCurrent = true)
                    }
                }
                val actions: @Composable () -> Unit = { if (!selection.active) queueActions() }
                if (stackActions) Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    title(Modifier.fillMaxWidth())
                    actions()
                } else Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    title(Modifier.weight(1f))
                    actions()
                }
            }
        }
        // Placeholders and cards are different layouts; typed slots keep a recycled card a card.
        items(renderedIds, key = { "queue:$it" }, contentType = { id ->
            when {
                episodes[id] == null -> "queue-placeholder"
                selection.active && !isRoot -> "queue-select"
                else -> "queue-episode"
            }
        }) { id ->
            val episode = episodes[id]?.let { queuePreview(it, model, epoch, readable, online, state.catalogVersion) }
            if (episode == null) {
                val loading = readyMetadata == null || id !in readyMetadata.requested
                if (loading) {
                    if (selection.active && !isRoot) BrinkRowSkeletons(count = 1, episode = true)
                    else BrinkFeedSkeleton(compact = compactCards, count = 1, horizontal = if (isRoot) 0.dp else pageGutter)
                } else ListItem(content = { Text(stringResource(R.string.brink_ui_episode_unavailable_76c9fe)) },
                    supportingContent = { Text(stringResource(if (readyMetadata?.failed == true) R.string.brink_ui_details_could_not_load_try_again_34eebc
                        else R.string.brink_ui_this_saved_queue_entry_is_no_longer_in_y_409a4b)) },
                    leadingContent = { Icon(BrinkSymbols.Podcasts, null) },
                    trailingContent = {
                        FilledTonalIconButton(onClick = { if (readyMetadata?.failed == true) metadataAttempt++ else model.removeQueued(id) },
                            shapes = IconButtonDefaults.shapes(), enabled = readable && !state.bulkWorking) {
                            Icon(if (readyMetadata?.failed == true) BrinkSymbols.Refresh else BrinkSymbols.Close,
                                stringResource(if (readyMetadata?.failed == true) R.string.brink_ui_retry_episode_details_615b04 else R.string.brink_ui_remove_unavailable_episode_bc76db))
                        }
                    })
            } else if (selection.active && !isRoot) EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                { model.like(episode.id) }, onPlaylist = { model.requestPlaylist(episode.id) }, model = model, selection = selection)
            else {
            val lifted = dragged == episode.id
            Surface(shape = MaterialTheme.shapes.extraLarge,
                color = if (lifted) MaterialTheme.colorScheme.surfaceContainerHigh else androidx.compose.ui.graphics.Color.Transparent,
                shadowElevation = if (lifted) BrinkElevation.level3 else BrinkElevation.level0,
                modifier = (if (placement != null || fade != null) {
                    Modifier.animateItem(fadeInSpec = fade, placementSpec = placement, fadeOutSpec = fade)
                } else Modifier)
                    .zIndex(if (lifted) 1f else 0f)
                    .graphicsLayer {
                        if (dragged == episode.id) {
                            val current = list.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "queue:${episode.id}" }
                            translationY = startTop + dragDistance - (current?.offset ?: startTop.toInt())
                        }
                    }.padding(horizontal = if (isRoot) 0.dp else pageGutter)) {
                BrinkEpisodeSwipe(enabled = readable && !state.bulkWorking && dragged == null && !selection.active && !filtering, episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(),
                    // Swipe right reorders (full swipe moves to top); swipe left tidies (full swipe removes).
                    leading = listOfNotNull(
                        if ((positions[episode.id] ?: -1) > 0) BrinkSwipeAction("Move to top", BrinkSymbols.VerticalAlignTop) { model.moveQueuedTo(episode.id, 0) } else null,
                        if ((positions[episode.id] ?: -1) in 0 until order.lastIndex) BrinkSwipeAction("Move to bottom", BrinkSymbols.VerticalAlignBottom, allowFullSwipe = false) { model.moveQueuedTo(episode.id, order.lastIndex) } else null),
                    // Remove and Mark played both take the row out of Up Next, so it slides away instead of springing back.
                    trailing = listOf(BrinkSwipeAction("Remove", BrinkSymbols.RemoveCircleOutline, dismisses = true) { model.removeQueued(episode.id) },
                        if (episode.id in state.completed) BrinkSwipeAction("Mark unplayed", BrinkSymbols.RemoveDone) { model.markCompleted(episode.id) }
                        else BrinkSwipeAction("Mark played", BrinkSymbols.DoneAll, dismisses = true) { model.markCompleted(episode.id) }),
                    shape = MaterialTheme.shapes.extraLarge) {
                val origin = rememberEpisodeOrigin()
                Column(origin.modifier) {
                    var menu by remember(episode.id) { mutableStateOf(false) }
                    val open = {
                        feedback(BrinkHaptic.Press)
                        if (state.playbackSettings.upNextTapToPlay) play(episode) else origin.open { openEpisode(episode.id) }
                    }
                    // Read here, not inside semantics: a row the list has recycled stays attached while its Material nodes are
                    // detached, and a state read inside semantics re-runs them on the next change. With an accessibility
                    // service reading the screen (Quick Search, TalkBack) that crashed the app ("visitAncestors called on an
                    // unattached node") when an Up Next row was removed or moved.
                    val position = positions[episode.id] ?: -1
                    val lastPosition = order.lastIndex
                    val moveEarlierLabel = stringResource(R.string.brink_ui_move_earlier_736612)
                    val moveLaterLabel = stringResource(R.string.brink_ui_move_later_d6e856)
                    val moveModifier = Modifier.semantics {
                            customActions = buildList {
                                // The new place is spoken after the move (iPhone 12-12).
                                fun moved(to: Int) = BrinkAssistiveTiming.announce(context,
                                    context.resources.getQuantityString(R.plurals.brink_p12_moved_to_position, lastPosition + 1, to, lastPosition + 1))
                                if (position > 0) add(CustomAccessibilityAction(moveEarlierLabel) { model.moveQueue(episode.id, -1); moved(position); true })
                                if (position in 0 until lastPosition) add(CustomAccessibilityAction(moveLaterLabel) { model.moveQueue(episode.id, 1); moved(position + 2); true })
                            }
                        }.pointerInput(episode.id) {
                            detectDragGesturesAfterLongPress(onDragStart = { position ->
                                // Cover and overflow retain their own interactions. The rest of
                                // the native row is the reorder target, without a permanent handle.
                                val inset = 80.dp.toPx()
                                val inHeader = position.y <= 92.dp.toPx()
                                if (inHeader && position.x >= inset && position.x < size.width - 64.dp.toPx()) {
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
                                    val drop = BrinkQueueDragPolicy.dropIndex(dragQueue, currentQueue, order, episode.id)
                                    if (drop != null) model.moveQueuedTo(episode.id, drop)
                                    // A committed drop keeps the dragged order on screen: [currentQueue] still holds the
                                    // queue from before the move until the next recomposition, so restoring it snapped the
                                    // row back for a frame. The effect on (queue, dragged) then adopts the real queue.
                                    else order = currentQueue
                                    dragged = null; feedback(BrinkHaptic.DragEnd)
                                }
                            }, onDragCancel = {
                                if (dragged == episode.id) {
                                    dragged = null; order = currentQueue; feedback(BrinkHaptic.DragEnd)
                                }
                            })
                        }
                    val remaining = BrinkQueueListeningTime.remaining(
                        BrinkQueueDuration(episode.id, episode.showId, BrinkQueueListeningTime.duration(episode.durationSeconds)),
                        state.resumes, state.completed, state.playbackSettings.speed, state.showPreferences,
                        timed || state.playbackSettings.adjustRemainingTime)
                    val menuContent: @Composable () -> Unit = {
                        BrinkEpisodePopup(menu, episode, brinkEpisodeArtwork(episode, BrinkArtworkSurface.UpNext), close = { menu = false }) {
                            buildList {
                                add(BrinkMenuEntry(stringResource(R.string.brink_ui_play_episode_b717b4), enabled = readable && state.connected && !state.bulkWorking, icon = BrinkSymbols.PlayArrow) { menu = false; feedback(BrinkHaptic.Press); play(episode) })
                                add(BrinkMenuEntry(stringResource(R.string.brink_ui_episode_details_8476bd), enabled = readable, icon = BrinkSymbols.Info) { menu = false; feedback(BrinkHaptic.Press); openEpisode(episode.id) })
                                add(BrinkMenuEntry(stringResource(R.string.brink_ui_go_to_show_7a36ae), enabled = readable, icon = BrinkSymbols.Podcasts) { menu = false; feedback(BrinkHaptic.Press); show(episode.showId) })
                                add(brinkPlaylistMenuEntry(episode.id, state, model) { menu = false })
                                brinkEpisodeDownloadMenuEntry(episode, state, model) { menu = false }?.let { add(it) }
                                if (!filtering && (positions[episode.id] ?: -1) > 0) {
                                    add(BrinkMenuEntry(stringResource(R.string.brink_label_move_to_top), icon = BrinkSymbols.VerticalAlignTop) { menu = false; model.moveQueuedTo(episode.id, 0) })
                                }
                                // One step at a time for a mouse or keyboard, where the long-press drag isn't available.
                                if (!filtering && (positions[episode.id] ?: -1) > 1) {
                                    add(BrinkMenuEntry(moveEarlierLabel, icon = BrinkSymbols.ArrowUpward) { menu = false; model.moveQueue(episode.id, -1) })
                                }
                                if (!filtering && (positions[episode.id] ?: -1) in 0 until order.lastIndex - 1) {
                                    add(BrinkMenuEntry(moveLaterLabel, icon = BrinkSymbols.ArrowDownward) { menu = false; model.moveQueue(episode.id, 1) })
                                }
                                if (!filtering && (positions[episode.id] ?: -1) in 0 until order.lastIndex) {
                                    add(BrinkMenuEntry(stringResource(R.string.brink_label_move_to_bottom), icon = BrinkSymbols.VerticalAlignBottom) { menu = false; model.moveQueuedTo(episode.id, order.lastIndex) })
                                }
                                add(BrinkMenuEntry(stringResource(R.string.brink_ui_remove_from_up_next_357fcf), icon = BrinkSymbols.RemoveCircleOutline) { menu = false; feedback(BrinkHaptic.Confirm); model.removeQueued(episode.id) })
                            }
                        }
                    }
                    val tapToPlay = state.playbackSettings.upNextTapToPlay
                    val enabled = readable && !state.bulkWorking && (!tapToPlay || state.connected)
                    val selecting = selection.active
                    BrinkFeedEpisodeCard(episode, state, surface = BrinkArtworkSurface.UpNext,
                        onOpen = if (selecting) ({ selection.toggle(episode.id) }) else open,
                        compact = compactCards,
                        showDescription = true,
                        metadata = when {
                            !online && state.downloads[episode.id]?.status != android.app.DownloadManager.STATUS_SUCCESSFUL -> notDownloadedNote
                            episode.id in autoOwned -> autoAddedNote
                            else -> null
                        },
                        onShow = if (selecting || tapToPlay) null else ({ show(episode.showId) }),
                        onContextMenu = if (selecting) null else ({ menu = true }),
                        modifier = if (selecting || filtering) Modifier else moveModifier, enabled = selecting || enabled,
                        trailing = {
                            if (selecting) Checkbox(episode.id in selection.ids, onCheckedChange = null)
                            else if (compactCards) Box {
                                    val playing = state.current?.id == episode.id && state.playing
                                    val tint = rememberEpisodePlayTint(episode.artwork, brinkEpisodeArtwork(episode, BrinkArtworkSurface.UpNext), MaterialTheme.colorScheme.surface)
                                    BrinkCompactEpisodeAction(episode, playing, state.connected, tint,
                                        onClick = { feedback(BrinkHaptic.Press); if (playing) model.togglePlayback() else play(episode) },
                                        onOptions = { feedback(BrinkHaptic.Press); menu = true })
                                menuContent()
                            }
                        },
                    ) { colors ->
                        if (editingMix && !selecting && position >= 0) {
                            BrinkSheetOrderButtons(episode.title, position, lastPosition, enabled,
                                extra = BrinkIconAction(BrinkSymbols.RemoveCircleOutline,
                                    stringResource(R.string.brink_mix_remove, episode.title), enabled) {
                                    model.removeQueued(episode.id)
                                }) { delta -> model.moveQueue(episode.id, delta) }
                        } else if (!selecting && !compactCards) MaterialTheme(colorScheme = colors) {
                            val label = if (remaining == null) brinkUiLabel("Play") else {
                                stringResource(R.string.brink_queue_play_time, brinkDuration(remaining))
                            }
                            Box(contentAlignment = Alignment.BottomEnd) {
                                BrinkEpisodeButtons(episode, state, model, { play(episode) }, playLabel = label, showQueue = false,
                                    artworkSurface = BrinkArtworkSurface.UpNext, onMore = { feedback(BrinkHaptic.Press); menu = true })
                                if (menu) Box { menuContent() }
                            }
                        }
                    }
                }
                }
            }
            }
        }
        if (visibleCount < filtered.size) item(key = "queue-more", contentType = "queue-more") {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { feedback(BrinkHaptic.Selection); visibleCount = (visibleCount + 50).coerceAtMost(filtered.size) },
                modifier = Modifier.fillMaxWidth()) {
                Text(stringResource(R.string.brink_label_load_more_of, renderedIds.size, filtered.size))
            }
        }
        if (showEarlier) item(key = "earlier-header", contentType = "earlier-header") {
            val expanded = stringResource(R.string.brink_p15_un_expanded)
            val collapsed = stringResource(R.string.brink_p15_un_collapsed)
            ListItem(content = { Text(stringResource(R.string.brink_p15_un_earlier, earlier.size), style = MaterialTheme.typography.titleMediumEmphasized) },
                trailingContent = { Icon(if (earlierOpen) BrinkSymbols.ExpandLess else BrinkSymbols.ExpandMore, null) },
                onClick = { feedback(BrinkHaptic.Selection); earlierOpen = !earlierOpen },
                modifier = Modifier.padding(horizontal = if (isRoot) 0.dp else pageGutter)
                    .semantics { stateDescription = if (earlierOpen) expanded else collapsed },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surface))
        }
        if (showEarlier && earlierOpen) {
            items(earlier, key = { "earlier:$it" }, contentType = { "earlier-episode" }) { id ->
                val episode = queuePreview(earlierEpisodes[id] ?: return@items, model, epoch, readable, online, state.catalogVersion)
                BrinkEpisodeSwipe(enabled = readable && !state.bulkWorking, episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(),
                    leading = emptyList(),
                    trailing = listOf(BrinkSwipeAction("Remove", BrinkSymbols.RemoveCircleOutline, dismisses = true) { model.removeKeptPlayed(listOf(episode.id)) }),
                    shape = MaterialTheme.shapes.extraLarge) {
                    EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                        { model.like(episode.id) }, onPlaylist = { model.requestPlaylist(episode.id) }, model = model,
                        openDetails = { openEpisode(episode.id) },
                        horizontalPadding = if (isRoot) BrinkSpacing.space0 else pageGutter,
                        extraMenu = { dismiss ->
                            BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_un_remove_earlier)) },
                                leadingIcon = { Icon(BrinkSymbols.RemoveCircleOutline, null) }, enabled = readable,
                                onClick = { dismiss(); feedback(BrinkHaptic.Confirm); model.removeKeptPlayed(listOf(episode.id)) })
                        })
                }
            }
            item(key = "earlier-clear", contentType = "earlier-clear") {
                TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.removeKeptPlayed(kept) }, enabled = readable && !state.bulkWorking,
                    modifier = Modifier.fillMaxWidth(), shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_p15_un_clear_earlier))
                }
            }
        }
        if (filtering && readySearch != null && filtered.isEmpty() && order.isNotEmpty()) item(key = "queue-no-matches", contentType = "queue-no-matches") {
            if (readySearch.failed) EmptyCollection(stringResource(R.string.brink_queue_search_failed), "",
                icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, compact = !isRoot, centerInList = isRoot) {
                BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), BrinkSymbols.Refresh) { metadataAttempt++ }
            } else EmptyCollection(stringResource(R.string.brink_empty_queue_search), stringResource(if (timed) R.string.brink_queue_fit_empty else R.string.brink_empty_search_support),
                icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, compact = !isRoot, centerInList = isRoot) {
                BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { searchText = ""; minutes = 0 }
            }
        }
        if (order.isEmpty() && state.queue.isEmpty()) item(key = "empty-queue", contentType = "empty-queue") {
            if (readable) EmptyCollection(stringResource(R.string.brink_empty_queue),
                stringResource(R.string.brink_ui_add_episodes_to_up_next_from_their_menus_2c95cc),
                icon = BrinkSymbols.UpNext, style = BrinkEmptyStyle.Queue, compact = !isRoot,
                centerInList = isRoot,
                action = openInbox?.let { open -> { BrinkEmptyAction(stringResource(R.string.brink_queue_open_inbox), BrinkSymbols.Podcasts, open) } })
            else if (!state.loadFailed) BrinkFeedSkeleton(compact = compactCards, horizontal = if (isRoot) 0.dp else pageGutter)
        }
    }
    }
    if (selectionReady) BrinkBulkSelectionBar(selection, state, model, renderedIds,
        upNextToolbar = state.playbackSettings.upNextToolbar, onCustomizeToolbar = { toolbarSheet = true })
    }
    }
    if (sortVisible) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_up_next_order_53c42f), { sortVisible = false }, headerIcon = BrinkSymbols.Sort) { dismiss ->
        // Line the intro up with the section headings below it, and keep it off the first heading.
        item { Text(stringResource(R.string.brink_ui_reorders_waiting_episodes_while_keeping_the_curren_9cdb48),
            Modifier.padding(horizontal = BrinkSpacing.space50).padding(bottom = BrinkSpacing.space200),
            style = MaterialTheme.typography.bodyMedium) }
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_queue_order_9da795), stringResource(R.string.brink_ui_duration_orders_account_for_time_already_listened_ba1a95)) {
            BrinkQueueSort.entries.forEach { mode -> BrinkSettingsAction(mode.label, "", BrinkSymbols.Sort,
                readable && !state.bulkWorking && order.size > 1) { feedback(BrinkHaptic.Confirm); model.sortQueue(mode); dismiss() } }
        } }
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_clear_83b12c), stringResource(R.string.brink_ui_remove_every_waiting_episode_the_playing_episode_s_e800ad)) {
            val count = pluralStringResource(R.plurals.brink_queue_episodes, order.size, order.size)
            BrinkSettingsAction(stringResource(R.string.brink_ui_clear_up_next_c7598e), count, BrinkSymbols.ClearAll,
                readable && !state.bulkWorking && order.isNotEmpty()) { feedback(BrinkHaptic.Press); dismiss(); clearConfirm = true }
        } }
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_save_1509f5), stringResource(R.string.brink_ui_keep_a_copy_of_the_current_episode_and_up_next_as__bf7090)) {
            val size = order.size + if (state.current != null) 1 else 0
            val count = pluralStringResource(R.plurals.brink_queue_episodes, size, size)
            BrinkSettingsAction(stringResource(R.string.brink_ui_save_as_playlist_c9d4c2), count, BrinkSymbols.PlaylistAdd,
                readable && !state.bulkWorking && (order.isNotEmpty() || state.current != null)) { feedback(BrinkHaptic.Confirm); model.saveUpNextAsPlaylist(); dismiss() }
        } }
    }
    if (clearConfirm) BrinkClearQueueDialog(order.size, onConfirm = { clearConfirm = false; feedback(BrinkHaptic.Confirm); model.clearQueue() },
        onDismiss = { clearConfirm = false })
    if (markPlayedConfirm) BrinkAlertDialog(onDismissRequest = { markPlayedConfirm = false },
        title = { Text(stringResource(R.string.brink_p15_mark_up_next_played_title)) },
        text = { Text(pluralStringResource(R.plurals.brink_p15_mark_up_next_played_body, order.size, order.size)) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
            markPlayedConfirm = false; feedback(BrinkHaptic.Confirm)
            // The waiting episodes only: the one playing keeps going. Queue history keeps the order to restore.
            model.bulkEpisodes(order.filter { it != state.current?.id }, BrinkBulkAction.MarkPlayed)
        }) { Text(stringResource(R.string.brink_p15_mark_all_played)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { markPlayedConfirm = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (toolbarSheet) BrinkUpNextToolbarSheet(state, model, readable) { toolbarSheet = false }
    if (historyVisible) BrinkQueueHistorySheet(enabled = readable && state.connected && !state.bulkWorking,
        pending = state.queueSet, currentId = state.current?.id,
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
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_clear_up_next_d4dec0)) },
        text = { Text(stringResource(R.string.brink_label_remove_waiting_episodes_the_playing_episode_keeps_play, count)) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = onConfirm) { Text(stringResource(R.string.brink_ui_clear_83b12c)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}
