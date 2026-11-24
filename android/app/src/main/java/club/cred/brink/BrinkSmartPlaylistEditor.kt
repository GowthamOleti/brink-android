@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.util.Locale

private val smartRulesSaver = Saver<BrinkSmartRules, String>(
    save = { BrinkSmartPlaylistCodec.encode(BrinkSmartPlaylist("draft", "Draft", it)).toString() },
    restore = { BrinkSmartPlaylistCodec.decode(org.json.JSONObject(it)).rules },
)

@Composable
internal fun BrinkSmartPlaylistEditor(initial: BrinkSmartPlaylist?, shows: List<Show>, folders: List<BrinkFolder>,
    onSave: (String, BrinkSmartRules) -> Unit, onDismiss: () -> Unit) {
    val key = initial?.id ?: "new"
    var name by rememberSaveable(key) { mutableStateOf(initial?.name.orEmpty()) }
    var rules by rememberSaveable(key, stateSaver = smartRulesSaver) { mutableStateOf(initial?.rules ?: BrinkSmartRules()) }
    var minimum by rememberSaveable(key) { mutableStateOf(initial?.rules?.minDurationSec?.takeIf { it > 0 }?.let { (it / 60).toString() }.orEmpty()) }
    var maximum by rememberSaveable(key) { mutableStateOf(initial?.rules?.maxDurationSec?.let { (it / 60).toString() }.orEmpty()) }
    var committing by remember(key) { mutableStateOf(false) }
    var showPicker by rememberSaveable(key) { mutableStateOf(false) }
    var folderPicker by rememberSaveable(key) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val min = minimum.toIntOrNull() ?: if (minimum.isBlank()) 0 else -1
    val max = maximum.toIntOrNull()
    val validDuration = min in 0..525_600 && (maximum.isBlank() || max != null && max in min..525_600)
    val validFolder = rules.folderId == null || folders.any { it.id == rules.folderId }
    BrinkBottomSheet(if (initial == null) "New smart playlist" else "Edit smart playlist", onDismiss) { dismiss ->
        OutlinedTextField(name, { name = it.take(80) }, label = { Text(stringResource(R.string.brink_ui_name_dcd1d5)) }, singleLine = true, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(16.dp))
        Text(stringResource(R.string.brink_ui_episodes_update_automatically_as_your_library_chan_4a8d2c), style = MaterialTheme.typography.bodyMedium)
        SmartEditorRow("Shows", if (rules.showIds.isEmpty()) "All followed shows" else "${rules.showIds.size} selected") { showPicker = true }
        SmartEditorRow("Folder", folders.firstOrNull { it.id == rules.folderId }?.name ?: if (rules.folderId == null) "Any folder" else "Unavailable folder") { folderPicker = true }
        SmartEditorChoice("Played status", rules.status, BrinkSmartStatus.entries, ::smartStatusLabel) { rules = rules.copy(status = it) }
        SmartEditorChoice("Downloads", rules.downloaded, BrinkSmartDownload.entries, ::smartDownloadLabel) { rules = rules.copy(downloaded = it) }
        ListItem(content = { Text(stringResource(R.string.brink_ui_liked_episodes_only_701b01)) }, trailingContent = {
            Switch(rules.likedOnly, { value -> feedback(BrinkHaptic.Selection); rules = rules.copy(likedOnly = value) })
        }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
        ListItem(content = { Text(stringResource(R.string.brink_ui_include_archived_episodes_ae2bfb)) }, trailingContent = {
            Switch(rules.includeArchived, { value -> feedback(BrinkHaptic.Selection); rules = rules.copy(includeArchived = value) })
        }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
        SmartEditorChoice("Released", rules.releasedWithinDays, listOf(null, 1, 3, 7, 14, 31),
            { if (it == null) "Any time" else if (it == 1) "Last 24 hours" else "Last $it days" }) { rules = rules.copy(releasedWithinDays = it) }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(minimum, { minimum = it.filter(Char::isDigit).take(6) }, label = { Text(stringResource(R.string.brink_ui_min_minutes_e7bfeb)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f), isError = !validDuration)
            OutlinedTextField(maximum, { maximum = it.filter(Char::isDigit).take(6) }, label = { Text(stringResource(R.string.brink_ui_max_minutes_b561b3)) },
                singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f), isError = !validDuration)
        }
        if (!validDuration) Text(stringResource(R.string.brink_ui_use_a_maximum_at_least_as_long_as_the_minimum_ffa446), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        SmartEditorChoice("Media type", rules.mediaType, BrinkSmartMediaType.entries,
            { when (it) { BrinkSmartMediaType.Any -> "Audio and video"; BrinkSmartMediaType.Audio -> "Audio only"; BrinkSmartMediaType.Video -> "Video only" } }) { rules = rules.copy(mediaType = it) }
        SmartEditorChoice("Episode order", rules.sort, BrinkSmartSort.entries, ::smartSortLabel) { rules = rules.copy(sort = it) }
        Spacer(Modifier.height(16.dp))
        ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
            horizontalArrangement = Arrangement.spacedBy(2.dp)) {
            clickableItem(onClick = dismiss, label = "Cancel", icon = { Icon(Icons.Default.Close, null) }, weight = 1f)
            clickableItem(onClick = {
                if (!committing) {
                    committing = true
                    feedback(BrinkHaptic.Confirm)
                    onSave(name.trim(), rules.copy(minDurationSec = min * 60, maxDurationSec = max?.times(60)).validated())
                    dismiss()
                }
            }, label = "Save", icon = { Icon(Icons.Default.Check, null) }, weight = 1f,
                enabled = !committing && name.isNotBlank() && validDuration && validFolder)
        }
    }
    if (showPicker) SmartShowPicker(shows, rules.showIds, { rules = rules.copy(showIds = it) }) { showPicker = false }
    if (folderPicker) SmartFolderPicker(folders, rules.folderId, { rules = rules.copy(folderId = it) }) { folderPicker = false }
}

@Composable
private fun SmartEditorRow(title: String, value: String, onClick: () -> Unit) {
    ListItem(onClick = onClick, content = { Text(title) }, trailingContent = { Text(value, color = MaterialTheme.colorScheme.onSurfaceVariant) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
}
@Composable
private fun <T> SmartEditorChoice(title: String, selected: T, options: List<T>, label: (T) -> String, choose: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Box {
        SmartEditorRow(title, label(selected)) { feedback(BrinkHaptic.Press); expanded = true }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option -> DropdownMenuItem(text = { Text(label(option)) },
                trailingIcon = { if (option == selected) Icon(Icons.Default.Check, null) },
                onClick = { feedback(BrinkHaptic.Selection); choose(option); expanded = false }) }
        }
    }
}

@Composable
private fun SmartShowPicker(shows: List<Show>, selected: Set<String>, change: (Set<String>) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val candidates = remember(shows, query) {
        val term = query.trim().lowercase(Locale.ROOT)
        shows.asSequence().filter { term.isEmpty() || it.title.lowercase(Locale.ROOT).contains(term) }.take(50).toList()
    }
    val feedback = LocalBrinkFeedback.current
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_choose_shows_0e0376)) }, text = {
        Column {
            OutlinedTextField(query, { query = it.take(120) }, label = { Text(stringResource(R.string.brink_ui_search_shows_b67257)) }, singleLine = true)
            Text(stringResource(R.string.brink_ui_an_empty_selection_includes_all_followed_shows_a78cf0), style = MaterialTheme.typography.bodySmall)
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                items(candidates, key = { it.id }) { show ->
                    val checked = show.id in selected
                    ListItem(content = { Text(show.title) }, onClick = { feedback(BrinkHaptic.Selection); change(toggle(selected, show.id)) },
                        trailingContent = { Checkbox(checked, { feedback(BrinkHaptic.Selection); change(toggle(selected, show.id)) }) })
                }
                if (candidates.size == 50) item { Text(stringResource(R.string.brink_ui_search_to_find_more_shows_204bde), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_ui_done_11a676)) } },
        dismissButton = { TextButton(onClick = { change(emptySet()); onDismiss() }) { Text(stringResource(R.string.brink_ui_all_followed_shows_de3968)) } })
}

