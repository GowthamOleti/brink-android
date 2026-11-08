package club.cred.brink

import android.content.Intent
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Unarchive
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
