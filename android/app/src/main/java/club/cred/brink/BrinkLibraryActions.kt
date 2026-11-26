@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale

internal fun BrinkLibraryPresentation.titleRes() = when (this) {
    BrinkLibraryPresentation.Folders -> R.string.brink_ui_folders_c4d6bb
    BrinkLibraryPresentation.Shelf -> R.string.brink_library_shelf
}

private enum class LibraryMenu(val title: Int) {
    Main(R.string.brink_library_display_options), Sort(R.string.brink_library_sort_by),
    Layout(R.string.brink_ui_layout_a51190), Badges(R.string.brink_ui_badges_185d8e),
    Default(R.string.brink_library_default_view),
}

@Composable
internal fun BrinkLibraryHeader(
    state: BrinkState,
    model: BrinkViewModel,
    presentation: BrinkLibraryPresentation,
    followedCount: Int,
    unfiledCount: Int,
    onCreate: () -> Unit,
    onProfile: (() -> Unit)?,
    onSetDefault: (BrinkLibraryPresentation) -> Unit,
    onShare: () -> Unit,
    onArrangeShows: () -> Unit,
    onArrangeFolders: () -> Unit,
    onSuggest: () -> Unit,
    onUnfiled: () -> Unit,
) {
    var menu by remember { mutableStateOf<LibraryMenu?>(null) }
    val settings = state.librarySettings
    val feedback = LocalBrinkFeedback.current
    val controls: @Composable () -> Unit = {
        val actions = buildList {
            if (presentation == BrinkLibraryPresentation.Folders) {
                add(BrinkIconAction(Icons.Default.Add, stringResource(R.string.brink_ui_new_folder_cf28f4), !state.restoring) {
                    feedback(BrinkHaptic.Press)
                    onCreate()
                })
            }
            add(BrinkIconAction(Icons.Default.MoreHoriz, stringResource(R.string.brink_library_display_options)) { menu = LibraryMenu.Main })
        }
        BrinkIconActionGroup(actions) {
            DropdownMenu(expanded = menu != null, onDismissRequest = { menu = null }) {
                val current = menu
                if (current != null && current != LibraryMenu.Main) {
                    DropdownMenuItem(text = { Text(stringResource(current.title)) },
                        leadingIcon = { Icon(Icons.AutoMirrored.Filled.ArrowBack, null) }, onClick = { menu = LibraryMenu.Main })
                    HorizontalDivider()
                }
                when (current) {
                    null, LibraryMenu.Main -> {
                        LibraryMenu.entries.drop(1).forEach { option ->
                            DropdownMenuItem(text = { Text(stringResource(option.title)) }, onClick = { menu = option })
                        }
                        HorizontalDivider()
                        LibraryMenuOption(stringResource(R.string.brink_library_hide_played), settings.hidePlayedPodcasts) {
                            menu = null
                            model.updateLibrarySettings { it.copy(hidePlayedPodcasts = !it.hidePlayedPodcasts) }
                        }
                        if (followedCount > 1) DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_reorder_shows)) },
                            onClick = { menu = null; onArrangeShows() })
                        if (state.folders.size > 1) DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_reorder_folders)) },
                            onClick = { menu = null; onArrangeFolders() })
                        if (followedCount > 0) {
                            HorizontalDivider()
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_share_shows)) }, enabled = !state.sharing,
                                onClick = { menu = null; onShare() })
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_add_suggested)) }, enabled = !state.restoring,
                                onClick = { menu = null; onSuggest() })
                        }
                        if (state.folders.isNotEmpty() && unfiledCount > 0) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_unfiled_d64dc9)) },
                                onClick = { menu = null; onUnfiled() })
                        }
                    }
                    LibraryMenu.Sort -> BrinkLibrarySort.entries.forEach { option ->
                        LibraryMenuOption(brinkUiLabel(option.label), settings.sort == option) {
                            menu = null
                            model.updateLibrarySettings { it.copy(sort = option) }
                            if (option == BrinkLibrarySort.Custom && settings.customOrder.isEmpty() && followedCount > 1) onArrangeShows()
                        }
                    }
                    LibraryMenu.Layout -> BrinkLibraryLayout.entries.forEach { option ->
                        val label = when (option) {
                            BrinkLibraryLayout.LargeGrid -> stringResource(R.string.brink_library_large_shelf)
                            BrinkLibraryLayout.SmallGrid -> stringResource(R.string.brink_library_compact_shelf)
                            BrinkLibraryLayout.List -> brinkUiLabel(option.label)
                        }
                        LibraryMenuOption(label, settings.layout == option) {
                            menu = null
                            model.updateLibrarySettings { it.copy(layout = option) }
                        }
                    }
                    LibraryMenu.Badges -> BrinkLibraryBadge.entries.forEach { option ->
                        LibraryMenuOption(brinkUiLabel(option.label), settings.badge == option) {
                            menu = null
                            model.updateLibrarySettings { it.copy(badge = option) }
                        }
                    }
                    LibraryMenu.Default -> BrinkLibraryPresentation.entries.forEach { option ->
                        LibraryMenuOption(stringResource(option.titleRes()), settings.presentation == option) {
                            menu = null
                            onSetDefault(option)
                        }
                    }
                }
            }
        }
    }
    BrinkPageHeader(stringResource(R.string.brink_ui_library_dc20b3), onProfile = onProfile, actions = controls)
}

