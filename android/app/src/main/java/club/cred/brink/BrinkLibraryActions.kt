@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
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
    BrinkLibraryPresentation.Shelf -> R.string.brink_design_search_shows
}

private enum class LibraryMenu(val title: Int) {
    Main(R.string.brink_library_display_options), Sort(R.string.brink_library_sort_by),
    Layout(R.string.brink_ui_layout_a51190), Badges(R.string.brink_ui_badges_185d8e),
    Default(R.string.brink_library_default_view), Episodes(R.string.brink_p15_lib_episode_settings),
}

@Composable
internal fun BrinkLibraryHeader(
    state: BrinkState,
    model: BrinkViewModel,
    followedCount: Int,
    onPlaylists: () -> Unit,
    onProfile: (() -> Unit)?,
    onSetDefault: (BrinkLibraryPresentation) -> Unit,
    onShare: () -> Unit,
    onArrangeShows: () -> Unit,
    onArrangeFolders: () -> Unit,
    onSuggestFolders: (() -> Unit)? = null,
    openSettings: ((BrinkSettingsCategory) -> Unit)? = null,
) {
    var menu by remember { mutableStateOf<LibraryMenu?>(null) }
    val settings = state.librarySettings
    val actions = listOf(BrinkIconAction(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_library_display_options)) {
        menu = LibraryMenu.Main
    })
    val controls: @Composable () -> Unit = {
            BrinkMoreMenu(expanded = menu != null, onDismissRequest = { menu = null }) {
                val current = menu
                if (current != null && current != LibraryMenu.Main) {
                    BrinkMoreItem(text = { Text(stringResource(current.title)) },
                        leadingIcon = { Icon(BrinkSymbols.ArrowBack, null) }, onClick = { menu = LibraryMenu.Main })
                    HorizontalDivider()
                }
                when (current) {
                    null, LibraryMenu.Main -> {
                        LibraryMenu.entries.drop(1).forEach { option ->
                            BrinkMoreItem(text = { Text(stringResource(option.title)) }, onClick = { menu = option })
                        }
                        HorizontalDivider()
                        BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_playlists_dcd0a4)) },
                            leadingIcon = { Icon(BrinkSymbols.Playlists, null) }, onClick = { menu = null; onPlaylists() })
                        LibraryMenuOption(stringResource(R.string.brink_library_hide_played), settings.hidePlayedPodcasts) {
                            menu = null
                            model.updateLibrarySettings { it.copy(hidePlayedPodcasts = !it.hidePlayedPodcasts) }
                        }
                        if (followedCount > 1) BrinkMoreItem(text = { Text(stringResource(R.string.brink_library_reorder_shows)) },
                            onClick = { menu = null; onArrangeShows() })
                        if (state.folders.size > 1) BrinkMoreItem(text = { Text(stringResource(R.string.brink_library_reorder_folders)) },
                            onClick = { menu = null; onArrangeFolders() })
                        if (onSuggestFolders != null) BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_lib_add_suggested)) },
                            leadingIcon = { Icon(BrinkSymbols.Folder, null) }, enabled = !state.restoring,
                            onClick = { menu = null; onSuggestFolders() })
                        if (followedCount > 0) {
                            HorizontalDivider()
                            BrinkMoreItem(text = { Text(stringResource(R.string.brink_library_share_shows)) }, enabled = !state.sharing,
                                onClick = { menu = null; onShare() })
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
                            BrinkLibraryLayout.LargeGrid -> stringResource(R.string.brink_library_large_grid)
                            BrinkLibraryLayout.SmallGrid -> stringResource(R.string.brink_library_compact_grid)
                            BrinkLibraryLayout.DenseGrid -> stringResource(R.string.brink_library_dense_grid)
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
                    // iPhone's Library "Episode settings": where episode lists, cards and swipes are set.
                    LibraryMenu.Episodes -> {
                        if (openSettings != null) BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_lib_episode_limits)) },
                            leadingIcon = { Icon(BrinkSymbols.Tune, null) },
                            onClick = { menu = null; openSettings(BrinkSettingsCategory.Inbox) })
                        LibraryMenuOption(stringResource(R.string.brink_p15_lib_compact_cards), settings.inbox.compact) {
                            menu = null
                            model.updateLibrarySettings { it.copy(inbox = it.inbox.copy(compact = !it.inbox.compact)) }
                        }
                        if (openSettings != null) BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_lib_swipe_actions)) },
                            leadingIcon = { Icon(BrinkSymbols.UpNext, null) },
                            onClick = { menu = null; openSettings(BrinkSettingsCategory.UpNext) })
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
    val libraryEyebrow = followedCount.takeIf { it > 0 }?.let { pluralStringResource(R.plurals.brink_library_podcast_count, it, it) }
    BrinkPageHeader(stringResource(R.string.brink_ui_library_dc20b3), onProfile = onProfile,
        groupActions = actions, groupMenu = controls, eyebrow = libraryEyebrow)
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
    largeTiles: Boolean = false,
    onToggleTiles: (() -> Unit)? = null,
) {
    var menu by remember(folder.key) { mutableStateOf(false) }
    val saved = folder.saved
    Row(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space250), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        FilledTonalIconButton(onClick = back, shapes = IconButtonDefaults.shapes()) {
            Icon(BrinkSymbols.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Text(folder.name, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(pluralStringResource(R.plurals.brink_library_podcast_count, visibleCount, visibleCount),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        val actions = buildList {
            if (folder.canEdit) add(BrinkIconAction(BrinkSymbols.Edit, stringResource(R.string.brink_library_edit_folder), !state.restoring, onClick = edit))
            if (saved != null || folder.shows.isNotEmpty()) {
                add(BrinkIconAction(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_library_folder_actions)) { menu = true })
            }
        }
        if (actions.isNotEmpty()) BrinkIconActionGroup(actions) {
            BrinkMoreMenu(menu, onDismissRequest = { menu = false }) {
                BrinkMoreItem(text = { Text(stringResource(R.string.brink_library_share_shows)) },
                    enabled = folder.shows.isNotEmpty() && !state.sharing, onClick = { menu = false; share() })
                // iPhone folder page: larger or smaller tiles for this visit.
                if (onToggleTiles != null) BrinkMoreItem(
                    text = { Text(stringResource(if (largeTiles) R.string.brink_p15_lib_smaller_tiles else R.string.brink_p15_lib_larger_tiles)) },
                    leadingIcon = { Icon(BrinkSymbols.Dashboard, null) }, onClick = { menu = false; onToggleTiles() })
                if (saved != null) {
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) },
                        enabled = !state.restoring, onClick = { menu = false; remove() })
                    HorizontalDivider()
                    Text(stringResource(R.string.brink_library_sort_by), Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100),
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
    BrinkMoreItem(text = { Text(label) }, onClick = { feedback(BrinkHaptic.Selection); onClick() },
        trailingIcon = { if (checked) Icon(BrinkSymbols.Check, stringResource(R.string.brink_library_selected)) })
}

@Composable
internal fun BrinkLibraryShowOrderSheet(followed: List<Show>, settings: BrinkLibrarySettings, model: BrinkViewModel, onDismiss: () -> Unit) {
    val titles = remember(followed) { followed.associate { it.id to it.title } }
    val orderedFollows = remember(followed) { followed.sortedBy { it.title.lowercase(Locale.ROOT) }.map { it.id } }
    val order = remember(orderedFollows, settings.customOrder) { BrinkLibraryPolicy.customOrder(settings, orderedFollows) }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_library_reorder_shows), onDismiss, headerIcon = BrinkSymbols.Reorder,
        itemSpacing = ListItemDefaults.SegmentedGap) { _ ->
        item {
            Text(stringResource(R.string.brink_ui_move_shows_up_or_down_new_shows_join_the_end_6917e7),
                style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = BrinkSpacing.space150))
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
    BrinkPlaybackModalSheet(stringResource(R.string.brink_library_reorder_folders), onDismiss, headerIcon = BrinkSymbols.Reorder,
        itemSpacing = ListItemDefaults.SegmentedGap) { _ ->
        items(folders.size, key = { folders[it].id }) { index ->
            val folder = folders[index]
            LibraryOrderRow(folder.name, index, folders.lastIndex) { offset -> model.moveFolder(folder.id, offset) }
        }
    }
}

@Composable
private fun LibraryOrderRow(name: String, position: Int, lastIndex: Int, moveToTop: Boolean = false, onMove: (Int) -> Unit) {
    SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(position, lastIndex + 1),
        content = { Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        trailingContent = {
            BrinkIconActionGroup(buildList {
                if (moveToTop) add(BrinkIconAction(BrinkSymbols.VerticalAlignTop,
                    stringResource(R.string.brink_library_move_to_top, name), position > 0) { onMove(-position) })
                add(BrinkIconAction(BrinkSymbols.KeyboardArrowUp, stringResource(R.string.brink_library_move_up, name), position > 0) { onMove(-1) })
                add(BrinkIconAction(BrinkSymbols.KeyboardArrowDown, stringResource(R.string.brink_library_move_down, name), position < lastIndex) { onMove(1) })
            })
        }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}
