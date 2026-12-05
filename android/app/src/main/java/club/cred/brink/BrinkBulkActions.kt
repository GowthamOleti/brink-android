@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.PocketCastsSelectionPolicy

/** Explicit operations are idempotent; a mixed selection never accidentally toggles half a batch. */
enum class BrinkBulkAction { PlayNext, PlayLast, RemoveFromQueue, Download, RemoveDownloads, MarkPlayed, MarkUnplayed, Like, Unlike, Archive, Unarchive }

/** Preserve native pending order and the currently playing item while moving a chosen batch. */
internal object BrinkBulkQueuePolicy {
    fun merge(pending: List<String>, selected: List<String>, currentId: String?, next: Boolean): List<String> {
        val batch = PocketCastsSelectionPolicy.add(emptyList(), selected.asSequence()).filterNot { it == currentId }
        val members = batch.toHashSet()
        val rest = pending.asSequence().filter { it.isNotBlank() && it != currentId && it !in members }.distinct().toList()
        return if (next) batch + rest else rest + batch
    }
}

@Stable
internal class BrinkEpisodeSelection {
    var active by mutableStateOf(false)
        private set
    var ids by mutableStateOf<List<String>>(emptyList())
        private set
    fun start(id: String? = null) { active = true; if (id != null) ids = PocketCastsSelectionPolicy.add(ids, sequenceOf(id)) }
    fun toggle(id: String) { if (!active) start(id) else ids = PocketCastsSelectionPolicy.toggle(ids, id) }
    fun selectShown(shown: List<String>) { active = true; ids = PocketCastsSelectionPolicy.add(ids, shown.asSequence()) }
    fun prune(validIds: Set<String>) { ids = PocketCastsSelectionPolicy.retain(ids, validIds) }
    fun clear() { active = false; ids = emptyList() }

    companion object {
        val Saver = listSaver<BrinkEpisodeSelection, String>(
            save = { listOf(if (it.active) "1" else "0") + it.ids },
            restore = { saved -> BrinkEpisodeSelection().apply {
                if (saved.firstOrNull() == "1") { start(); selectShown(saved.drop(1)) }
            } },
        )
    }
}

/** Scope changes/restore replacements cannot carry selected IDs into another library or screen. */
@Composable
internal fun rememberBrinkEpisodeSelection(scope: String): BrinkEpisodeSelection {
    val epoch = BrinkStorage.restoreEpoch()
    val selection = rememberSaveable(scope, epoch, saver = BrinkEpisodeSelection.Saver) { BrinkEpisodeSelection() }
    BackHandler(selection.active) { selection.clear() }
    return selection
}

