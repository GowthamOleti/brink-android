@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

@Composable
internal fun BrinkEpisodePageActions(episode: Episode, state: BrinkState, model: BrinkViewModel,
    shortcuts: List<BrinkIconAction>, detailControls: List<BrinkIconAction>) {
    val archived = episode.id in state.archived
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking && episode.showId != "local-files"
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    val shareUrl = episode.link.ifBlank { episode.audio }
    if (episode.showId == "local-files") {
        BrinkLocalFileActions(episode, state, model, shortcuts, detailControls)
        return
    }
    // The playing episode can't be archived: confirming used to end in "0 episodes updated; 1 skipped".
    // Archive works as in the Inbox and episode rows: at once, with Undo.
    val actions = listOf(
        BrinkIconAction(if (archived) BrinkSymbols.Unarchive else BrinkSymbols.Archive,
            if (archived) "Unarchive episode" else "Archive episode", writable && (archived || state.current?.id != episode.id)) {
            feedback(BrinkHaptic.Confirm)
            if (archived) model.setArchived(listOf(episode.id), false) else model.archiveFromInbox(listOf(episode.id))
        },
        BrinkIconAction(BrinkSymbols.Share, "Share episode", shareUrl.startsWith("https://")) {
            feedback(BrinkHaptic.Press)
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "${episode.title} — ${episode.showTitle}\n$shareUrl")
            }, resources.getString(R.string.brink_ui_share_episode_5a0321)))
        },
    )
    BrinkEpisodeActionToolbar(detailControls, actions + shortcuts, state.current?.id == episode.id && state.playing)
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
        BrinkIconAction(BrinkSymbols.Edit, "Rename file", writable) { feedback(BrinkHaptic.Press); title = episode.title; renaming = true },
        BrinkIconAction(BrinkSymbols.Image, "Change artwork", writable) { feedback(BrinkHaptic.Press); image.launch("image/*") },
        BrinkIconAction(BrinkSymbols.Delete, "Delete file", writable && state.current?.id != episode.id) { feedback(BrinkHaptic.Press); deleting = true },
    )
    BrinkEpisodeActionToolbar(detailControls, actions + shortcuts, state.current?.id == episode.id && state.playing)
    if (renaming) BrinkAlertDialog(onDismissRequest = { renaming = false }, title = { Text(stringResource(R.string.brink_ui_rename_file_e3526a)) },
        text = { OutlinedTextField(title, { title = it.take(200) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_title_7e8cd2)) }) },
        confirmButton = { TextButton(enabled = writable && title.isNotBlank(), onClick = { renaming = false; model.renameFile(episode.id, title) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
        dismissButton = { TextButton(onClick = { renaming = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (deleting) BrinkAlertDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.brink_ui_delete_this_file_ee4e10)) },
        text = { Text(stringResource(R.string.brink_label_remove_and_its_audio_from_this_device_this_can_t_be_un, episode.title)) },
        confirmButton = { TextButton(enabled = writable, onClick = { deleting = false; feedback(BrinkHaptic.Confirm); model.deleteFiles(listOf(episode.id)) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) } },
        dismissButton = { TextButton(onClick = { deleting = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkEpisodeActionToolbar(pinned: List<BrinkIconAction>, shortcuts: List<BrinkIconAction>, playing: Boolean) {
    var menu by remember { mutableStateOf(false) }
    val actions = pinned + BrinkIconAction(BrinkSymbols.MoreHoriz, "More episode actions") { menu = true }
    BrinkIconActionGroup(actions, Modifier.padding(end = BrinkSpacing.space150), primaryPlaying = playing) {
        DropdownMenuPopup(menu, onDismissRequest = { menu = false }) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 1)) {
                shortcuts.forEachIndexed { index, action ->
                    DropdownMenuItem(text = { Text(brinkUiLabel(action.label)) },
                        shape = when (index) {
                            0 -> MenuDefaults.leadingItemShape
                            shortcuts.lastIndex -> MenuDefaults.trailingItemShape
                            else -> MenuDefaults.middleItemShape
                        },
                        leadingIcon = { Icon(action.icon, null) }, enabled = action.enabled,
                        onClick = { menu = false; action.onClick() })
                }
            }
        }
    }
}
