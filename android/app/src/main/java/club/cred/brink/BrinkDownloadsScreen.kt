@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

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

@Composable
internal fun BrinkDownloadsScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit) {
    var filter by rememberSaveable { mutableStateOf(PocketDownloadFilter.All) }
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val downloadIds = remember(state.downloads) { state.downloads.keys.toSet() }
    val episodes = remember(state.shows, downloadIds) { downloadIds.mapNotNull(model::episodePreview).associateBy { it.id } }
    val presentations = remember(state.downloads) { state.downloads.mapValues { presentDownload(it.value) } }
    val entries = remember(state.downloads, presentations, filter) {
        state.downloads.values.filter { filter.includes(presentations.getValue(it.episodeId)) }
            .sortedWith(compareBy<OfflineDownload> { if (presentations.getValue(it.episodeId).phase.cancellable) 0 else 1 }.thenByDescending { it.downloadId })
    }
    val selection = rememberBrinkEpisodeSelection("downloads:$filter")
    val shownIds = remember(entries) { entries.map { it.episodeId } }
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    val offline = presentations.values.count { it.phase == PocketDownloadPhase.Downloaded }
    val storedBytes = state.downloads.values.filter { presentations[it.episodeId]?.phase == PocketDownloadPhase.Downloaded }.sumOf { it.bytes }
    Column(Modifier.fillMaxSize()) {
    if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
        BrinkBulkSelectionBar(selection, state, model, shownIds)
    }
    LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = if (selection.active) 0.dp else LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + 32.dp)) {
        item {
            Column(Modifier.padding(horizontal = 24.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("$offline available offline", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    if (!selection.active) TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() }, enabled = entries.isNotEmpty() && !state.bulkWorking) { Text("Select") }
                }
                Text("${Formatter.formatShortFileSize(context, storedBytes)} on this device · Android keeps downloading when Brink is closed.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(PocketDownloadFilter.entries) { option ->
                    val count = presentations.values.count(option::includes)
                    FilterChip(selected = filter == option, onClick = { feedback(BrinkHaptic.Selection); filter = option },
                        shapes = FilterChipDefaults.shapes(), label = { Text("${option.label} · $count") })
                }
            }
        }
        items(entries, key = { it.episodeId }) { download ->
            val episode = episodes[download.episodeId]
            val presentation = presentations.getValue(download.episodeId)
            Column(Modifier.padding(top = 16.dp)) {
                if (episode != null) EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) },
                    { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
                else ListItem(content = { Text("Saved download") }, supportingContent = { Text("Episode information is unavailable in this library.") },
                    leadingContent = { Icon(Icons.Default.Download, null) })
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(presentation.label, style = MaterialTheme.typography.labelLarge)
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
                    if (presentation.phase == PocketDownloadPhase.Downloading) {
                        presentation.progress?.let { progress -> LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth()) }
                            ?: LinearProgressIndicator(Modifier.fillMaxWidth())
                    } else if (presentation.phase.pending && download.totalBytes > 0) {
                        LinearProgressIndicator(progress = { download.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    }
                }
            }
        }
        if (entries.isEmpty()) item {
            EmptyCollection(if (state.downloads.isEmpty()) "Your offline library" else "No ${filter.label.lowercase()} downloads",
                if (state.downloads.isEmpty()) "Download an episode from its player or menu to listen without a connection." else "Choose another filter to see your saved downloads.",
                Icons.Default.Download)
        }
    }
    }
}
