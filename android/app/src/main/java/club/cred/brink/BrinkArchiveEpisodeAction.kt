@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

@Composable
private fun playlistAction(id: String, state: BrinkState, model: BrinkViewModel): BrinkIconAction {
    val member = state.playlists.any { id in it.episodeIds }
    val feedback = LocalBrinkFeedback.current
    return BrinkIconAction(if (member) BrinkSymbols.PlaylistAddCheck else BrinkSymbols.PlaylistAdd,
        stringResource(if (member) R.string.brink_p12_manage_playlists else R.string.brink_ui_add_to_playlist_5d0200),
        state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking) {
        feedback(BrinkHaptic.Press)
        model.requestPlaylist(id)
    }
}

@Composable
internal fun brinkPlaylistMenuEntry(id: String, state: BrinkState, model: BrinkViewModel, close: () -> Unit): BrinkMenuEntry {
    val action = playlistAction(id, state, model)
    return BrinkMenuEntry(action.label, action.enabled, icon = action.icon) {
        close()
        action.onClick()
    }
}

@Composable
internal fun BrinkEpisodePageActions(episode: Episode, state: BrinkState, model: BrinkViewModel,
    shortcuts: List<BrinkIconAction>, detailControls: List<BrinkIconAction>) {
    val archived = episode.id in state.archived
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking && episode.showId != "local-files"
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    if (episode.showId == "local-files") {
        BrinkLocalFileActions(episode, state, model, shortcuts, detailControls)
        return
    }
    val current = state.current?.id == episode.id
    val liked = episode.id in state.liked
    val played = episode.id in state.completed
    val queueIndex = state.queue.indexOf(episode.id)
    // iPhone's More order: Share, Watch video, Like, Archive, Playlists, the Up Next set, Mark played.
    // The playing episode can't be archived: confirming used to end in "0 episodes updated; 1 skipped".
    // Archive works as in the Inbox and episode rows: at once, with Undo.
    val actions = buildList {
        add(BrinkIconAction(BrinkSymbols.Share, stringResource(R.string.brink_ui_share_episode_5a0321)) {
            feedback(BrinkHaptic.Press)
            model.shareEpisode(episode, null)
        })
        if (BrinkYouTubeFeedUrl.isWatch(episode)) add(BrinkIconAction(BrinkSymbols.OpenInNew, stringResource(R.string.brink_youtube_open)) {
            feedback(BrinkHaptic.Press); openBrinkLink(context, episode.link.takeIf { BrinkYouTubeFeedUrl.isWatchUrl(it) } ?: episode.audio)
        })
        add(BrinkIconAction(if (liked) BrinkSymbols.Favorite else BrinkSymbols.FavoriteBorder,
            if (liked) stringResource(R.string.brink_ui_unlike_e4fc40) else "Like", writable) {
            feedback(BrinkHaptic.Confirm); model.like(episode.id)
        })
        add(BrinkIconAction(if (archived) BrinkSymbols.Unarchive else BrinkSymbols.Archive,
            if (archived) "Unarchive episode" else "Archive episode", writable && (archived || !current)) {
            feedback(BrinkHaptic.Confirm)
            if (archived) model.setArchived(listOf(episode.id), false) else model.archiveFromInbox(listOf(episode.id))
        })
        add(playlistAction(episode.id, state, model))
        // A queued episode moves within Up Next or leaves it; the playing one cannot be queued behind itself.
        if (queueIndex >= 0) {
            if (queueIndex > 0) add(BrinkIconAction(BrinkSymbols.VerticalAlignTop, "Move to top", writable) {
                feedback(BrinkHaptic.Confirm); model.moveQueuedTo(episode.id, 0)
            })
            if (queueIndex < state.queue.lastIndex) add(BrinkIconAction(BrinkSymbols.VerticalAlignBottom, "Move to bottom", writable) {
                feedback(BrinkHaptic.Confirm); model.moveQueuedTo(episode.id, state.queue.lastIndex)
            })
            add(BrinkIconAction(BrinkSymbols.RemoveCircleOutline, "Remove from Up Next", writable) {
                feedback(BrinkHaptic.Confirm); model.removeQueued(episode.id)
            })
        } else if (!current) {
            add(BrinkIconAction(BrinkSymbols.PlaylistPlay, "Play next", state.connected && writable) {
                feedback(BrinkHaptic.Confirm); model.enqueue(episode, next = true)
            })
            add(BrinkIconAction(BrinkSymbols.PlaylistAdd, "Play last", state.connected && writable) {
                feedback(BrinkHaptic.Confirm); model.enqueue(episode, next = false)
            })
        }
        add(BrinkIconAction(if (played) BrinkSymbols.RemoveDone else BrinkSymbols.DoneAll,
            if (played) "Mark unplayed" else "Mark played", writable) {
            feedback(BrinkHaptic.Confirm); model.markCompleted(episode.id)
        })
    }
    BrinkEpisodeActionToolbar(episode, detailControls, actions + shortcuts, state.current?.id == episode.id && state.playing)
}

