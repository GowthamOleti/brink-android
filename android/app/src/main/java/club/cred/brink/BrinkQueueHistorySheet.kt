@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Reads only bounded history metadata/IDs on IO. Root owns the eventual playback mutation. */
@Composable
internal fun BrinkQueueHistorySheet(enabled: Boolean = true,
    onRestore: (BrinkQueueHistoryResolved) -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val locale = LocalConfiguration.current.locales[0]
    val feedback = LocalBrinkFeedback.current
    val scope = rememberCoroutineScope()
    var revision by remember { mutableIntStateOf(0) }
    var offset by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<BrinkQueueHistoryPage?>(null) }
    var selected by remember { mutableStateOf<BrinkQueueHistoryHeader?>(null) }
    var resolved by remember { mutableStateOf<BrinkQueueHistoryResolved?>(null) }
    var previewTitles by remember { mutableStateOf<List<String>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf(false) }
    var confirmClear by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    LaunchedEffect(context, revision, offset, selected?.id) {
        loading = true; failure = false; resolved = null; previewTitles = emptyList()
        try {
            val choice = selected
            if (choice == null) page = withContext(Dispatchers.IO) { BrinkQueueHistoryStore.list(context, offset) }
            else {
                val generation = page?.generation ?: error("History changed")
                val data = withContext(Dispatchers.IO) {
                    val epoch = BrinkStorage.restoreEpoch()
                    val snapshot = BrinkQueueHistoryStore.load(context, choice.id, generation) ?: error("History changed")
                    val available = ArrayList<String>(snapshot.pendingIds.size)
                    var missing = 0
                    snapshot.pendingIds.forEachIndexed { index, id ->
                        if (index % 100 == 0) currentCoroutineContext().ensureActive()
                        if (BrinkCatalogStore.containsEpisode(context, id, excludeLocalFiles = false)) available += id else missing++
                    }
                    check(BrinkQueueHistoryStore.isCurrent(context, generation, epoch)) { "History changed" }
                    val titles = available.take(20).mapNotNull { id -> BrinkCatalogStore.preview(context, id)?.title }
                    BrinkQueueHistoryResolved(generation, choice, epoch, available, missing) to titles
                }
                resolved = data.first; previewTitles = data.second
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { failure = true }
        finally { loading = false }
    }
    BrinkPlaybackModalSheet("Queue history", onDismiss) { dismiss ->
        item {
            Text("Snapshots saved before queue changes. Restoring replaces Up Next while keeping the current episode and its playback state.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp))
        }
        val choice = selected
        if (choice != null) item {
            FilledTonalIconButton(onClick = { selected = null }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to queue history")
            }
        }
        when {
            loading -> item { CircularProgressIndicator(Modifier.padding(24.dp)) }
            failure -> item {
                Text("Queue history could not load. Your current queue is unchanged.", style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { revision++ }) { Text("Retry") }
            }
            choice != null -> {
                val ready = resolved
                if (ready != null) {
                    item { BrinkSettingsSection(choice.label) {
                        ListItem(headlineContent = { Text("${ready.pendingIds.size} available episodes") },
                            supportingContent = { Text(if (ready.missingIdsCount == 0) "All saved episodes are still in your library."
                                else "${ready.missingIdsCount} unavailable episodes will be skipped.") },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                        previewTitles.forEach { title -> ListItem(headlineContent = { Text(title, maxLines = 2) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) }
                        if (ready.pendingIds.size > previewTitles.size) Text("Preview of the first ${previewTitles.size} episodes",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                    } }
                    item {
                        Button(onClick = { feedback(BrinkHaptic.Confirm); onRestore(ready); dismiss() }, shapes = ButtonDefaults.shapes(),
                            enabled = enabled && !busy && (ready.pendingIds.isNotEmpty() || ready.header.count == 0), modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Restore, null); Spacer(Modifier.width(8.dp)); Text("Restore queue")
                        }
                    }
                }
            }
            else -> {
                val currentPage = page
                if (currentPage?.entries.isNullOrEmpty()) item {
                    Text("No queue changes saved yet", style = MaterialTheme.typography.titleMedium)
                    Text("Your previous queue appears here after removing, clearing, sorting or replacing episodes.",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                } else {
                    item { BrinkSettingsSection("Recent changes") {
                        currentPage!!.entries.forEach { header ->
                            val date = remember(header.createdAt, locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale).format(Date(header.createdAt)) }
                            BrinkSettingsAction(header.label, "${header.count} episodes · $date", Icons.Default.Restore) { selected = header }
                        }
                    } }
                    item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { offset = (offset - 8).coerceAtLeast(0) }, enabled = offset > 0) { Text("Newer") }
                        TextButton(onClick = { currentPage?.nextOffset?.let { offset = it } }, enabled = currentPage?.nextOffset != null) { Text("Older") }
                    } }
                    item { BrinkSettingsAction("Clear queue history", "Only removes saved snapshots; your current queue stays unchanged.",
                        Icons.Default.DeleteOutline, enabled && !busy) { confirmClear = true } }
                }
            }
        }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false }, title = { Text("Clear queue history?") },
        text = { Text("Your current playback, Up Next, downloads and listening history stay unchanged.") },
        confirmButton = { TextButton(enabled = enabled && !busy, onClick = {
            confirmClear = false
            val generation = page?.generation ?: return@TextButton
            val epoch = BrinkStorage.restoreEpoch()
            busy = true
            scope.launch {
                try {
                    val cleared = withContext(Dispatchers.IO) { BrinkPersistenceExecutor.submit { BrinkQueueHistoryStore.clear(context, epoch, generation) }.get() }
                    if (!cleared) failure = true
                    offset = 0; revision++
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { failure = true }
                finally { busy = false }
            }
        }) { Text("Clear history") } }, dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
}