@Composable
internal fun BrinkLibraryFolderHeader(
    folder: BrinkLibraryFolder,
    visibleCount: Int,
    settings: BrinkLibrarySettings,
    state: BrinkState,
    model: BrinkViewModel,
    back: () -> Unit,
    edit: () -> Unit,
    share: () -> Unit,
    remove: () -> Unit,
) {
    var menu by remember(folder.key) { mutableStateOf(false) }
    val saved = folder.saved
    Row(Modifier.fillMaxWidth().padding(bottom = 20.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledTonalIconButton(onClick = back, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(folder.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(pluralStringResource(R.plurals.brink_library_podcast_count, visibleCount, visibleCount),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val actions = buildList {
            if (folder.canEdit) add(BrinkIconAction(Icons.Default.Edit, stringResource(R.string.brink_library_edit_folder), !state.restoring, edit))
            if (saved != null || folder.shows.isNotEmpty()) {
                add(BrinkIconAction(Icons.Default.MoreHoriz, stringResource(R.string.brink_library_folder_actions)) { menu = true })
            }
        }
        if (actions.isNotEmpty()) BrinkIconActionGroup(actions) {
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_library_share_shows)) },
                    enabled = folder.shows.isNotEmpty() && !state.sharing, onClick = { menu = false; share() })
                if (saved != null) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) },
                        enabled = !state.restoring, onClick = { menu = false; remove() })
                    HorizontalDivider()
                    Text(stringResource(R.string.brink_library_sort_by), Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        style = MaterialTheme.typography.labelMedium)
                    LibraryMenuOption(stringResource(R.string.brink_ui_use_library_order_3b7603), saved.id !in settings.folderSorts) {
                        menu = false
                        model.updateLibrarySettings { it.copy(folderSorts = it.folderSorts - saved.id) }
                    }
                    BrinkLibrarySort.entries.forEach { option ->
                        LibraryMenuOption(brinkUiLabel(option.label), settings.folderSorts[saved.id] == option) {
                            menu = false
                            model.updateLibrarySettings { it.copy(folderSorts = it.folderSorts + (saved.id to option)) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryMenuOption(label: String, checked: Boolean, onClick: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    DropdownMenuItem(text = { Text(label) }, onClick = { feedback(BrinkHaptic.Selection); onClick() },
        trailingIcon = { if (checked) Icon(Icons.Default.Check, stringResource(R.string.brink_library_selected)) })
}

@Composable
internal fun BrinkLibraryShowOrderSheet(followed: List<Show>, settings: BrinkLibrarySettings, model: BrinkViewModel, onDismiss: () -> Unit) {
    val titles = remember(followed) { followed.associate { it.id to it.title } }
    val orderedFollows = remember(followed) { followed.sortedBy { it.title.lowercase(Locale.ROOT) }.map { it.id } }
    val order = remember(orderedFollows, settings.customOrder) { BrinkLibraryPolicy.customOrder(settings, orderedFollows) }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_library_reorder_shows), onDismiss) { _ ->
        item {
            Text(stringResource(R.string.brink_ui_move_shows_up_or_down_new_shows_join_the_end_6917e7),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp))
        }
        items(order.size, key = { order[it] }) { position ->
            val id = order[position]
            LibraryOrderRow(titles.getValue(id), position, order.lastIndex, moveToTop = true) { offset ->
                model.updateLibrarySettings {
                    val current = BrinkLibraryPolicy.customOrder(it, orderedFollows)
                    it.copy(sort = BrinkLibrarySort.Custom, customOrder = BrinkOrderedChoices.move(current, id, offset))
                }
            }
        }
    }
}

@Composable
internal fun BrinkLibraryFolderOrderSheet(folders: List<BrinkFolder>, model: BrinkViewModel, onDismiss: () -> Unit) {
    BrinkPlaybackModalSheet(stringResource(R.string.brink_library_reorder_folders), onDismiss) { _ ->
        items(folders.size, key = { folders[it].id }) { index ->
            val folder = folders[index]
            LibraryOrderRow(folder.name, index, folders.lastIndex) { offset -> model.moveFolder(folder.id, offset) }
        }
    }
}

@Composable
private fun LibraryOrderRow(name: String, position: Int, lastIndex: Int, moveToTop: Boolean = false, onMove: (Int) -> Unit) {
    ListItem(trailingContent = {
            BrinkIconActionGroup(buildList {
                if (moveToTop) add(BrinkIconAction(Icons.Default.VerticalAlignTop,
                    stringResource(R.string.brink_library_move_to_top, name), position > 0) { onMove(-position) })
                add(BrinkIconAction(Icons.Default.KeyboardArrowUp, stringResource(R.string.brink_library_move_up, name), position > 0) { onMove(-1) })
                add(BrinkIconAction(Icons.Default.KeyboardArrowDown, stringResource(R.string.brink_library_move_down, name), position < lastIndex) { onMove(1) })
            })
        }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Text(name, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun BrinkLibrarySuggestionsSheet(suggestions: List<Pair<String, List<String>>>, model: BrinkViewModel, onDismiss: () -> Unit) {
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_suggested_folders_557d63), onDismiss) { dismiss ->
        if (suggestions.isEmpty()) item {
            EmptyCollection(stringResource(R.string.brink_library_no_suggestions),
                stringResource(R.string.brink_library_suggestions_empty), Icons.Default.CreateNewFolder)
        }
        items(suggestions, key = { it.first }) { (name, ids) ->
            ListItem(supportingContent = { Text(pluralStringResource(R.plurals.brink_library_podcast_count, ids.size, ids.size)) },
                trailingContent = {
                    TextButton(onClick = { model.saveSuggestedFolders(setOf(name)) }) {
                        Text(stringResource(R.string.brink_ui_create_475949))
                    }
                }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) { Text(name) }
        }
        if (suggestions.size > 1) item {
            Button(onClick = { if (model.saveSuggestedFolders(suggestions.mapTo(HashSet()) { it.first })) dismiss() }) {
                Text(stringResource(R.string.brink_library_create_all_folders, suggestions.size))
            }
        }
    }
}
