package club.cred.brink

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Unarchive
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier

@Composable
internal fun BrinkArchiveEpisodeAction(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    val archived = episode.id in state.archived
    val writable = state.loaded && !state.restoring && !state.loadFailed && !state.bulkWorking && episode.showId != "local-files"
    var confirm by remember(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    TextButton(onClick = {
        feedback(BrinkHaptic.Press)
        if (archived) model.setArchived(listOf(episode.id), false) else confirm = true
    }, enabled = writable, modifier = Modifier.fillMaxWidth()) {
        Icon(if (archived) Icons.Default.Unarchive else Icons.Default.Archive, null)
        Text(if (archived) "Unarchive episode" else "Archive episode")
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Archive episode?") },
        text = { Text("Hide this episode and remove its download and pending Up Next entry. Listening status, likes and bookmarks stay saved. The current episode is kept.") },
        confirmButton = { TextButton(enabled = writable, onClick = { confirm = false; feedback(BrinkHaptic.Confirm); model.setArchived(listOf(episode.id), true) }) { Text("Archive") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}
