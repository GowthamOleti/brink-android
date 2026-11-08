package club.cred.brink

import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Show-wide actions live beside the page title, separate from per-episode selection. */
@Composable
internal fun BrinkShowPageActions(show: Show, state: BrinkState, model: BrinkViewModel) {
    var menu by remember(show.id) { mutableStateOf(false) }
    var confirmation by rememberSaveable(show.id) { mutableStateOf<String?>(null) }
    val feedback = LocalBrinkFeedback.current
    val enabled = state.loaded && !state.bulkWorking && !state.restoring && !state.loadFailed
    val hasEpisodes = show.episodes.isNotEmpty()
    BrinkIconActionGroup(listOf(
        BrinkIconAction(Icons.Default.DoneAll, "Mark all as listened", enabled && hasEpisodes) {
            feedback(BrinkHaptic.Press); confirmation = "listened"
        },
        BrinkIconAction(Icons.Default.MoreVert, "More show actions", enabled) {
            feedback(BrinkHaptic.Press); menu = true
        }
    ), Modifier.padding(end = 12.dp)) {
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text("Archive all played episodes…") }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(Icons.Default.Archive, null) }, onClick = { menu = false; confirmation = "archive" })
            DropdownMenuItem(text = { Text("Unarchive all episodes") }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(Icons.Default.Unarchive, null) }, onClick = {
                    feedback(BrinkHaptic.Confirm); menu = false; model.archiveShow(show.id, false)
                })
        }
    }
    confirmation?.let { action ->
        val archive = action == "archive"
        AlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(if (archive) "Archive all played episodes?" else "Mark all episodes as listened?") },
            text = { Text(if (archive)
                "Archive every played episode in ${show.title}’s saved catalogue. Offline copies and pending queue entries are removed. The current episode, likes, bookmarks and listening history are kept."
                else "Mark every episode in ${show.title}’s saved catalogue as listened, including episodes hidden by filters or not yet shown. Downloads, bookmarks and listening history are kept.") },
            confirmButton = { TextButton(enabled = enabled && hasEpisodes, onClick = {
                feedback(BrinkHaptic.Confirm); confirmation = null
                if (archive) model.archiveShow(show.id, true, playedOnly = true) else model.markAllListened(show.id)
            }) { Text(if (archive) "Archive played episodes" else "Mark all as listened") } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text("Cancel") } })
    }
}
