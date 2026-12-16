@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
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
    // Measured separately from the scrolling viewport. Never saved across window changes.
    var toolbarHeight by mutableIntStateOf(0)
    @Composable fun toolbarInset() = with(LocalDensity.current) {
        if (active) toolbarHeight.toDp() else BrinkSpacing.space0
    }

    var active by mutableStateOf(false)
        private set
    var ids by mutableStateOf<List<String>>(emptyList())
        private set
    fun start(id: String? = null) { active = true; if (id != null) ids = PocketCastsSelectionPolicy.add(ids, sequenceOf(id)) }
    fun toggle(id: String) { if (!active) start(id) else ids = PocketCastsSelectionPolicy.toggle(ids, id) }
    fun selectShown(shown: List<String>) { active = true; ids = PocketCastsSelectionPolicy.add(ids, shown.asSequence()) }
    fun prune(validIds: Set<String>) { ids = PocketCastsSelectionPolicy.retain(ids, validIds) }
    fun clear() { active = false; ids = emptyList() }
    /** The rows the screen shows, top to bottom, for iPhone's Select All Above / Below. Not saved: the screen sets it. */
    var order by mutableStateOf<List<String>>(emptyList())
    /** [id]'s row and every row above (or below) it; empty when the row isn't among the shown ones. */
    fun range(id: String, above: Boolean): List<String> = BrinkSelectionRange.of(order, id, above)
    fun rangeSelected(id: String, above: Boolean): Boolean = range(id, above).let { rows -> rows.isNotEmpty() && ids.containsAll(rows) }
    fun selectRange(id: String, above: Boolean, select: Boolean) {
        val rows = range(id, above)
        if (rows.isEmpty()) return
        active = true
        ids = if (select) PocketCastsSelectionPolicy.add(ids, rows.asSequence()) else rows.toHashSet().let { drop -> ids.filterNot { it in drop } }
    }

    companion object {
        val Saver = listSaver<BrinkEpisodeSelection, String>(
            save = { listOf(if (it.active) "1" else "0") + it.ids },
            restore = { saved -> BrinkEpisodeSelection().apply {
                if (saved.firstOrNull() == "1") { start(); selectShown(saved.drop(1)) }
            } },
        )
    }
}

