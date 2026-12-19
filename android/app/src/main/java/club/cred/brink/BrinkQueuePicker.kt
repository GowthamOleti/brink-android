@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.unit.dp
import androidx.compose.foundation.lazy.itemsIndexed

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.*

@Composable
internal fun BrinkQueuePicker(model: BrinkViewModel, enabled: Boolean, count: Int, epoch: Long, mix: BrinkState?,
    editingMix: Boolean, setEditingMix: (Boolean) -> Unit, switched: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val version by BrinkNamedQueues.changes.collectAsState()
    val scope = rememberCoroutineScope()
    var reload by remember { mutableIntStateOf(0) }
    var queues by remember(epoch) { mutableStateOf<BrinkQueueIndex?>(null) }
    var open by remember(epoch) { mutableStateOf(false) }
    var failed by remember(epoch) { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<BrinkQueueName?>(null) }
    var deleting by remember { mutableStateOf<BrinkQueueName?>(null) }
    val main = stringResource(R.string.brink_main_queue)
    LaunchedEffect(version, epoch, reload) {
        failed = false
        try { queues = withContext(Dispatchers.IO) { BrinkNamedQueues.index(app) } }
        catch (c: CancellationException) { throw c }
        catch (_: Exception) { failed = true }
    }
    if (failed) {
        TextButton(onClick = { reload++ }) { Text(stringResource(R.string.brink_queues_retry)) }
        return
    }
    val index = queues ?: return LinearProgressIndicator(Modifier.fillMaxWidth())
    val active = index.entries.single { it.id == index.active }
    val ready = enabled && !busy
    var mixOpen by rememberSaveable { mutableStateOf(false) }
    val canEditMix = mix != null && active.id == BrinkNamedQueues.COMMUTE && count > 0
    if (mixOpen && mix != null) BrinkCommuteSheet(mix, model, onStarted = switched) { mixOpen = false }
    val buttons = if (mix == null) 1 else if (canEditMix) 3 else 2
    BrinkConnectedRow(buttons, weight = { if (canEditMix && it > 0) 0f else 1f }) { i, part ->
        val edit = canEditMix && i == 1
        val available = ready && (i == 0 || mix != null && mix.loaded && !mix.restoring)
        if (edit || i == 2) {
            FilledTonalIconButton(enabled = available,
                onClick = { if (edit) setEditingMix(!editingMix) else mixOpen = true },
                shapes = part.iconShapes, interactionSource = part.source, modifier = part.modifier.size(52.dp)) {
                if (edit) BrinkMixEditIcon(editingMix)
                else Icon(BrinkSymbols.Add, stringResource(R.string.brink_mix_new))
            }
        } else {
            FilledTonalButton(enabled = available, onClick = { if (i == 0) open = true else mixOpen = true },
                shapes = part.buttonShapes, interactionSource = part.source, modifier = part.modifier.heightIn(min = 52.dp),
                contentPadding = PaddingValues(BrinkSpacing.space100)) {
                Icon(if (i == 0) BrinkSymbols.ExpandMore else BrinkSymbols.Schedule, null)
                Spacer(Modifier.width(BrinkSpacing.space75))
                Text(if (i == 0) stringResource(R.string.brink_switch_queue, active.name.ifBlank { main })
                    else stringResource(R.string.brink_commute), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
    fun change(action: suspend () -> Unit) {
        if (!ready) return
        busy = true
        scope.launch {
            try { action() }
            catch (c: CancellationException) { throw c }
            catch (_: Exception) {
                model.message(R.string.brink_queue_switch_failed)
                reload++
            } finally { busy = false }
        }
    }
    if (open) BrinkPlaybackModalSheet(stringResource(R.string.brink_queues), { open = false }, headerIcon = BrinkSymbols.UpNext,
        itemSpacing = BrinkSpacing.space25, floatingActions = {
            if (index.entries.size < 16) Button(enabled = ready, onClick = { editing = BrinkQueueName("", "") },
                shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
                Icon(BrinkSymbols.Add, null)
                Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_queue_new))
            }
        }) { dismiss ->
        item { BrinkListeningHint(stringResource(R.string.brink_queues_help)) }
        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
        itemsIndexed(index.entries, key = { _, it -> it.id }) { position, entry ->
            val selected = entry.id == index.active
            val title = entry.name.ifBlank { main }
            BrinkListeningRow(title, stringResource(R.string.brink_queue_waiting_count, if (selected) count else entry.count),
                position, index.entries.size, selected = selected, enabled = ready,
                leading = { Icon(if (selected) BrinkSymbols.CheckCircle else BrinkSymbols.PlaylistPlay, null) },
                trailing = {
                    BrinkConnectedRow(if (selected) 1 else 2, modifier = Modifier.width(if (selected) 48.dp else 98.dp)) { i, part ->
                        FilledTonalIconButton(enabled = ready, onClick = { if (i == 0) editing = entry else deleting = entry },
                            shapes = part.iconShapes, interactionSource = part.source, modifier = part.modifier) {
                            Icon(if (i == 0) BrinkSymbols.Edit else BrinkSymbols.Delete,
                                stringResource(if (i == 0) R.string.brink_queue_rename else R.string.brink_queue_delete, title))
                        }
                    }
                },
            ) {
                if (selected) dismiss() else change {
                    check(model.switchQueue(entry.id, index.revision, epoch))
                    switched()
                    dismiss()
                }
            }
        }
    }
    editing?.let { entry ->
        val new = entry.id.isEmpty()
        var text by remember(entry) { mutableStateOf(if (new) "" else entry.name.ifBlank { main }) }
        val duplicate = index.entries.any { it.id != entry.id && it.name.ifBlank { main }.equals(text.trim(), true) }
        BrinkAlertDialog(onDismissRequest = { editing = null },
            title = { Text(stringResource(if (new) R.string.brink_queue_new else R.string.brink_queue_name)) },
            text = { OutlinedTextField(text, { text = it.take(60) }, singleLine = true, isError = duplicate,
                label = { Text(stringResource(R.string.brink_queue_name)) },
                supportingText = { if (duplicate) Text(stringResource(R.string.brink_queue_duplicate)) }) },
            confirmButton = {
                TextButton(enabled = ready && text.isNotBlank() && !duplicate, onClick = {
                    change {
                        val updated = withContext(Dispatchers.IO) {
                            BrinkNamedQueues.edit(app, epoch, index.revision, entry.id.takeUnless { new }, text)
                        }
                        editing = null
                        if (new) {
                            check(model.switchQueue(updated.entries.last().id, updated.revision, epoch))
                            open = false
                            switched()
                        }
                    }
                }) { Text(stringResource(if (new) R.string.brink_queue_create else R.string.brink_queue_save)) }
            }, dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    deleting?.let { entry ->
        BrinkAlertDialog(onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.brink_queue_delete, entry.name.ifBlank { main })) },
            text = { Text(stringResource(R.string.brink_queue_delete_help)) },
            confirmButton = { TextButton(enabled = ready, onClick = {
                change {
                    withContext(Dispatchers.IO) { BrinkNamedQueues.edit(app, epoch, index.revision, entry.id, null) }
                    deleting = null
                }
            }) { Text(stringResource(R.string.brink_queue_delete_action)) } },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}
