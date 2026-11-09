package club.cred.brink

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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

@Composable
internal fun BrinkEpisodePageActions(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    val archived = episode.id in state.archived
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking && episode.showId != "local-files"
    var confirm by remember(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val shareUrl = episode.link.ifBlank { episode.audio }
    if (episode.showId == "local-files") { BrinkLocalFileActions(episode, state, model); return }
    BrinkIconActionGroup(listOf(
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
        }
    ), Modifier.padding(end = 12.dp))
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Archive episode?") },
        text = { Text("Hide this episode and remove its download and pending Up Next entry. Listening status, likes and bookmarks stay saved. The current episode is kept.") },
        confirmButton = { TextButton(enabled = writable, onClick = { confirm = false; feedback(BrinkHaptic.Confirm); model.setArchived(listOf(episode.id), true) }) { Text("Archive") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

/** Imported files: rename, custom artwork and delete (Pocket Casts file management). */
@Composable
private fun BrinkLocalFileActions(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking
    val feedback = LocalBrinkFeedback.current
    var renaming by remember(episode.id) { mutableStateOf(false) }
    var deleting by remember(episode.id) { mutableStateOf(false) }
    var title by remember(episode.id) { mutableStateOf(episode.title) }
    val image = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) model.setFileArtwork(episode.id, uri)
    }
    BrinkIconActionGroup(listOf(
        BrinkIconAction(Icons.Default.Edit, "Rename file", writable) { feedback(BrinkHaptic.Press); title = episode.title; renaming = true },
        BrinkIconAction(Icons.Default.Image, "Change artwork", writable) { feedback(BrinkHaptic.Press); image.launch("image/*") },
        BrinkIconAction(Icons.Default.Delete, "Delete file", writable && state.current?.id != episode.id) { feedback(BrinkHaptic.Press); deleting = true },
    ), Modifier.padding(end = 12.dp))
    if (renaming) AlertDialog(onDismissRequest = { renaming = false }, title = { Text("Rename file") },
        text = { OutlinedTextField(title, { title = it.take(200) }, singleLine = true, label = { Text("Title") }) },
        confirmButton = { TextButton(enabled = writable && title.isNotBlank(), onClick = { renaming = false; model.renameFile(episode.id, title) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } })
    if (deleting) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete this file?") },
        text = { Text("Remove ${episode.title} and its audio from this device. This can't be undone.") },
        confirmButton = { TextButton(enabled = writable, onClick = { deleting = false; feedback(BrinkHaptic.Confirm); model.deleteFiles(listOf(episode.id)) }) { Text("Delete") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
}
