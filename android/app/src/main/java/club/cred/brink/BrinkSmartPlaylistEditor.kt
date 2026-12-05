@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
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
    val resources = androidx.compose.ui.platform.LocalResources.current
    val key = initial?.id ?: "new"
    var name by rememberSaveable(key) { mutableStateOf(initial?.name.orEmpty()) }
    // Unfollowed shows can't be listed or unchecked here, so they leave the selection. If none is left the saved
    // selection stays: an empty one would mean "All followed shows" and widen the playlist on its own.
    var rules by rememberSaveable(key, stateSaver = smartRulesSaver) {
        val listed = shows.mapTo(HashSet()) { it.id }
        val saved = initial?.rules ?: BrinkSmartRules()
        val kept = saved.showIds.filterTo(LinkedHashSet()) { it in listed }
        mutableStateOf(if (kept.isEmpty() || kept.size == saved.showIds.size) saved else saved.copy(showIds = kept))
    }
    val initialMin = initial?.rules?.minDurationSec ?: 0
    val initialMax = initial?.rules?.maxDurationSec
    val initialMinText = if (initialMin == 0) "" else (initialMin / 60).toString()
    val initialMaxText = initialMax?.let { (it / 60).toString() }.orEmpty()
    var minimum by rememberSaveable(key) { mutableStateOf(initialMinText) }
    var maximum by rememberSaveable(key) { mutableStateOf(initialMaxText) }
    var committing by remember(key) { mutableStateOf(false) }
    var showPicker by rememberSaveable(key) { mutableStateOf(false) }
    var folderPicker by rememberSaveable(key) { mutableStateOf(false) }
    var moreRules by rememberSaveable(key) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val min = when (minimum) {
        initialMinText -> initialMin
        "" -> 0
        else -> minimum.toIntOrNull()?.times(60) ?: -1
    }
    val max = if (maximum == initialMaxText) initialMax else maximum.toIntOrNull()?.times(60)
    val validDuration = min in 0..31_536_000 && (maximum.isBlank() || max != null && max in min..31_536_000)
    val folder = folders.firstOrNull { it.id == rules.folderId }
    val validFolder = rules.folderId == null || folder != null
    val extraCount = listOf(rules.folderId != null, rules.downloaded != BrinkSmartDownload.Any,
        rules.releasedWithinDays != null, min != 0 || max != null, rules.likedOnly, rules.includeArchived,
        rules.mediaType != BrinkSmartMediaType.Any).count { it }
    val title = stringResource(if (initial == null) R.string.brink_playlist_new_smart else R.string.brink_playlist_edit_rules)
    BrinkSheet(onDismiss) { dismiss ->
        Column(Modifier.fillMaxWidth().imePadding().padding(horizontal = BrinkSpacing.space200)) {
            BrinkCollectionToolbar(title, dismiss)
            Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())
                .padding(bottom = BrinkSpacing.space100), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                OutlinedTextField(name, { name = it.take(80) },
                    label = { Text(stringResource(R.string.brink_ui_playlist_name_159728)) },
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                Text(stringResource(R.string.brink_playlist_rules_match_all), style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                    SmartEditorRow(stringResource(R.string.brink_design_search_shows),
                        if (rules.showIds.isEmpty()) stringResource(R.string.brink_ui_all_followed_shows_de3968)
                        else stringResource(R.string.brink_label_selected, rules.showIds.size)) {
                        feedback(BrinkHaptic.Press)
                        showPicker = true
                    }
                    SmartEditorChoice(stringResource(R.string.brink_playlist_rules_listening_status),
                        rules.status, BrinkSmartStatus.entries, ::smartStatusLabel) { rules = rules.copy(status = it) }
                    SmartEditorChoice(stringResource(R.string.brink_ui_sort_episodes_53f86c),
                        rules.sort, BrinkSmartSort.entries, ::smartSortLabel) { rules = rules.copy(sort = it) }
                }
                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                    SmartEditorRow(stringResource(R.string.brink_playlist_rules_more),
                        value = when {
                            !validFolder -> stringResource(R.string.brink_ui_choose_folder_3db741)
                            !validDuration && !moreRules -> stringResource(R.string.brink_ui_use_a_maximum_at_least_as_long_as_the_minimum_ffa446)
                            extraCount > 0 -> stringResource(R.string.brink_label_selected, extraCount)
                            else -> null
                        },
                        icon = if (moreRules) BrinkSymbols.ExpandLess else BrinkSymbols.ExpandMore) {
                        feedback(BrinkHaptic.Press)
                        moreRules = !moreRules
                    }
                    if (moreRules) {
                        SmartEditorRow(stringResource(R.string.brink_ui_folders_c4d6bb), folder?.name ?: stringResource(
                            if (validFolder) R.string.brink_ui_any_folder_2d5692 else R.string.brink_playlist_rules_unavailable_folder)) {
                            feedback(BrinkHaptic.Press)
                            folderPicker = true
                        }
                        SmartEditorChoice(stringResource(R.string.brink_download_filter_title),
                            rules.downloaded, BrinkSmartDownload.entries, ::smartDownloadLabel) { rules = rules.copy(downloaded = it) }
                        SmartEditorChoice(stringResource(R.string.brink_label_releases_from),
                            rules.releasedWithinDays, listOf(null, 1, 3, 7, 14, 31),
                            { if (it == null) "Any time" else if (it == 1) "Last 24 hours" else resources.getQuantityString(R.plurals.brink_ui_last_days_ecb83f, it, it) }) {
                            rules = rules.copy(releasedWithinDays = it)
                        }
                        Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
                            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                            Text(stringResource(R.string.brink_ui_duration_4fc52a), style = MaterialTheme.typography.titleSmall)
                            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                                OutlinedTextField(minimum, { minimum = it.filter(Char::isDigit).take(6) },
                                    label = { Text(stringResource(R.string.brink_ui_min_minutes_e7bfeb)) },
                                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.widthIn(min = 132.dp).weight(1f), isError = !validDuration)
                                OutlinedTextField(maximum, { maximum = it.filter(Char::isDigit).take(6) },
                                    label = { Text(stringResource(R.string.brink_ui_max_minutes_b561b3)) },
                                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                    modifier = Modifier.widthIn(min = 132.dp).weight(1f), isError = !validDuration)
                            }
                            if (!validDuration) Text(stringResource(R.string.brink_ui_use_a_maximum_at_least_as_long_as_the_minimum_ffa446),
                                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        SmartEditorChoice(stringResource(R.string.brink_playlist_rules_media_type),
                            rules.mediaType, BrinkSmartMediaType.entries, { when (it) {
                                BrinkSmartMediaType.Any -> "Audio and video"
                                BrinkSmartMediaType.Audio -> "Audio only"
                                BrinkSmartMediaType.Video -> "Video only"
                            } }) { rules = rules.copy(mediaType = it) }
                        SmartEditorToggle(stringResource(R.string.brink_ui_liked_episodes_only_701b01), rules.likedOnly) {
                            rules = rules.copy(likedOnly = it)
                        }
                        SmartEditorToggle(stringResource(R.string.brink_ui_include_archived_episodes_ae2bfb), rules.includeArchived) {
                            rules = rules.copy(includeArchived = it)
                        }
                    }
                }
            }
            Button(onClick = {
                if (!committing) {
                    committing = true
                    feedback(BrinkHaptic.Confirm)
                    onSave(name.trim(), rules.copy(minDurationSec = min, maxDurationSec = max).validated())
                    dismiss()
                }
            }, modifier = Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space200).heightIn(min = 48.dp),
                shapes = ButtonDefaults.shapes(), enabled = !committing && name.isNotBlank() && validDuration && validFolder) {
                Text(stringResource(R.string.brink_ui_save_1509f5))
            }
        }
    }
    if (showPicker) SmartShowPicker(shows, rules.showIds, { rules = rules.copy(showIds = it) }) { showPicker = false }
    if (folderPicker) SmartFolderPicker(folders, rules.folderId, { rules = rules.copy(folderId = it) }) { folderPicker = false }
}

