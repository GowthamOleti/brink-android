package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

@Composable
internal fun BrinkEpisodePageActions(episode: Episode, state: BrinkState, model: BrinkViewModel,
    shortcuts: List<BrinkIconAction> = emptyList(), detailControls: List<BrinkIconAction>? = null) {
    val archived = episode.id in state.archived
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking && episode.showId != "local-files"
    var confirm by remember(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val shareUrl = episode.link.ifBlank { episode.audio }
    if (episode.showId == "local-files") {
        BrinkLocalFileActions(episode, state, model, shortcuts, detailControls)
        return
    }
    val actions = listOf(
        BrinkIconAction(if (archived) Icons.Default.Unarchive else Icons.Default.Archive,
            if (archived) "Unarchive episode" else "Archive episode", writable) {
            feedback(BrinkHaptic.Press)
            if (archived) model.setArchived(listOf(episode.id), false) else confirm = true
        },
        BrinkIconAction(Icons.Default.Share, "Share episode", shareUrl.startsWith("https://")) {
            feedback(BrinkHaptic.Press)
            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, "${episode.title} — ${episode.showTitle}\n$shareUrl")
            }, "Share episode"))
        },
    )
    BrinkEpisodeActionToolbar(detailControls ?: actions, if (detailControls == null) shortcuts else actions + shortcuts)
    if (confirm) BrinkAlertDialog(onDismissRequest = { confirm = false }, title = { Text(stringResource(R.string.brink_ui_archive_episode_c9b729)) },
        text = { Text(stringResource(R.string.brink_ui_hide_this_episode_and_remove_its_download_and_pend_eb1d1d)) },
        confirmButton = { TextButton(enabled = writable, onClick = { confirm = false; feedback(BrinkHaptic.Confirm); model.setArchived(listOf(episode.id), true) }) { Text(stringResource(R.string.brink_ui_archive_66f480)) } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

/** Imported files: rename, custom artwork and delete (Pocket Casts file management). */
@Composable
private fun BrinkLocalFileActions(episode: Episode, state: BrinkState, model: BrinkViewModel,
    shortcuts: List<BrinkIconAction>, detailControls: List<BrinkIconAction>?) {
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking
    val feedback = LocalBrinkFeedback.current
    var renaming by remember(episode.id) { mutableStateOf(false) }
    var deleting by remember(episode.id) { mutableStateOf(false) }
    var title by remember(episode.id) { mutableStateOf(episode.title) }
    val image = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) model.setFileArtwork(episode.id, uri)
    }
    val actions = listOf(
        BrinkIconAction(Icons.Default.Edit, "Rename file", writable) { feedback(BrinkHaptic.Press); title = episode.title; renaming = true },
        BrinkIconAction(Icons.Default.Image, "Change artwork", writable) { feedback(BrinkHaptic.Press); image.launch("image/*") },
        BrinkIconAction(Icons.Default.Delete, "Delete file", writable && state.current?.id != episode.id) { feedback(BrinkHaptic.Press); deleting = true },
    )
    BrinkEpisodeActionToolbar(detailControls ?: actions, if (detailControls == null) shortcuts else actions + shortcuts)
    if (renaming) BrinkAlertDialog(onDismissRequest = { renaming = false }, title = { Text(stringResource(R.string.brink_ui_rename_file_e3526a)) },
        text = { OutlinedTextField(title, { title = it.take(200) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_title_7e8cd2)) }) },
        confirmButton = { TextButton(enabled = writable && title.isNotBlank(), onClick = { renaming = false; model.renameFile(episode.id, title) }) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
        dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (deleting) BrinkAlertDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.brink_ui_delete_this_file_ee4e10)) },
        text = { Text("Remove ${episode.title} and its audio from this device. This can't be undone.") },
        confirmButton = { TextButton(enabled = writable, onClick = { deleting = false; feedback(BrinkHaptic.Confirm); model.deleteFiles(listOf(episode.id)) }) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkEpisodeActionToolbar(pinned: List<BrinkIconAction>, shortcuts: List<BrinkIconAction>) {
    var menu by remember { mutableStateOf(false) }
    val actions = if (shortcuts.isEmpty()) pinned else pinned + BrinkIconAction(Icons.Default.MoreHoriz, "More episode actions") { menu = true }
    BrinkIconActionGroup(actions, Modifier.padding(end = 12.dp)) {
        if (shortcuts.isNotEmpty()) DropdownMenu(menu, onDismissRequest = { menu = false }) {
            shortcuts.forEach { action ->
                DropdownMenuItem(text = { Text(brinkUiLabel(action.label)) },
                    leadingIcon = { Icon(action.icon, null) }, enabled = action.enabled,
                    onClick = { menu = false; action.onClick() })
            }
        }
    }
}
