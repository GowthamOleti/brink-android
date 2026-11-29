@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.History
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
internal fun BrinkQueueHistorySheet(enabled: Boolean, pending: Set<String>, currentId: String?,
    onRestore: (BrinkQueueHistoryResolved, BrinkQueueHistoryAction) -> Unit, onDismiss: () -> Unit) {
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
    var confirmReplace by remember { mutableStateOf<BrinkQueueHistoryResolved?>(null) }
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
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_queue_history_4a7178), onDismiss) { dismiss ->
        if (selected == null && page?.entries?.isNotEmpty() == true) item {
            Text(stringResource(R.string.brink_ui_snapshots_saved_before_queue_changes_restoring_rep_cdda12),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 24.dp))
        }
        val choice = selected
        if (choice != null) item {
            FilledTonalIconButton(onClick = { selected = null }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_to_queue_history_a5c1dc))
            }
        }
        when {
            loading -> item { BrinkRowSkeletons(count = 3, artworkSize = 0.dp, trailing = choice == null) }
            failure -> item {
                Text(stringResource(R.string.brink_ui_queue_history_could_not_load_your_current_queue_is_0508cf), style = MaterialTheme.typography.bodyMedium)
                TextButton(onClick = { revision++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
            }
            choice != null -> {
                val ready = resolved
                if (ready != null) {
                    item { BrinkSettingsSection(choice.label) {
                        ListItem(headlineContent = { Text(stringResource(R.string.brink_label_available_episodes, ready.pendingIds.size)) },
                            supportingContent = { Text(if (ready.missingIdsCount == 0) "All saved episodes are still in your library."
                                else "${ready.missingIdsCount} unavailable episodes will be skipped.") },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                        previewTitles.forEach { title -> ListItem(headlineContent = { Text(title, maxLines = 2) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)) }
                        if (ready.pendingIds.size > previewTitles.size) Text(stringResource(R.string.brink_label_preview_of_the_first_episodes, previewTitles.size),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(16.dp))
                    } }
                    val canAdd = ready.pendingIds.any { it !in pending && it != currentId }
                    item {
                        val canReplace = enabled && !busy && (ready.pendingIds.isNotEmpty() || ready.header.count == 0)
                        val add = { feedback(BrinkHaptic.Confirm); onRestore(ready, BrinkQueueHistoryAction.AddMissing); dismiss() }
                        val replace = { confirmReplace = ready }
                        if (canAdd) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            Button(onClick = add, enabled = enabled && !busy, modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                                    pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape)) {
                                Text(stringResource(R.string.brink_queue_history_add_missing))
                            }
                            FilledTonalButton(onClick = replace, enabled = canReplace, modifier = Modifier.weight(1f),
                                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape)) {
                                Text(stringResource(R.string.brink_queue_history_replace))
                            }
                        } else FilledTonalButton(onClick = replace, shapes = ButtonDefaults.shapes(), enabled = canReplace,
                            modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.Restore, null)
                            Spacer(Modifier.width(8.dp))
                            Text(stringResource(R.string.brink_queue_history_replace))
                        }
                    }
                }
            }
            else -> {
                val currentPage = page
                if (currentPage?.entries.isNullOrEmpty()) item {
                    EmptyCollection(stringResource(R.string.brink_ui_no_queue_changes_saved_yet_e2e739),
                        stringResource(R.string.brink_ui_your_previous_queue_appears_here_after_removing_cl_83eb67),
                        Icons.Default.History, BrinkEmptyStyle.Queue, compact = true)
                } else {
                    val days = DateFormat.getDateInstance(DateFormat.LONG, locale)
                    val times = DateFormat.getTimeInstance(DateFormat.SHORT, locale)
                    currentPage!!.entries.groupBy { days.format(Date(it.createdAt)) }.forEach { (day, entries) ->
                        item(key = "history:$day") { BrinkSettingsSection(day) {
                            entries.forEach { header ->
                                val time = remember(header.createdAt, locale) { times.format(Date(header.createdAt)) }
                                val count = androidx.compose.ui.res.pluralStringResource(R.plurals.brink_queue_episodes, header.count, header.count)
                                BrinkSettingsAction(header.label, "$count · $time", Icons.Default.Restore) { selected = header }
                            }
                        } }
                    }
                    item { Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        TextButton(onClick = { offset = (offset - 8).coerceAtLeast(0) }, enabled = offset > 0) { Text(stringResource(R.string.brink_ui_newer_718c45)) }
                        TextButton(onClick = { currentPage?.nextOffset?.let { offset = it } }, enabled = currentPage?.nextOffset != null) { Text(stringResource(R.string.brink_ui_older_03281c)) }
                    } }
                    item { BrinkSettingsAction(stringResource(R.string.brink_ui_clear_queue_history_1702de), stringResource(R.string.brink_ui_only_removes_saved_snapshots_your_current_queue_st_7f6254),
                        Icons.Default.DeleteOutline, enabled && !busy) { confirmClear = true } }
                }
            }
        }
    }
    confirmReplace?.let { ready ->
        BrinkAlertDialog(onDismissRequest = { confirmReplace = null },
            title = { Text(stringResource(R.string.brink_queue_history_replace_title)) },
            text = { Text(stringResource(R.string.brink_queue_history_replace_description)) },
            confirmButton = { TextButton(enabled = enabled && !busy, onClick = {
                confirmReplace = null
                feedback(BrinkHaptic.Confirm)
                onRestore(ready, BrinkQueueHistoryAction.Replace)
                onDismiss()
            }) { Text(stringResource(R.string.brink_queue_history_replace)) } },
            dismissButton = { TextButton(onClick = { confirmReplace = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    if (confirmClear) BrinkAlertDialog(onDismissRequest = { confirmClear = false }, title = { Text(stringResource(R.string.brink_ui_clear_queue_history_dc8880)) },
        text = { Text(stringResource(R.string.brink_ui_your_current_playback_up_next_downloads_and_listen_acce0c)) },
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
        }) { Text(stringResource(R.string.brink_ui_clear_history_496121)) } }, dismissButton = { TextButton(onClick = { confirmClear = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}