@Composable
private fun SmartFolderPicker(folders: List<BrinkFolder>, selected: String?, change: (String?) -> Unit, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val candidates = remember(folders, query) {
        val term = query.trim().lowercase(Locale.ROOT)
        folders.asSequence().filter { term.isEmpty() || it.name.lowercase(Locale.ROOT).contains(term) }.take(50).toList()
    }
    val feedback = LocalBrinkFeedback.current
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_choose_folder_3db741)) }, text = {
        Column {
            OutlinedTextField(query, { query = it.take(120) }, label = { Text(stringResource(R.string.brink_ui_search_folders_b2132d)) }, singleLine = true)
            LazyColumn(Modifier.heightIn(max = 340.dp)) {
                item { ListItem(content = { Text(stringResource(R.string.brink_ui_any_folder_2d5692)) }, onClick = { change(null); onDismiss() }, trailingContent = { RadioButton(selected == null, null) }) }
                items(candidates, key = { it.id }) { folder ->
                    ListItem(content = { Text(folder.name) }, onClick = { feedback(BrinkHaptic.Selection); change(folder.id); onDismiss() },
                        trailingContent = { RadioButton(selected == folder.id, null) })
                }
                if (folders.isEmpty()) item { Text(stringResource(R.string.brink_ui_create_a_folder_in_library_first_215743), style = MaterialTheme.typography.bodySmall) }
                if (candidates.size == 50) item { Text(stringResource(R.string.brink_ui_search_to_find_more_folders_82a8d3), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_ui_done_11a676)) } })
}

internal fun smartStatusLabel(value: BrinkSmartStatus): String = when (value) {
    BrinkSmartStatus.Any -> "Any status"; BrinkSmartStatus.Unplayed -> "Unplayed"
    BrinkSmartStatus.InProgress -> "In progress"; BrinkSmartStatus.Completed -> "Played"
}
internal fun smartDownloadLabel(value: BrinkSmartDownload): String = when (value) {
    BrinkSmartDownload.Any -> "Any download status"; BrinkSmartDownload.Downloaded -> "Downloaded"
    BrinkSmartDownload.NotDownloaded -> "Not downloaded"
}
internal fun smartSortLabel(value: BrinkSmartSort): String = when (value) {
    BrinkSmartSort.Newest -> "Newest first"; BrinkSmartSort.Oldest -> "Oldest first"
    BrinkSmartSort.Shortest -> "Shortest first"; BrinkSmartSort.Longest -> "Longest first"
    BrinkSmartSort.TitleAscending -> "Title A–Z"; BrinkSmartSort.TitleDescending -> "Title Z–A"
}
