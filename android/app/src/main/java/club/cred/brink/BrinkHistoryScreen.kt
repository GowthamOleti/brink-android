@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val HISTORY_PAGE_SIZE = 50
private data class BrinkHistoryRequest(val query: String, val filter: BrinkHistoryFilter, val sort: BrinkHistorySort)
private data class BrinkHistoryPage(val request: BrinkHistoryRequest, val episodes: List<Episode>, val total: Int, val limit: Int)

@Composable
internal fun BrinkHistoryScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    openEpisode: (String) -> Unit, onBack: (() -> Unit)?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var search by rememberSaveable { mutableStateOf("") }
    val query = search.trim()
    var filter by rememberSaveable { mutableStateOf(BrinkHistoryFilter.All) }
    var sort by rememberSaveable { mutableStateOf(BrinkHistoryPolicy.savedSort(context)) }
    val request = BrinkHistoryRequest(query, filter, sort)
    var limit by rememberSaveable(request) { mutableIntStateOf(HISTORY_PAGE_SIZE) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    val ids = remember(state.history) { state.history.map { it.episodeId } }
    val counts = remember(state.history, state.completed, state.resumes) {
        BrinkHistoryPolicy.counts(state.history, state.completed, state.resumes)
    }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val locale = LocalConfiguration.current.locales[0]
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val pageMemory = BrinkPageMemory.key("history")
    val page by produceState<BrinkHistoryPage?>(BrinkPageMemory.get(pageMemory), state.history, state.completed, request, limit,
        state.catalogVersion, readable, retry) {
        failed = false
        loading = true
        if (!readable) { value = null; return@produceState }
        if (query.isNotEmpty()) delay(200)
        val entries = state.history.filter { BrinkHistoryPolicy.matches(filter, it, state.completed, state.resumes) }
        try {
            value = BrinkPageMemory.remember(pageMemory, model.readCatalog { app, check ->
                val needsKeys = query.isNotEmpty() || sort == BrinkHistorySort.ShowName || sort == BrinkHistorySort.Length
                val ordered = if (!needsKeys) BrinkHistoryPolicy.order(entries, sort, null, today, zone, locale) else {
                    // Keep only the sort fields of each matching preview (History holds at most 500 rows).
                    val keys = HashMap<String, BrinkHistorySortKey>()
                    for (episode in batchedPreviews(app, entries.map { it.episodeId }, check)) {
                        if (episode.matchesCollectionQuery(query)) keys[episode.id] = BrinkHistorySortKey(episode.showTitle, episode.title, episode.durationSeconds)
                    }
                    BrinkHistoryPolicy.order(entries.filter { it.episodeId in keys }, sort, keys, today, zone, locale)
                }
                val rows = batchedPreviews(app, ordered.take(limit), check).toList()
                BrinkHistoryPage(request, rows, ordered.size, limit)
            })
            loading = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            failed = true
            loading = false
        }
    }
    val ready = page?.takeIf { it.request == request && readable }
    val displayed = ready ?: page?.takeIf { readable && !failed && it.request.query == query }
    val episodes = remember(displayed, ids) {
        // The last cached page may still be on-screen while the new page loads.
        val currentIds = ids.toHashSet()
        displayed?.episodes.orEmpty().filter { it.id in currentIds }
    }
    val shownIds = remember(episodes) { episodes.map { it.id } }
    val selection = rememberBrinkEpisodeSelection("saved:History:$query:$filter")
    LaunchedEffect(ready, selection) { if (ready != null) selection.prune(shownIds.toSet()) }
    val groups = remember(episodes, state.history, zone, today) {
        val times = state.history.associate { it.episodeId to it.lastPlayedAt }
        // Rows arrive in section order, so grouping keeps that order.
        episodes.groupBy { episode -> BrinkHistoryPolicy.bucket(times[episode.id] ?: 0L, today, zone) }
    }
    val monthFormat = remember(locale) {
        DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, "MMMMyyyy"), locale)
    }
    val listState = rememberLazyListState()
    var previousRequest by remember { mutableStateOf(request) }
    LaunchedEffect(request) {
        if (previousRequest != request) {
            previousRequest = request
            listState.scrollToItem(0)
        }
    }
    val more = ready != null && ready.total > ready.limit
    LaunchedEffect(ready, failed, limit) {
        if (failed || ready == null || !more || ready.limit != limit) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            BrinkEpisodePaging.nearEnd(info.visibleItemsInfo.lastOrNull()?.index ?: -1, info.totalItemsCount)
        }.collect { nearEnd ->
            if (nearEnd) limit = (ready.limit + HISTORY_PAGE_SIZE).coerceAtMost(ready.total)
        }
    }
    val unrendered = if (ready == null) 0 else (ready.total - ready.limit).coerceAtLeast(0)
    val title = stringResource(R.string.brink_ui_listening_history_bd9991)
    val hasHero = episodes.isNotEmpty() && !selection.active && query.isEmpty() && filter == BrinkHistoryFilter.All
    val pastHero by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex > 0 } }

    // History couldn't be cleared at all; nothing called clearHistory.
    var confirmClear by remember { mutableStateOf(false) }
    var confirmRemove by remember { mutableStateOf<List<String>?>(null) }
    var sortMenu by remember { mutableStateOf(false) }
    val sortLabels = mapOf(BrinkHistorySort.Recent to stringResource(R.string.brink_p15_history_sort_recent),
        BrinkHistorySort.Oldest to stringResource(R.string.brink_p15_history_sort_oldest),
        BrinkHistorySort.ShowName to stringResource(R.string.brink_p15_history_sort_show),
        BrinkHistorySort.Length to stringResource(R.string.brink_p15_history_sort_length))
    val actions: (@Composable () -> Unit)? = if (ids.isNotEmpty() && !selection.active) ({
        BrinkIconActionGroup(listOf(
            BrinkIconAction(BrinkSymbols.Sort, stringResource(R.string.brink_p15_history_sort), !state.bulkWorking) { sortMenu = true },
            BrinkIconAction(BrinkSymbols.Checklist, stringResource(R.string.brink_ui_select_2a7802), !state.bulkWorking && episodes.isNotEmpty()) { selection.start() },
            BrinkIconAction(BrinkSymbols.DeleteSweep, stringResource(R.string.brink_ui_clear_history_496121), !state.bulkWorking && !state.restoring) { confirmClear = true }),
            menuAnchor = 0) {
            BrinkMoreMenu(sortMenu, { sortMenu = false }) {
                BrinkHistorySort.entries.forEachIndexed { index, option ->
                    BrinkMenuChoice(index, BrinkHistorySort.entries.size, option == sort, text = { Text(sortLabels.getValue(option)) },
                        onClick = {
                            sortMenu = false
                            if (option != sort) { sort = option; BrinkHistoryPolicy.saveSort(context, option) }
                        })
                }
            }
        }
    }) else null
    if (confirmClear) BrinkAlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text(stringResource(R.string.brink_ui_clear_listening_history_5076df)) },
        text = { Text(stringResource(R.string.brink_ui_removes_the_list_of_episodes_you_ve_play_ce59e9)) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirmClear = false; model.clearHistory() }) { Text(stringResource(R.string.brink_ui_clear_83b12c)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirmClear = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    confirmRemove?.let { chosen ->
        BrinkAlertDialog(onDismissRequest = { confirmRemove = null },
            title = { Text(pluralStringResource(R.plurals.brink_p15_history_remove_title, chosen.size, chosen.size)) },
            text = { Text(stringResource(R.string.brink_p15_history_remove_detail)) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                confirmRemove = null
                model.removeFromHistory(chosen)
                selection.clear()
            }) { Text(pluralStringResource(R.plurals.brink_p15_history_remove_confirm, chosen.size, chosen.size)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirmRemove = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    val padding = brinkPageContentPadding(additionalBottom = selection.toolbarInset())
    BrinkFloatingTopBarPage(rememberBrinkScrollEdge(listState), Modifier.fillMaxSize().imePadding(), bar = {
        Column {
            BrinkCollectionTopBar(if (hasHero && !pastHero) "" else title, onBack) { actions?.invoke() }
            if (episodes.isNotEmpty()) LinearProgressIndicator(
                progress = { listState.historyProgress(unrendered) },
                modifier = Modifier.fillMaxWidth().height(4.dp),
                color = MaterialTheme.colorScheme.onSurface,
                trackColor = MaterialTheme.colorScheme.surfaceVariant,
            )
        }
    }) { scroll, barHeight ->
        LazyColumn(Modifier.fillMaxSize().then(scroll), state = listState,
            contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                top = barHeight + BrinkSpacing.space100, bottom = padding.calculateBottomPadding())) {
            if (!selection.active) {
                if (hasHero) item(key = "history-summary") {
                    BrinkCollectionHero(title = title, category = stringResource(R.string.brink_ui_recently_played_71592f),
                        summary = pluralStringResource(R.plurals.brink_queue_episodes, ids.size, ids.size),
                        artwork = episodes.take(8), icon = BrinkLibraryCollection.History.icon,
                        accent = brinkPastelPair(BrinkLibraryCollection.History.accent),
                        playLabel = "", enabled = false, onPlay = null, onPlayLater = null)
                }
                item(key = "history-search") {
                    Box(Modifier.padding(bottom = BrinkSpacing.space100)) {
                        BrinkPageSearchField(search, stringResource(R.string.brink_p15_history_search)) { search = it.take(120) }
                    }
                }
                if (ids.isNotEmpty()) item(key = "history-filter") {
                    BrinkHistoryFilterRow(filter, counts, locale, Modifier.padding(bottom = BrinkSpacing.space100)) { filter = it }
                }
            }
            if (ready == null && episodes.isEmpty() && !failed) item(key = "history-loading") {
                BrinkRowSkeletons(episode = true)
            } else if (ready != null && episodes.isEmpty() && !failed) item(key = "history-empty") {
                when {
                    ids.isEmpty() -> EmptyCollection(stringResource(R.string.brink_history_no_episodes),
                        stringResource(R.string.brink_history_empty_detail), icon = BrinkSymbols.History, centerInList = true)
                    query.isNotEmpty() -> EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_history_search_empty),
                        icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { search = "" }
                    }
                    else -> EmptyCollection(stringResource(if (filter == BrinkHistoryFilter.Played) R.string.brink_p15_history_none_played
                        else R.string.brink_p15_history_none_in_progress), "", icon = BrinkSymbols.History, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_p15_history_show_all)) { filter = BrinkHistoryFilter.All }
                    }
                }
            }
            groups.entries.forEachIndexed { groupIndex, (bucket, rows) ->
                item(key = "day:$bucket", contentType = "history-date") {
                    val label = when (bucket) {
                        BrinkHistoryBucket.Undated -> stringResource(R.string.brink_history_undated)
                        BrinkHistoryBucket.Today -> stringResource(R.string.brink_ui_today_2b065c)
                        BrinkHistoryBucket.Yesterday -> stringResource(R.string.brink_history_yesterday)
                        BrinkHistoryBucket.ThisWeek -> stringResource(R.string.brink_p15_history_this_week)
                        BrinkHistoryBucket.ThisMonth -> stringResource(R.string.brink_p15_history_this_month)
                        is BrinkHistoryBucket.Month -> bucket.month.format(monthFormat)
                    }
                    BrinkHistoryDate(label, groupIndex, Modifier.brinkAnimateItem(this))
                }
                items(rows, key = { "episode:${it.id}" }, contentType = { "history-episode" }) { episode ->
                    val played = episode.id in state.completed
                    val percent = if (played) null else BrinkHistoryPolicy.percentListened(
                        state.resumes[episode.id]?.positionMs ?: 0L, episode.durationSeconds)
                    val status = percent?.let { stringResource(R.string.brink_p15_history_percent_listened, it) }
                    EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                        { model.like(episode.id) }, onPlaylist = { model.requestPlaylist(episode.id) }, model = model, selection = selection,
                        modifier = Modifier.brinkAnimateItem(this), horizontalPadding = BrinkSpacing.space0,
                        openDetails = { openEpisode(episode.id) }, preferPlayback = true,
                        statusLabel = status, showPlayedLabel = false, tapSurface = BrinkEpisodeTapSurface.Library,
                        extraMenu = { dismiss ->
                            BrinkMoreItem(
                                text = { Text(stringResource(R.string.brink_remove_from_listening_history)) },
                                leadingIcon = { Icon(BrinkSymbols.RemoveCircleOutline, contentDescription = null) },
                                enabled = !state.restoring && !state.loadFailed,
                                onClick = { dismiss(); model.removeFromHistory(episode.id) },
                            )
                        })
                }
            }
            if (failed) item(key = "history-error") {
                EmptyCollection(stringResource(R.string.brink_history_search_failed), "", icon = BrinkSymbols.History, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087)) { retry++ }
                }
            } else if (more && loading) item(key = "history-more") {
                Box(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space200), contentAlignment = Alignment.Center) {
                    BrinkControlLoadingIndicator(MaterialTheme.colorScheme.primary, size = 24.dp)
                }
            }
        }
        BrinkBulkSelectionBar(selection, state, model, shownIds, onRemoveFromHistory = { chosen ->
            if (chosen.isNotEmpty()) confirmRemove = chosen
        })
    }
}