@Composable
private fun SmartEditorRow(title: String, value: String?, icon: ImageVector = BrinkSymbols.KeyboardArrowRight,
    onClick: () -> Unit) {
    ListItem(onClick = onClick, content = { Text(title) },
        supportingContent = value?.let { { Text(it) } },
        trailingContent = { Icon(icon, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent))
}

@Composable
private fun SmartEditorToggle(title: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(content = { Text(title) }, trailingContent = {
        Switch(checked, { feedback(BrinkHaptic.Selection); onCheckedChange(it) })
    }, colors = ListItemDefaults.colors(containerColor = Color.Transparent))
}

@Composable
private fun <T> SmartEditorChoice(title: String, selected: T, options: List<T>, label: (T) -> String, choose: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Box {
        SmartEditorRow(title, brinkUiLabel(label(selected)), icon = BrinkSymbols.ArrowDropDown) { feedback(BrinkHaptic.Press); expanded = true }
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option -> DropdownMenuItem(text = { Text(brinkUiLabel(label(option))) },
                trailingIcon = { if (option == selected) Icon(BrinkSymbols.Check, null) },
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
                if (shows.isEmpty()) item {
                    EmptyCollection(stringResource(R.string.brink_library_no_follows), stringResource(R.string.brink_library_find_follows),
                        BrinkSymbols.Podcasts, compact = true)
                } else if (candidates.isEmpty()) item {
                    EmptyCollection(stringResource(R.string.brink_library_no_matches), "", BrinkSymbols.Search, BrinkEmptyStyle.Search, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { query = "" }
                    }
                }
                items(candidates, key = { it.id }) { show ->
                    val checked = show.id in selected
                    ListItem(content = { Text(show.title) }, selected = checked,
                        onClick = { feedback(BrinkHaptic.Selection); change(toggle(selected, show.id)) },
                        trailingContent = { Checkbox(checked, onCheckedChange = null) })
                }
                if (candidates.size == 50) item { Text(stringResource(R.string.brink_ui_search_to_find_more_shows_204bde), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_done_11a676)) } },
        dismissButton = { TextButton(onClick = { change(emptySet()); onDismiss() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_all_followed_shows_de3968)) } })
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
                if (folders.isEmpty()) item {
                    EmptyCollection(stringResource(R.string.brink_library_no_folders), stringResource(R.string.brink_ui_create_a_folder_in_library_first_215743),
                        BrinkSymbols.Folder, compact = true)
                } else if (candidates.isEmpty()) item {
                    EmptyCollection(stringResource(R.string.brink_library_no_matches), "", BrinkSymbols.Search, BrinkEmptyStyle.Search, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { query = "" }
                    }
                }
                if (candidates.size == 50) item { Text(stringResource(R.string.brink_ui_search_to_find_more_folders_82a8d3), style = MaterialTheme.typography.bodySmall) }
            }
        }
    }, confirmButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_done_11a676)) } })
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