@Composable
internal fun BrinkBulkSelectionBar(selection: BrinkEpisodeSelection, state: BrinkState,
    model: BrinkViewModel, shownIds: List<String>, onInboxArchive: ((List<String>) -> Unit)? = null) {
    if (!selection.active) return
    val feedback = LocalBrinkFeedback.current
    val enabled = !state.bulkWorking && !state.restoring && !state.loadFailed
    val hasSelection = enabled && selection.ids.isNotEmpty()
    var menu by remember { mutableStateOf(false) }
    var playlistPicker by remember { mutableStateOf(false) }
    var removeConfirmation by remember { mutableStateOf(false) }
    fun act(action: BrinkBulkAction) {
        feedback(BrinkHaptic.Confirm)
        menu = false
        model.bulkEpisodes(selection.ids.toList(), action)
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh) {
        Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ActionIcon(BrinkSymbols.Close, stringResource(R.string.brink_ui_close_selection_737c4e), enabled = enabled) { selection.clear() }
                // Selection stops at the batch limit; a further checkbox did nothing and nothing said why.
                val selected = stringResource(R.string.brink_label_selected, selection.ids.size)
                Text(if (selection.ids.size >= PocketCastsSelectionPolicy.LIMIT) stringResource(R.string.brink_ui2_selected_at_limit, selected) else selected,
                    Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (state.bulkWorking) BrinkInlineLoadingIndicator()
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.selectShown(shownIds) }, enabled = enabled && shownIds.isNotEmpty(),
                        contentPadding = PaddingValues(horizontal = BrinkSpacing.space50),
                        shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_select_shown))
                    }
                }
                BrinkIconActionGroup(listOf(
                    BrinkIconAction(BrinkSymbols.PlaylistPlay, "Play selected next", hasSelection && state.connected) { act(BrinkBulkAction.PlayNext) },
                    if (onInboxArchive == null) BrinkIconAction(BrinkSymbols.Download, "Download selected", hasSelection) { act(BrinkBulkAction.Download) }
                    else BrinkIconAction(BrinkSymbols.Archive, "Archive selected", hasSelection) { onInboxArchive(selection.ids) },
                    BrinkIconAction(BrinkSymbols.MoreVert, "More selection actions", hasSelection) { feedback(BrinkHaptic.Press); menu = true },
                )) {
                    val inbox = onInboxArchive != null
                    // Grouped as Up Next, episode state and collections, so eleven actions read as three short lists.
                    BrinkGroupedMenu(menu, { menu = false }, listOf(
                        buildList {
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_add_to_end_of_up_next_3b4447), state.connected) { act(BrinkBulkAction.PlayLast) })
                            // The Inbox lists neither queued nor archived episodes, so these always did nothing there.
                            if (!inbox) add(BrinkMenuEntry(stringResource(R.string.brink_ui_remove_from_up_next_357fcf), state.connected) { act(BrinkBulkAction.RemoveFromQueue) })
                        },
                        buildList {
                            if (!inbox) add(BrinkMenuEntry(stringResource(R.string.brink_ui_archive_534112)) {
                                // Archive works as everywhere else: at once with Undo, keeping copies until Undo goes.
                                // This confirmed, deleted the copies and offered no way back.
                                menu = false; feedback(BrinkHaptic.Confirm); model.archiveFromInbox(selection.ids.toList()); selection.clear()
                            })
                            else add(BrinkMenuEntry(stringResource(R.string.brink_ui_download_d6eafe)) { act(BrinkBulkAction.Download) })
                            if (!inbox) add(BrinkMenuEntry(stringResource(R.string.brink_ui_unarchive_f56531)) { act(BrinkBulkAction.Unarchive) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_mark_played_ec3643)) { act(BrinkBulkAction.MarkPlayed) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_mark_unplayed_03a2dc)) { act(BrinkBulkAction.MarkUnplayed) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_like_selected_2ca063)) { act(BrinkBulkAction.Like) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_unlike_selected_2c9ca8)) { act(BrinkBulkAction.Unlike) })
                        },
                        listOf(
                            BrinkMenuEntry(stringResource(R.string.brink_ui_add_to_playlist_5d0200)) { menu = false; playlistPicker = true },
                            BrinkMenuEntry(stringResource(R.string.brink_ui_remove_downloads_dd5ac5)) { menu = false; removeConfirmation = true },
                        ),
                    ))
                }
            }
        }
    }
    if (playlistPicker) BrinkBottomSheet(pluralStringResource(R.plurals.brink_ui_add_episodes_to_playlist_28f29c, selection.ids.size, selection.ids.size), { playlistPicker = false }) { dismiss ->
        if (state.playlists.isEmpty()) Text(stringResource(R.string.brink_ui_create_a_manual_playlist_in_library_first_868dda))
        else LazyColumn(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
            items(state.playlists, key = { it.id }) { playlist ->
                val count = playlist.episodeIds.size
                ListItem(content = { Text(playlist.name) }, supportingContent = { Text(pluralStringResource(R.plurals.brink_queue_episodes, count, count)) },
                    onClick = { feedback(BrinkHaptic.Confirm); model.bulkAddToPlaylist(selection.ids.toList(), playlist.id); dismiss() },
                    enabled = hasSelection,
                    leadingContent = { Icon(BrinkSymbols.QueueMusic, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
            }
        }
    }
    if (removeConfirmation) BrinkAlertDialog(onDismissRequest = { removeConfirmation = false },
        title = { Text(stringResource(R.string.brink_ui_remove_selected_downloads_b2c997)) },
        text = { Text(stringResource(R.string.brink_label_remove_offline_copies_for_up_to_selected_episodes_copi, selection.ids.size)) },
        confirmButton = { TextButton(enabled = hasSelection, onClick = { removeConfirmation = false; act(BrinkBulkAction.RemoveDownloads) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_remove_downloads_6ea41d)) } },
        dismissButton = { TextButton(onClick = { removeConfirmation = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}