// Count fractions of rows so a tall stack and a short date heading each advance smoothly.
private fun LazyListState.historyProgress(unrendered: Int): Float {
    val info = layoutInfo
    val first = info.visibleItemsInfo.firstOrNull() ?: return 0f
    val last = info.visibleItemsInfo.last()
    val above = (info.viewportStartOffset - first.offset).toFloat() / first.size.coerceAtLeast(1)
    val below = (last.offset + last.size - info.viewportEndOffset).toFloat() / last.size.coerceAtLeast(1)
    val passed = if (canScrollBackward) first.index + above.coerceIn(0f, 1f) else 0f
    val remaining = if (canScrollForward) info.totalItemsCount - last.index - 1 + below.coerceIn(0f, 1f) else 0f
    return historyScrollProgress(passed, remaining, unrendered)
}

internal fun historyScrollProgress(passed: Float, remaining: Float, unrendered: Int): Float =
    if (passed <= 0f) 0f else passed / (passed + remaining + unrendered)

/** All / In progress / Played as one M3 Expressive connected group, each with its count. */
@Composable
private fun BrinkHistoryFilterRow(selected: BrinkHistoryFilter, counts: Map<BrinkHistoryFilter, Int>, locale: java.util.Locale,
    modifier: Modifier = Modifier, change: (BrinkHistoryFilter) -> Unit) {
    val labels = mapOf(BrinkHistoryFilter.All to stringResource(R.string.brink_p15_history_all),
        BrinkHistoryFilter.InProgress to stringResource(R.string.brink_p15_history_in_progress),
        BrinkHistoryFilter.Played to stringResource(R.string.brink_p15_history_played))
    val numbers = remember(locale) { NumberFormat.getIntegerInstance(locale) }
    BrinkSegmentedChoices(BrinkHistoryFilter.entries, selected, modifier, label = { option ->
        stringResource(R.string.brink_p15_history_filter_count, labels.getValue(option), numbers.format(counts[option] ?: 0))
    }, change = change)
}

@Composable
private fun BrinkHistoryDate(label: String, index: Int, modifier: Modifier) {
    val (container, ink) = brinkPastelPair(index + 1)
    Surface(modifier.padding(top = BrinkSpacing.space100, bottom = BrinkSpacing.space100),
        shape = MaterialTheme.shapes.extraLarge, color = container, contentColor = ink) {
        Row(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Icon(BrinkSymbols.CalendarToday, null, Modifier.size(16.dp))
            Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized)
        }
    }
}