internal object BrinkSelectionRange {
    fun of(order: List<String>, id: String, above: Boolean): List<String> {
        val at = order.indexOf(id)
        if (at < 0) return emptyList()
        return if (above) order.subList(0, at + 1).toList() else order.subList(at, order.size).toList()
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
internal fun BoxScope.BrinkBulkSelectionBar(selection: BrinkEpisodeSelection, state: BrinkState,
    model: BrinkViewModel, shownIds: List<String>, onInboxArchive: ((List<String>) -> Unit)? = null,
    onRemoveFromHistory: ((List<String>) -> Unit)? = null,
    /** Manual playlists only: iPhone's bulk "Remove from Playlist"; the page confirms first. */
    onRemoveFromPlaylist: ((List<String>) -> Unit)? = null,
    /** Files only: iPhone's bulk "Delete N files"; the page confirms first. */
    onDeleteFiles: ((List<String>) -> Unit)? = null,
    /** Up Next only: iPhone's Selection Toolbar, the listener's chosen bar and More order. */
    upNextToolbar: BrinkUpNextToolbarLayout? = null, onCustomizeToolbar: (() -> Unit)? = null) {
    val drop = LocalBrinkCreateButtonDrop.current
    val calm = rememberBrinkDeviceProfile().calmMotion
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = selection.active,
        modifier = Modifier.align(Alignment.BottomCenter)
            .padding(bottom = LocalBrinkPageBottomInset.current)
            .offset { IntOffset(0, drop().roundToPx()) }
            .onSizeChanged { selection.toolbarHeight = it.height },
        enter = if (calm) EnterTransition.None else fadeIn(motion.fastEffectsSpec()) +
            scaleIn(motion.defaultSpatialSpec(), initialScale = .65f, transformOrigin = TransformOrigin(.5f, 1f)),
        exit = if (calm) ExitTransition.None else fadeOut(motion.fastEffectsSpec()) +
            scaleOut(motion.fastSpatialSpec(), targetScale = .8f, transformOrigin = TransformOrigin(.5f, 1f)),
    ) {
        BrinkSelectionToolbar(selection, state, model, shownIds, onInboxArchive, onRemoveFromHistory,
            onRemoveFromPlaylist, onDeleteFiles, upNextToolbar, onCustomizeToolbar)
    }
}

@Composable
private fun BrinkSelectionToolbar(
    selection: BrinkEpisodeSelection, state: BrinkState, model: BrinkViewModel, shownIds: List<String>,
    onInboxArchive: ((List<String>) -> Unit)?, onRemoveFromHistory: ((List<String>) -> Unit)?,
    onRemoveFromPlaylist: ((List<String>) -> Unit)?, onDeleteFiles: ((List<String>) -> Unit)?,
    upNextToolbar: BrinkUpNextToolbarLayout?, onCustomizeToolbar: (() -> Unit)?,
) {
    val feedback = LocalBrinkFeedback.current
    val enabled = selection.active && !state.bulkWorking && !state.restoring && !state.loadFailed
    val hasSelection = enabled && selection.ids.isNotEmpty()
    var menu by remember { mutableStateOf(false) }
    var playlistPicker by remember { mutableStateOf(false) }
    var removeConfirmation by remember { mutableStateOf(false) }
    fun act(action: BrinkBulkAction) {
        feedback(BrinkHaptic.Confirm)
        menu = false
        model.bulkEpisodes(selection.ids.toList(), action)
    }
    val count = selection.ids.size
    val selectShown = stringResource(R.string.brink_select_shown)
    val selected = stringResource(R.string.brink_label_selected, count)
    val atLimit = count >= PocketCastsSelectionPolicy.LIMIT
    val status = if (atLimit) stringResource(R.string.brink_ui2_selected_at_limit, selected) else selected
    fun selectAll() {
        feedback(BrinkHaptic.Selection)
        menu = false
        selection.selectShown(shownIds)
    }
    val selectEntry = BrinkMenuEntry(selectShown, enabled && shownIds.isNotEmpty() && !atLimit,
        icon = BrinkSymbols.Checklist) { selectAll() }
    BoxWithConstraints(Modifier.padding(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space100)) {
        val group = Modifier.widthIn(max = (maxWidth - 112.dp).coerceAtLeast(48.dp))
        HorizontalFloatingToolbar(
            expanded = count > 0,
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space100),
            colors = FloatingToolbarDefaults.standardFloatingToolbarColors(
                toolbarContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
            trailingContent = {
                if (upNextToolbar != null) {
                    fun perform(action: BrinkUpNextToolbarAction) = when (action) {
                        BrinkUpNextToolbarAction.MoveToTop -> act(BrinkBulkAction.PlayNext)
                        BrinkUpNextToolbarAction.MoveToBottom -> act(BrinkBulkAction.PlayLast)
                        BrinkUpNextToolbarAction.Download -> act(BrinkBulkAction.Download)
                        BrinkUpNextToolbarAction.MarkPlayed -> act(BrinkBulkAction.MarkPlayed)
                        BrinkUpNextToolbarAction.Like -> act(BrinkBulkAction.Like)
                        BrinkUpNextToolbarAction.Remove -> act(BrinkBulkAction.RemoveFromQueue)
                        BrinkUpNextToolbarAction.AddToPlaylist -> { feedback(BrinkHaptic.Press); menu = false; playlistPicker = true }
                        BrinkUpNextToolbarAction.Archive -> {
                            menu = false; feedback(BrinkHaptic.Confirm); model.archiveFromInbox(selection.ids.toList()); selection.clear()
                        }
                    }
                    fun allowed(action: BrinkUpNextToolbarAction) = hasSelection && (state.connected || action !in BrinkUpNextToolbarPresentation.needsPlayer)
                    val labels = BrinkUpNextToolbarAction.entries.associateWith { stringResource(BrinkUpNextToolbarPresentation.label(it)) }
                    BrinkIconActionGroup(upNextToolbar.shown.map { action ->
                        BrinkIconAction(BrinkUpNextToolbarPresentation.icon(action), labels.getValue(action), allowed(action)) { perform(action) }
                    } + BrinkIconAction(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_p15_un_more_actions), enabled) { feedback(BrinkHaptic.Press); menu = true }, modifier = group) {
                        BrinkGroupedMenu(menu, { menu = false }, listOf(
                            listOf(selectEntry),
                            upNextToolbar.more.map { action -> BrinkMenuEntry(labels.getValue(action), allowed(action), icon = BrinkUpNextToolbarPresentation.icon(action)) { perform(action) } },
                            listOf(
                                BrinkMenuEntry(stringResource(R.string.brink_ui_mark_unplayed_03a2dc), hasSelection, icon = BrinkSymbols.RemoveDone) { act(BrinkBulkAction.MarkUnplayed) },
                                BrinkMenuEntry(stringResource(R.string.brink_ui_unlike_selected_2c9ca8), hasSelection, icon = BrinkSymbols.Favorite) { act(BrinkBulkAction.Unlike) },
                                BrinkMenuEntry(stringResource(R.string.brink_ui_remove_downloads_dd5ac5), hasSelection, icon = BrinkSymbols.Check) { menu = false; removeConfirmation = true },
                            ),
                            listOfNotNull(onCustomizeToolbar?.let { customize ->
                                BrinkMenuEntry(stringResource(R.string.brink_p15_un_customize_toolbar), icon = BrinkSymbols.Tune) { menu = false; customize() }
                            }),
                        ))
                    }
                } else BrinkIconActionGroup(listOf(
                    BrinkIconAction(BrinkSymbols.Download, stringResource(R.string.brink_ui_download_d6eafe), hasSelection) { act(BrinkBulkAction.Download) },
                    BrinkIconAction(BrinkSymbols.PlaylistPlay, stringResource(R.string.brink_ui_play_next_994ffa), hasSelection && state.connected) { act(BrinkBulkAction.PlayNext) },
                    BrinkIconAction(BrinkSymbols.PlaylistAdd, stringResource(R.string.brink_ui_add_to_playlist_5d0200), hasSelection) {
                        feedback(BrinkHaptic.Press); playlistPicker = true
                    },
                    BrinkIconAction(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_p15_un_more_actions), hasSelection) { feedback(BrinkHaptic.Press); menu = true },
                ), modifier = group) {
                    val inbox = onInboxArchive != null
                    // Grouped as Up Next, episode state and collections, so eleven actions read as three short lists.
                    BrinkGroupedMenu(menu, { menu = false }, listOf(
                        listOf(selectEntry),
                        buildList {
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_add_to_end_of_up_next_3b4447), state.connected, icon = BrinkSymbols.PlaylistAdd) { act(BrinkBulkAction.PlayLast) })
                            // The Inbox lists neither queued nor archived episodes, so these always did nothing there.
                            if (!inbox) add(BrinkMenuEntry(stringResource(R.string.brink_ui_remove_from_up_next_357fcf), state.connected, icon = BrinkSymbols.RemoveCircleOutline) { act(BrinkBulkAction.RemoveFromQueue) })
                        },
                        buildList {
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_archive_534112), icon = BrinkSymbols.Archive) {
                                menu = false; feedback(BrinkHaptic.Confirm)
                                if (onInboxArchive != null) onInboxArchive(selection.ids)
                                else { model.archiveFromInbox(selection.ids.toList()); selection.clear() }
                            })
                            if (!inbox) add(BrinkMenuEntry(stringResource(R.string.brink_ui_unarchive_f56531), icon = BrinkSymbols.Unarchive) { act(BrinkBulkAction.Unarchive) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_mark_played_ec3643), icon = BrinkSymbols.DoneAll) { act(BrinkBulkAction.MarkPlayed) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_mark_unplayed_03a2dc), icon = BrinkSymbols.RemoveDone) { act(BrinkBulkAction.MarkUnplayed) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_like_selected_2ca063), icon = BrinkSymbols.FavoriteBorder) { act(BrinkBulkAction.Like) })
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_unlike_selected_2c9ca8), icon = BrinkSymbols.Favorite) { act(BrinkBulkAction.Unlike) })
                        },
                        buildList {
                            add(BrinkMenuEntry(stringResource(R.string.brink_ui_remove_downloads_dd5ac5), icon = BrinkSymbols.Check) { menu = false; removeConfirmation = true })
                            // Listening History only: the page asks to confirm before it removes the rows.
                            if (onRemoveFromHistory != null) add(BrinkMenuEntry(stringResource(R.string.brink_p15_history_remove_selected), icon = BrinkSymbols.History) {
                                menu = false; onRemoveFromHistory(selection.ids.toList())
                            })
                            if (onRemoveFromPlaylist != null) add(BrinkMenuEntry(stringResource(R.string.brink_p15_remove_from_playlist), icon = BrinkSymbols.RemoveCircleOutline) {
                                menu = false; onRemoveFromPlaylist(selection.ids.toList())
                            })
                            if (onDeleteFiles != null) add(BrinkMenuEntry(pluralStringResource(R.plurals.brink_p15_lib_delete_files,
                                selection.ids.size, selection.ids.size)) { menu = false; onDeleteFiles(selection.ids.toList()) })
                        },
                    ))
                }
            },
        ) {
            ActionIcon(BrinkSymbols.Close, stringResource(R.string.brink_ui_close_selection_737c4e), enabled = enabled) { selection.clear() }
            if (state.bulkWorking) Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { BrinkInlineLoadingIndicator() }
            else if (count == 0) TextButton(onClick = ::selectAll, enabled = enabled && shownIds.isNotEmpty(),
                shapes = ButtonDefaults.shapes()) { Text(selectShown) }
            else Box(Modifier.size(48.dp).semantics { contentDescription = status }, contentAlignment = Alignment.Center) {
                Text(if (atLimit) "$count/${PocketCastsSelectionPolicy.LIMIT}" else count.toString(),
                    style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 1,
                    autoSize = TextAutoSize.StepBased(minFontSize = 8.sp, maxFontSize = 18.sp))
            }
        }
    }
    if (playlistPicker && selection.active && count > 0) BrinkAddToPlaylistSheet(state.playlists, selection.ids.size, hasSelection,
        onDismiss = { playlistPicker = false }) { id -> model.bulkAddToPlaylist(selection.ids.toList(), id) }
    if (removeConfirmation) BrinkAlertDialog(onDismissRequest = { removeConfirmation = false },
        title = { Text(stringResource(R.string.brink_ui_remove_selected_downloads_b2c997)) },
        text = { Text(stringResource(R.string.brink_label_remove_offline_copies_for_up_to_selected_episodes_copi, selection.ids.size)) },
        confirmButton = { TextButton(enabled = hasSelection, onClick = { removeConfirmation = false; act(BrinkBulkAction.RemoveDownloads) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_remove_downloads_6ea41d)) } },
        dismissButton = { TextButton(onClick = { removeConfirmation = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
internal fun BrinkAddToPlaylistSheet(playlists: List<Playlist>, episodeCount: Int, enabled: Boolean,
    onDismiss: () -> Unit, add: (String) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    BrinkPlaybackModalSheet(pluralStringResource(R.plurals.brink_ui_add_episodes_to_playlist_28f29c, episodeCount, episodeCount),
        onDismiss, headerIcon = BrinkSymbols.PlaylistAdd, itemSpacing = ListItemDefaults.SegmentedGap) { dismiss ->
        if (playlists.isEmpty()) item {
            Text(stringResource(R.string.brink_ui_create_a_manual_playlist_in_library_first_868dda),
                Modifier.padding(horizontal = BrinkSpacing.space100), style = MaterialTheme.typography.bodyLarge)
        }
        itemsIndexed(playlists, key = { _, playlist -> playlist.id }) { index, playlist ->
            val count = playlist.episodeIds.size
            SegmentedListItem(
                shapes = ListItemDefaults.segmentedShapes(index, playlists.size),
                content = { Text(playlist.name, style = MaterialTheme.typography.titleMedium) },
                supportingContent = { Text(pluralStringResource(R.plurals.brink_queue_episodes, count, count)) },
                leadingContent = { Icon(BrinkSymbols.PlaylistPlay, null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                enabled = enabled, onClick = { feedback(BrinkHaptic.Confirm); add(playlist.id); dismiss() },
            )
        }
    }
}
