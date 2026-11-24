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
import club.cred.brink.thirdparty.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class DownloadEpisodeRead(val epoch: Long, val requested: Set<String>, val episodes: Map<String, Episode>, val failed: Boolean = false)

@Composable
internal fun BrinkDownloadsScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit) {
    var management by remember { mutableStateOf<BrinkDownloadManagementAction?>(null) }
    var menu by remember { mutableStateOf(false) }
    var repair by rememberSaveable { mutableStateOf(false) }
    var filter by rememberSaveable { mutableStateOf(PocketDownloadFilter.All) }
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val presentations = remember(state.downloads) { state.downloads.mapValues { presentDownload(it.value) } }
    val entries = remember(state.downloads, presentations, filter) {
        state.downloads.values.filter { filter.includes(presentations.getValue(it.episodeId)) }
            .sortedWith(compareBy<OfflineDownload> { if (presentations.getValue(it.episodeId).phase.cancellable) 0 else 1 }.thenByDescending { it.downloadId })
    }
    var visibleCount by rememberSaveable(filter) { mutableIntStateOf(50) }
    val page = remember(entries, visibleCount) { entries.take(visibleCount) }
    val pageIds = remember(page) { page.map { it.episodeId } }
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    var metadataAttempt by remember { mutableIntStateOf(0) }
    val episodeRead by produceState<DownloadEpisodeRead?>(null, pageIds, epoch, readable, state.shows, metadataAttempt) {
        if (!readable) { value = null; return@produceState }
        try {
            value = withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val found = linkedMapOf<String, Episode>()
                for (chunk in pageIds.chunked(32)) {
                    task.ensureActive()
                    BrinkStorage.transaction(context) {
                        for (id in chunk) {
                            val preview = BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                                task.ensureActive(); check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                            }, readPreview = { BrinkCatalogStore.preview(context, it) })
                            if (preview != null) found[id] = preview
                        }
                    }
                }
                DownloadEpisodeRead(epoch, pageIds.toSet(), found)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            value = DownloadEpisodeRead(epoch, pageIds.toSet(), value?.takeIf { it.epoch == epoch }?.episodes.orEmpty(), failed = true)
        }
    }
    val currentEpisodeRead = episodeRead?.takeIf { readable && it.epoch == epoch }
    val episodes = currentEpisodeRead?.episodes.orEmpty()
    val selection = rememberBrinkEpisodeSelection("downloads:$filter")
    val shownIds = remember(page) { page.map { it.episodeId } }
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    // One pass per downloads change, instead of separate scans for the header and each filter chip.
    val filterCounts = remember(presentations) { PocketDownloadFilter.entries.associateWith { option -> presentations.values.count(option::includes) } }
    val stored = remember(state.downloads, presentations) {
        var count = 0; var bytes = 0L
        for (download in state.downloads.values) if (presentations[download.episodeId]?.phase == PocketDownloadPhase.Downloaded) { count++; bytes += download.bytes }
        count to bytes
    }
    val offline = stored.first
    val storedBytes = stored.second
    Column(Modifier.fillMaxSize()) {
    if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
        BrinkBulkSelectionBar(selection, state, model, shownIds)
    }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = if (selection.active) 0.dp else LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + 32.dp)) {
        item {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("$offline available offline", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    Box {
                        ActionIcon(Icons.Default.MoreVert, stringResource(R.string.brink_ui_manage_downloads_db077d), enabled = !state.bulkWorking && !state.restoring) { menu = true }
                        DropdownMenu(menu, { menu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_fix_downloads_81b6c2)) }, enabled = state.loaded && !state.restoring && !state.loadFailed,
                                onClick = { feedback(BrinkHaptic.Selection); menu = false; repair = true })
                            BrinkDownloadManagementAction.entries.forEach { action ->
                                DropdownMenuItem(text = { Text(brinkDownloadManagementLabel(action)) }, enabled = state.downloads.isNotEmpty(),
                                    onClick = { feedback(BrinkHaptic.Selection); menu = false; management = action })
                            }
                        }
                    }
                    if (!selection.active) TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() }, enabled = entries.isNotEmpty() && !state.bulkWorking) { Text(stringResource(R.string.brink_ui_select_2a7802)) }
                }
                Text("${Formatter.formatShortFileSize(context, storedBytes)} on this device · Android keeps downloading when Brink is closed.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(PocketDownloadFilter.entries) { option ->
                    val count = filterCounts[option] ?: 0
                    FilterChip(selected = filter == option, onClick = { feedback(BrinkHaptic.Selection); filter = option },
                        shapes = FilterChipDefaults.shapes(), label = { Text("${option.label} · $count") })
                }
            }
        }
        items(page, key = { it.episodeId }) { download ->
            val episode = episodes[download.episodeId]
            val presentation = presentations.getValue(download.episodeId)
            Column(Modifier.padding(top = 16.dp)) {
                if (episode != null) EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) },
                    { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
                else {
                    val loadingEpisode = currentEpisodeRead == null || download.episodeId !in currentEpisodeRead.requested
                    ListItem(content = { Text(if (loadingEpisode) "Loading episode…" else "Saved download") },
                        supportingContent = if (loadingEpisode) null else ({ Text(if (currentEpisodeRead?.failed == true)
                            "Episode details could not load. Try again." else "Episode information is unavailable in this library.") }),
                        leadingContent = { if (loadingEpisode) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Download, null) },
                        trailingContent = if (currentEpisodeRead?.failed == true) ({ ActionIcon(Icons.Default.Refresh, stringResource(R.string.brink_ui_retry_episode_details_615b04)) { metadataAttempt++ } }) else null)
                }
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(brinkUiLabel(presentation.label), style = MaterialTheme.typography.labelLarge)
                            Text(if (download.recoveredFile) "Recovered local copy" else if (download.automatic) "Automatic download" else "Saved by you", style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (presentation.detail.isNotBlank()) Text(presentation.detail, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            if (download.bytes > 0) Text(Formatter.formatShortFileSize(context, download.bytes) +
                                (presentation.progress?.let { " · ${(it * 100).toInt()}%" } ?: ""), style = MaterialTheme.typography.labelSmall)
                        }
                        if (presentation.phase == PocketDownloadPhase.Failed && episode != null) {
                            BrinkIconActionGroup(listOf(
                                BrinkIconAction(Icons.Default.Refresh, "Retry ${episode.title}") { feedback(BrinkHaptic.Confirm); model.download(episode) },
                                BrinkIconAction(Icons.Default.DeleteOutline, "Remove failed download") { feedback(BrinkHaptic.Press); model.removeDownload(download.episodeId) }))
                        } else ActionIcon(if (presentation.phase.cancellable) Icons.Default.Close else Icons.Default.DeleteOutline,
                            if (presentation.phase.cancellable) "Cancel download" else "Remove offline copy") { model.removeDownload(download.episodeId) }
                    }
                    if (download.status == android.app.DownloadManager.STATUS_PAUSED && download.reason == android.app.DownloadManager.PAUSED_QUEUED_FOR_WIFI && episode != null) TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.downloadNow(episode) }) { Text(stringResource(R.string.brink_ui_download_now_allow_mobile_data_9cfc8a)) }
                    if (presentation.phase == PocketDownloadPhase.Downloading) {
                        presentation.progress?.let { progress -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth()) }
                            ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (presentation.phase.pending && download.totalBytes > 0) {
                        LinearProgressIndicator(progress = { download.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (visibleCount < entries.size) item {
            TextButton(onClick = { visibleCount = (visibleCount + 50).coerceAtMost(entries.size); feedback(BrinkHaptic.Selection) }, modifier = Modifier.fillMaxWidth()) {
                Text("Load more · ${page.size} of ${entries.size}")
            }
        }
        if (entries.isEmpty()) item {
            EmptyCollection(if (state.downloads.isEmpty()) "Your offline library" else "No ${filter.label.lowercase()} downloads",
                if (state.downloads.isEmpty()) "Download an episode from its player or menu to listen without a connection." else "Choose another filter to see your saved downloads.",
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
