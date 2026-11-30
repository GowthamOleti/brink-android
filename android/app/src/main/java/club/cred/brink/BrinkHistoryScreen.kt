@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarToday
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val HISTORY_PAGE_SIZE = 50
private data class BrinkHistoryPage(val query: String, val episodes: List<Episode>, val total: Int, val hasMore: Boolean)

@Composable
internal fun BrinkHistoryScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, onBack: (() -> Unit)?) {
    var search by rememberSaveable { mutableStateOf("") }
    val query = search.trim()
    var limit by rememberSaveable(query) { mutableIntStateOf(HISTORY_PAGE_SIZE) }
    var retry by remember { mutableIntStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    val ids = remember(state.history) { state.history.map { it.episodeId } }
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val pageMemory = BrinkPageMemory.key("history")
    val page by produceState<BrinkHistoryPage?>(BrinkPageMemory.get(pageMemory), ids, query, limit, state.catalogVersion, readable, retry) {
        failed = false
        loading = true
        if (!readable) { value = null; return@produceState }
        if (query.isNotEmpty()) delay(200)
        try {
            value = BrinkPageMemory.remember(pageMemory, model.readCatalog { app, check ->
                val rows = ArrayList<Episode>(limit)
                var matches = 0
                for (episode in batchedPreviews(app, ids, check)) {
                    if (!episode.matchesCollectionQuery(query)) continue
                    matches++
                    if (rows.size < limit) rows.add(episode)
                    else if (query.isEmpty()) break
                }
                BrinkHistoryPage(query, rows, if (query.isEmpty()) ids.size else matches, matches > limit)
            })
            loading = false
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            failed = true
            loading = false
        }
    }
    val ready = page?.takeIf { it.query == query && readable }
    val episodes = ready?.episodes.orEmpty()
    val shownIds = remember(episodes) { episodes.map { it.id } }
    val selection = rememberBrinkEpisodeSelection("saved:History:$query")
    LaunchedEffect(ready, selection) { if (ready != null) selection.prune(shownIds.toSet()) }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val groups = remember(episodes, state.history, zone) {
        val times = state.history.associate { it.episodeId to it.lastPlayedAt }
        episodes.groupBy { episode -> times[episode.id]?.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() } }
    }
    val locale = LocalConfiguration.current.locales[0]
    val dates = remember(locale) { DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG).withLocale(locale) }
    val count = remember(ids.size, locale) { NumberFormat.getIntegerInstance(locale).format(ids.size) }

    var selectionHeight by remember { mutableIntStateOf(0) }
    val selectionPadding = with(LocalDensity.current) { if (selection.active) selectionHeight.toDp() else 0.dp }
    val bottomInset = LocalBrinkPageBottomInset.current
    Box(Modifier.fillMaxSize().imePadding()) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = brinkPageContentPadding(horizontal = BrinkSpacing.large,
            additionalBottom = selectionPadding)) {
            if (!selection.active) {
                item(key = "history-header") {
                    // History couldn't be cleared at all; nothing called clearHistory.
                    var confirmClear by remember { mutableStateOf(false) }
                    val actions: (@Composable () -> Unit)? = if (episodes.isNotEmpty()) ({
                        BrinkIconActionGroup(listOf(BrinkIconAction(Icons.Default.Checklist,
                            stringResource(R.string.brink_ui_select_2a7802), !state.bulkWorking) { selection.start() },
                            BrinkIconAction(Icons.Default.DeleteSweep, stringResource(R.string.brink_history_clear_action), !state.bulkWorking && !state.restoring) { confirmClear = true }))
                    }) else null
                    if (confirmClear) BrinkAlertDialog(onDismissRequest = { confirmClear = false },
                        title = { Text(stringResource(R.string.brink_history_clear_title)) },
                        text = { Text(stringResource(R.string.brink_history_clear_message)) },
                        confirmButton = { TextButton(onClick = { confirmClear = false; model.clearHistory() }) { Text(stringResource(R.string.brink_ui_clear_83b12c)) } },
                        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
                    BrinkPageHeader(brinkUiLabel("Listening history"), Modifier.padding(bottom = BrinkSpacing.large), onBack = onBack, actions = actions)
                }
                if (ids.isNotEmpty()) item(key = "history-summary") {
                    BrinkListeningHero(stringResource(R.string.brink_history_episodes), count, caption = null,
                        Icons.Default.History, MaterialShapes.Cookie6Sided, accent = 2,
                        modifier = Modifier.padding(bottom = BrinkSpacing.large))
                }
                item(key = "history-search") {
                    Box(Modifier.padding(bottom = BrinkSpacing.medium)) {
                        BrinkPageSearchField(search, stringResource(R.string.brink_search_collection)) { search = it.take(120) }
                    }
                }
            }
            if (ready == null && !failed) item(key = "history-loading") {
                BrinkRowSkeletons(episode = true)
            } else if (ready != null && episodes.isEmpty() && !failed) item(key = "history-empty") {
                if (query.isEmpty()) EmptyCollection(stringResource(R.string.brink_history_no_episodes),
                    stringResource(R.string.brink_history_empty_detail), Icons.Default.History, compact = true)
                else EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_history_search_empty),
                    Icons.Default.Search, BrinkEmptyStyle.Search, compact = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { search = "" }
                }
            }
            groups.entries.forEachIndexed { groupIndex, (day, rows) ->
                item(key = "day:$day", contentType = "history-date") {
                    val label = when (day) {
                        null -> stringResource(R.string.brink_history_undated)
                        today -> stringResource(R.string.brink_ui_today_2b065c)
                        today.minusDays(1) -> stringResource(R.string.brink_history_yesterday)
                        else -> day.format(dates)
                    }
                    BrinkHistoryDate(label, groupIndex, brinkAnimateItem())
                }
                itemsIndexed(rows, key = { _, episode -> "episode:${episode.id}" }, contentType = { _, _ -> "history-episode" }) { index, episode ->
                    val top = if (index == 0) 24.dp else 4.dp
                    val bottom = if (index == rows.lastIndex) 24.dp else 4.dp
                    Surface(brinkAnimateItem().fillMaxWidth().padding(bottom = 2.dp),
                        shape = RoundedCornerShape(topStart = top, topEnd = top, bottomStart = bottom, bottomEnd = bottom),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                        EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                            { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection, showDivider = false)
                    }
                }
            }
            if (failed) item(key = "history-error") {
                EmptyCollection(stringResource(R.string.brink_history_search_failed), "", Icons.Default.History, compact = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087)) { retry++ }
                }
            } else if (ready?.hasMore == true) item(key = "history-more") {
                FilledTonalButton(onClick = { limit += HISTORY_PAGE_SIZE }, enabled = !loading, shapes = ButtonDefaults.shapes(),
                    modifier = Modifier.fillMaxWidth().padding(top = BrinkSpacing.large)) {
                    if (loading) BrinkControlLoadingIndicator(MaterialTheme.colorScheme.primary, size = 24.dp)
                    else Text(stringResource(R.string.brink_history_more, episodes.size, ready.total))
                }
            }
        }
        if (selection.active) Box(Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset)
            .onSizeChanged { selectionHeight = it.height }) {
            BrinkBulkSelectionBar(selection, state, model, shownIds)
        }
    }
}

@Composable
private fun BrinkHistoryDate(label: String, index: Int, modifier: Modifier) {
    val (container, ink) = brinkPastelPair(index + 1)
    Surface(modifier.padding(top = BrinkSpacing.medium, bottom = BrinkSpacing.medium),
        shape = MaterialTheme.shapes.extraLarge, color = container, contentColor = ink) {
        Row(Modifier.padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            Icon(Icons.Default.CalendarToday, null, Modifier.size(16.dp))
            Text(label, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmallEmphasized)
        }
    }
}
