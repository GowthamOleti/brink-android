package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.fillMaxWidth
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
    // Keyed on download ids only: the downloads map is replaced every 2s while any transfer runs.
    val downloadable = remember(show.episodes, state.completed, state.archived, state.downloads.keys) {
        BrinkShowDownloadAllPolicy.candidates(show.episodes, state.completed, state.archived, state.downloads.keys)
    }
    BrinkIconActionGroup(listOf(
        BrinkIconAction(Icons.Default.DoneAll, "Mark all as listened", enabled && hasEpisodes) {
            feedback(BrinkHaptic.Press); confirmation = "listened"
        },
        BrinkIconAction(Icons.Default.MoreVert, "More show actions", enabled) {
            feedback(BrinkHaptic.Press); menu = true
        }
    ), Modifier.padding(end = 12.dp)) {
        DropdownMenu(menu, onDismissRequest = { menu = false }) {
            DropdownMenuItem(text = { Text(state.folders.firstOrNull { show.id in it.showIds }?.let { "Folder: ${it.name}" } ?: "Add to folder…") },
                enabled = enabled && show.id in state.followed, leadingIcon = { Icon(Icons.Default.Folder, null) },
                onClick = { menu = false; confirmation = "folder" })
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_download_all_0e1635)) }, enabled = enabled && downloadable.isNotEmpty(),
                leadingIcon = { Icon(Icons.Default.Download, null) }, onClick = { menu = false; confirmation = "download" })
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_archive_all_played_episodes_133e87)) }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(Icons.Default.Archive, null) }, onClick = { menu = false; confirmation = "archive" })
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_unarchive_all_episodes_6c6b92)) }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(Icons.Default.Unarchive, null) }, onClick = {
                    feedback(BrinkHaptic.Confirm); menu = false; model.archiveShow(show.id, false)
                })
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_share_card_61f132)) }, enabled = !state.sharing,
                leadingIcon = { Icon(Icons.Default.Share, null) }, onClick = { menu = false; confirmation = "share-card" })
        }
    }
    if (confirmation == "share-card") {
        BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_share_card_61f132), { confirmation = null }) { dismiss ->
            item { BrinkShareCardEditor(BrinkCardContent(show), state.sharing) { format, caption, style ->
                model.shareShowCard(show, format, caption, style); dismiss()
            } }
        }
        return
    }
    if (confirmation == "folder") {
        var newName by rememberSaveable(show.id) { mutableStateOf("") }
        val current = state.folders.firstOrNull { show.id in it.showIds }
        BrinkPlaybackModalSheet("Folder for ${show.title}", { confirmation = null }) { dismiss ->
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_folders_c4d6bb), stringResource(R.string.brink_ui_a_show_can_be_in_one_folder_c7c72c)) {
                state.folders.forEach { folder ->
                    BrinkSettingsAction(folder.name, if (folder.id == current?.id) "Current folder" else "${folder.showIds.size} shows",
                        if (folder.id == current?.id) Icons.Default.FolderSpecial else Icons.Default.Folder, enabled) {
                        feedback(BrinkHaptic.Confirm); if (folder.id != current?.id) model.saveFolder(folder.id, folder.name, folder.showIds + show.id); dismiss()
                    }
                }
                if (current != null) BrinkSettingsAction("Remove from ${current.name}", "", Icons.Default.FolderOff, enabled) {
                    feedback(BrinkHaptic.Confirm); model.saveFolder(current.id, current.name, current.showIds - show.id); dismiss()
                }
            } }
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_new_folder_cf28f4)) {
                OutlinedTextField(newName, { newName = it.take(60) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.brink_ui_folder_name_14d34e)) }, singleLine = true)
                TextButton(enabled = enabled && newName.isNotBlank(), onClick = {
                    feedback(BrinkHaptic.Confirm); model.saveFolder(null, newName, listOf(show.id)); dismiss()
                }) { Text(stringResource(R.string.brink_ui_create_and_add_1f0cce)) }
            } }
        }
        return
    }
    if (confirmation == "download") {
        BrinkAlertDialog(onDismissRequest = { confirmation = null },
            title = { Text("Download ${downloadable.size} episodes?") },
            text = { Text("Save the newest ${downloadable.size} unplayed episodes of ${show.title} for offline listening" +
                (if (downloadable.size == BrinkShowDownloadAllPolicy.MAX) ", the most Brink downloads at once" else "") +
                ". Downloads follow your mobile-data setting.") },
            confirmButton = { TextButton(enabled = enabled && downloadable.isNotEmpty(), onClick = {
                feedback(BrinkHaptic.Confirm); confirmation = null; model.bulkEpisodes(downloadable, BrinkBulkAction.Download)
            }) { Text(stringResource(R.string.brink_ui_download_d6eafe)) } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
        return
    }
    confirmation?.let { action ->
        val archive = action == "archive"
        BrinkAlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(if (archive) "Archive all played episodes?" else "Mark all episodes as listened?") },
            text = { Text(if (archive)
                "Archive every played episode in ${show.title}’s saved catalogue. Offline copies and pending queue entries are removed. The current episode, likes, bookmarks and listening history are kept."
                else "Mark every episode in ${show.title}’s saved catalogue as listened, including episodes hidden by filters or not yet shown. Downloads, bookmarks and listening history are kept.") },
            confirmButton = { TextButton(enabled = enabled && hasEpisodes, onClick = {
                feedback(BrinkHaptic.Confirm); confirmation = null
                if (archive) model.archiveShow(show.id, true, playedOnly = true) else model.markAllListened(show.id)
            }) { Text(if (archive) "Archive played episodes" else "Mark all as listened") } },
            dismissButton = { TextButton(onClick = { confirmation = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

/** Whole-show download stays within the shared 100-episode bulk bound used on low-memory phones. */
internal object BrinkShowDownloadAllPolicy {
    const val MAX = 100
    fun candidates(episodes: List<Episode>, completed: Set<String>, archived: Set<String>, downloaded: Set<String>): List<String> =
        episodes.asSequence().filter { it.id !in completed && it.id !in archived && it.id !in downloaded && it.audio.startsWith("https://", true) }
            .sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }).map { it.id }.distinct().take(MAX).toList()
}