/** Imported files: rename, custom artwork and delete (Pocket Casts file management). */
@Composable
private fun BrinkLocalFileActions(episode: Episode, state: BrinkState, model: BrinkViewModel,
    shortcuts: List<BrinkIconAction>, detailControls: List<BrinkIconAction>) {
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking
    val feedback = LocalBrinkFeedback.current
    var renaming by remember(episode.id) { mutableStateOf(false) }
    var deleting by remember(episode.id) { mutableStateOf(false) }
    var title by remember(episode.id) { mutableStateOf(episode.title) }
    val image = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) model.setFileArtwork(episode.id, uri)
    }
    val actions = listOf(
        playlistAction(episode.id, state, model),
        BrinkIconAction(BrinkSymbols.Edit, "Rename file", writable) { feedback(BrinkHaptic.Press); title = episode.title; renaming = true },
        BrinkIconAction(BrinkSymbols.Image, "Change artwork", writable) { feedback(BrinkHaptic.Press); image.launch("image/*") },
        BrinkIconAction(BrinkSymbols.Delete, "Delete file", writable && state.current?.id != episode.id) { feedback(BrinkHaptic.Press); deleting = true },
    )
    BrinkEpisodeActionToolbar(episode, detailControls, actions + shortcuts, state.current?.id == episode.id && state.playing)
    if (renaming) BrinkAlertDialog(onDismissRequest = { renaming = false }, title = { Text(stringResource(R.string.brink_ui_rename_file_e3526a)) },
        text = { OutlinedTextField(title, { title = it.take(200) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_title_7e8cd2)) }, shape = brinkInputShape()) },
        confirmButton = { TextButton(enabled = writable && title.isNotBlank(), onClick = { renaming = false; model.renameFile(episode.id, title) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
        dismissButton = { TextButton(onClick = { renaming = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (deleting) BrinkAlertDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.brink_ui_delete_this_file_ee4e10)) },
        text = { Text(stringResource(R.string.brink_label_remove_and_its_audio_from_this_device_this_can_t_be_un, episode.title)) },
        confirmButton = { TextButton(enabled = writable, onClick = { deleting = false; feedback(BrinkHaptic.Confirm); model.deleteFiles(listOf(episode.id)) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) } },
        dismissButton = { TextButton(onClick = { deleting = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkEpisodeActionToolbar(episode: Episode, pinned: List<BrinkIconAction>, shortcuts: List<BrinkIconAction>, playing: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val actions = pinned + BrinkIconAction(BrinkSymbols.MoreHoriz, "More episode actions") { menu = true }
    BrinkIconActionGroup(actions, Modifier.padding(end = BrinkSpacing.space150), primaryPlaying = playing) {
        BrinkEpisodePopup(menu, episode, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists), close = { menu = false }) {
            shortcuts.map { action ->
                BrinkMenuEntry(brinkUiLabel(action.label), action.enabled, icon = action.icon) {
                    menu = false
                    action.onClick()
                }
            }
        }
    }
}
