@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import club.cred.brink.thirdparty.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private data class DownloadSearchMatches(val query: String, val ids: Set<String>)

private data class DownloadEpisodeRead(val epoch: Long, val requested: Set<String>, val episodes: Map<String, Episode>, val failed: Boolean = false,
    val catalog: Long = -1)

@Composable
internal fun BrinkDownloadsScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, onBack: (() -> Unit)?) {
    var management by remember { mutableStateOf<BrinkDownloadManagementAction?>(null) }
    var menu by remember { mutableStateOf(false) }
    var repair by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(PocketDownloadFilter.All) }
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val presentations = remember(state.downloads) { state.downloads.mapValues { presentDownload(it.value) } }
    var search by rememberSaveable { mutableStateOf("") }
    val query = search.trim()
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val downloadIds = state.downloads.keys
    val matches by produceState<DownloadSearchMatches?>(null, query, downloadIds, epoch, readable, state.catalogVersion) {
        value = null
        if (query.isEmpty() || !readable) return@produceState
        delay(200)
        val matchingIds = withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            downloadIds.filterTo(HashSet()) { id ->
                task.ensureActive()
                model.episodePreview(id)?.matchesCollectionQuery(query) == true
            }
        }
        value = DownloadSearchMatches(query, matchingIds)
    }
    val matchingIds = matches?.takeIf { it.query == query && readable }?.ids
    val entries = remember(state.downloads, presentations, filter, query, matchingIds) {
        state.downloads.values
            .filter { (query.isEmpty() || matchingIds?.contains(it.episodeId) == true) && filter.includes(presentations.getValue(it.episodeId)) }
            .sortedWith(compareBy<OfflineDownload> { if (presentations.getValue(it.episodeId).phase.cancellable) 0 else 1 }.thenByDescending { it.downloadId })
    }
    var visibleCount by rememberSaveable(filter, query) { mutableIntStateOf(50) }
    val page = remember(entries, visibleCount) { entries.take(visibleCount) }
    val pageIds = remember(page) { page.map { it.episodeId } }
    var metadataAttempt by remember { mutableIntStateOf(0) }
    // Running downloads sort first, so each finished download reorders the page. Key on membership, and
    // reuse rows already read for this catalogue revision instead of re-reading and replacing every row.
    val pageIdSet = remember(pageIds) { pageIds.toSet() }
    val episodeRead by produceState<DownloadEpisodeRead?>(null, pageIdSet, epoch, readable, state.catalogVersion, metadataAttempt) {
        if (!readable) { value = null; return@produceState }
        val catalog = state.catalogVersion
        val prior = value?.takeIf { it.epoch == epoch && !it.failed }
        val reusable = prior?.takeIf { it.catalog == catalog }?.episodes.orEmpty()
        val previous = prior?.episodes.orEmpty()
        try {
            value = withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val found = linkedMapOf<String, Episode>()
                for (chunk in pageIds.chunked(32)) {
                    task.ensureActive()
                    BrinkStorage.transaction(context) {
                        for (id in chunk) {
                            reusable[id]?.let { found[id] = it; continue }
                            val preview = BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                                task.ensureActive(); check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                            }, readPreview = { BrinkCatalogStore.preview(context, it) })
                            if (preview != null) found[id] = previous[id]?.takeIf { it == preview } ?: preview
                        }
                    }
                }
                DownloadEpisodeRead(epoch, pageIdSet, found, catalog = catalog)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            value = DownloadEpisodeRead(epoch, pageIds.toSet(), value?.takeIf { it.epoch == epoch }?.episodes.orEmpty(), failed = true)
        }
    }
    val currentEpisodeRead = episodeRead?.takeIf { readable && it.epoch == epoch }
    val episodes = currentEpisodeRead?.episodes.orEmpty()
    val selection = rememberBrinkEpisodeSelection("downloads:$filter:$query")
    val shownIds = remember(page) { page.map { it.episodeId } }
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    val (offline, filters) = remember(presentations, filter) {
        val offline = presentations.values.count { it.phase == PocketDownloadPhase.Downloaded }
        val available = PocketDownloadFilter.entries.filter { option ->
            option == filter || option == PocketDownloadFilter.All || presentations.values.any(option::includes)
        }
        offline to available
    }
    val pagePadding = brinkPageContentPadding()
    Column(Modifier.fillMaxSize().imePadding()) {
    if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
        BrinkBulkSelectionBar(selection, state, model, shownIds)
    }
    LazyColumn(Modifier.weight(1f), contentPadding =
        if (selection.active) PaddingValues(bottom = pagePadding.calculateBottomPadding()) else pagePadding) {
        if (!selection.active) item(key = "downloads-header") {
            BrinkPageHeader(brinkUiLabel("Downloads"), Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium), onBack = onBack) {
                BrinkIconActionGroup(listOf(
                    BrinkIconAction(Icons.Default.MoreHoriz, stringResource(R.string.brink_ui_manage_downloads_db077d),
                        enabled = !state.bulkWorking && !state.restoring) { menu = true },
                )) {
                    DropdownMenu(menu, { menu = false }) {
                        if (entries.isNotEmpty()) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_select_2a7802)) },
                            enabled = !state.bulkWorking, onClick = {
                                feedback(BrinkHaptic.Selection); menu = false; selection.start()
                            })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_fix_downloads_81b6c2)) },
                            enabled = readable, onClick = { feedback(BrinkHaptic.Selection); menu = false; repair = true })
                        BrinkDownloadManagementAction.entries.forEach { action ->
                            DropdownMenuItem(text = { Text(brinkDownloadManagementLabel(action)) }, enabled = state.downloads.isNotEmpty(),
                                onClick = { feedback(BrinkHaptic.Selection); menu = false; management = action })
                        }
                    }
                }
            }
        }
        if (!selection.active) item(key = "downloads-search") {
            Box(Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.large)) {
                BrinkPageSearchField(search, stringResource(R.string.brink_search_downloads)) { search = it.take(120) }
            }
        }
        if (offline > 0 && !selection.active && query.isEmpty()) item(key = "downloads-overview") {
            val bytes = remember(state.downloads, presentations) {
                state.downloads.values.asSequence()
                    .filter { presentations.getValue(it.episodeId).phase == PocketDownloadPhase.Downloaded }
                    .sumOf { it.bytes.coerceAtLeast(0) }
            }
            Surface(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium),
                shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
                Row(Modifier.padding(BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                    Icon(Icons.Default.DownloadDone, null, Modifier.size(32.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                        Text("$offline downloaded", style = MaterialTheme.typography.titleLargeEmphasized)
                        if (bytes > 0) Text(Formatter.formatShortFileSize(context, bytes),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (filters.size > 2 || filter != PocketDownloadFilter.All) item {
            LazyRow(Modifier.padding(bottom = BrinkSpacing.medium), contentPadding = PaddingValues(horizontal = BrinkSpacing.large),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                items(filters) { option ->
                    FilterChip(selected = filter == option, onClick = { feedback(BrinkHaptic.Selection); filter = option },
                        shapes = FilterChipDefaults.shapes(), label = { Text(brinkUiLabel(option.label)) })
                }
            }
        }
        items(page, key = { it.episodeId }, contentType = { "download" }) { download ->
            val episode = episodes[download.episodeId]
            val stablePresentation = presentations.getValue(download.episodeId)
            val presentation = if (stablePresentation.phase.cancellable && download.downloadId >= 0) {
                val progress by remember(model, download.episodeId, download.downloadId) {
                    model.downloadProgress.map { it[download.episodeId]?.takeIf { live -> live.downloadId == download.downloadId } }
                        .distinctUntilChanged()
                }.collectAsStateWithLifecycle(initialValue = null)
                progress?.takeIf { it.downloadId == download.downloadId }?.let(::presentDownload) ?: stablePresentation
            } else stablePresentation
            Column {
                if (episode != null) EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) },
                    { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
                else {
                    val loadingEpisode = currentEpisodeRead == null || download.episodeId !in currentEpisodeRead.requested
                    ListItem(content = { Text(if (loadingEpisode) "Loading episode…" else "Episode unavailable") },
                        leadingContent = {
                            if (loadingEpisode) BrinkInlineLoadingIndicator() else Icon(
                                if (presentation.phase == PocketDownloadPhase.Downloaded) Icons.Default.Check else Icons.Default.Download, null)
                        },
                        trailingContent = {
                            if (currentEpisodeRead?.failed == true) ActionIcon(Icons.Default.Refresh,
                                stringResource(R.string.brink_ui_retry_episode_details_615b04)) { metadataAttempt++ }
                            else if (!loadingEpisode && presentation.phase == PocketDownloadPhase.Downloaded) {
                                ActionIcon(Icons.Default.DeleteOutline, "Remove offline copy") { model.removeDownload(download.episodeId) }
                            }
                        })
                }
                if (presentation.phase != PocketDownloadPhase.Downloaded && !selection.active) {
                    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium),
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            val status = brinkUiLabel(presentation.label)
                            val progress = presentation.progress?.let { (it * 100).toInt() }
                            Column(Modifier.weight(1f)) {
                                Text(if (progress == null) status else "$status · $progress%",
                                    style = MaterialTheme.typography.labelLarge)
                                if (presentation.phase == PocketDownloadPhase.Failed && presentation.detail.isNotBlank()) {
                                    Text(presentation.detail, style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            if (presentation.phase == PocketDownloadPhase.Failed && episode != null) {
                                BrinkIconActionGroup(listOf(
                                    BrinkIconAction(Icons.Default.Refresh, "Retry download") { feedback(BrinkHaptic.Confirm); model.download(episode) },
                                    BrinkIconAction(Icons.Default.DeleteOutline, "Remove failed download") { model.removeDownload(download.episodeId) },
                                ))
                            } else ActionIcon(if (presentation.phase.cancellable) Icons.Default.Close else Icons.Default.DeleteOutline,
                                if (presentation.phase.cancellable) "Cancel download" else "Remove failed download") { model.removeDownload(download.episodeId) }
                        }
                        if (presentation.phase == PocketDownloadPhase.WaitingForWifi && episode != null) {
                            TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.downloadNow(episode) },
                                modifier = Modifier.align(Alignment.End)) { Text("Use mobile data") }
                        }
                        if (presentation.phase == PocketDownloadPhase.Downloading) {
                            BrinkLinearProgress(Modifier.fillMaxWidth(), presentation.progress?.let { progress -> { progress } })
                        }
                    }
                }
            }
        }
        if (visibleCount < entries.size) item {
            TextButton(onClick = { visibleCount = (visibleCount + 50).coerceAtMost(entries.size); feedback(BrinkHaptic.Selection) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium)) {
                Text("Load more")
            }
        }
        if (query.isNotEmpty() && matchingIds == null) item(key = "downloads-search-loading") {
            Box(Modifier.fillMaxWidth().padding(BrinkSpacing.gutter), contentAlignment = Alignment.Center) { BrinkLoadingIndicator() }
        } else if (entries.isEmpty()) item(key = "downloads-empty") {
            val title = when {
                query.isNotEmpty() -> stringResource(R.string.brink_ui_no_results_a43619)
                state.downloads.isEmpty() -> "No downloads yet"
                else -> "No ${filter.label.lowercase()} downloads"
            }
            EmptyCollection(title, if (state.downloads.isEmpty() && query.isEmpty()) "Tap Download on an episode to save it here." else "",
                Icons.Default.Download)
        }
    }
    }
    if (repair) BrinkDownloadRepairSheet(state.loaded && !state.restoring && !state.loadFailed) { repair = false }
    management?.let { action ->
        val candidates = state.downloads.values.filter { download ->
            BrinkDownloadManagementPolicy.matches(action, download.status, download.pendingSlot, download.episodeId in state.completed,
                (state.resumes[download.episodeId]?.positionMs ?: 0) > 0)
        }
        val bytes = candidates.sumOf { it.bytes.coerceAtLeast(0) }
        BrinkAlertDialog(onDismissRequest = { management = null }, title = { Text("${brinkDownloadManagementLabel(action)}?") },
            text = { Text("${candidates.size} downloads · ${Formatter.formatShortFileSize(context, bytes)} recorded on this device. " +
                when (action) {
                    BrinkDownloadManagementAction.RetryFailed -> "Retries use your download network settings."
                    BrinkDownloadManagementAction.CancelActive -> "Stops queued and in-progress transfers. Saved offline episodes stay available."
                    BrinkDownloadManagementAction.ClearFailed -> "Removes failed entries without retrying."
                    else -> "Removes offline copies. Current playback and Up Next are protected. Episodes, bookmarks and listening history stay saved."
                }) },
            confirmButton = { TextButton(enabled = candidates.isNotEmpty() && !state.bulkWorking && !state.restoring, onClick = {
                feedback(BrinkHaptic.Confirm); management = null; model.manageDownloads(action)
            }) { Text(brinkDownloadManagementLabel(action)) } },
            dismissButton = { TextButton(onClick = { management = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

private fun brinkDownloadManagementLabel(action: BrinkDownloadManagementAction): String = when (action) {
    BrinkDownloadManagementAction.CancelActive -> "Stop active downloads"
    BrinkDownloadManagementAction.ClearFailed -> "Clear failed downloads"
    BrinkDownloadManagementAction.RetryFailed -> "Retry failed downloads"
    BrinkDownloadManagementAction.DeletePlayed -> "Delete played downloads"
    BrinkDownloadManagementAction.DeleteAll -> "Delete all downloads"
    BrinkDownloadManagementAction.DeleteUnplayed -> "Delete unplayed downloads"
    BrinkDownloadManagementAction.DeleteInProgress -> "Delete in-progress downloads"
}
