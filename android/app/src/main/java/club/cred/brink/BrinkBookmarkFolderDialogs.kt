@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CancellationException

@Composable
internal fun BrinkBookmarkFolderNameDialog(
    folder: BrinkBookmarkFolder?,
    onDismiss: () -> Unit,
    onSave: (String, (Boolean) -> Unit) -> Unit,
) {
    var name by rememberSaveable(folder?.id) { mutableStateOf(folder?.name.orEmpty()) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    BrinkAlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(stringResource(if (folder == null) R.string.brink_ui_new_folder_cf28f4 else R.string.brink_library_edit_folder)) },
        text = {
            OutlinedTextField(name, { failed = false; name = it.take(BrinkBookmarkFolderStore.MAX_NAME) },
                Modifier.fillMaxWidth(), enabled = !saving, singleLine = true, shape = MaterialTheme.shapes.large,
                label = { Text(stringResource(R.string.brink_ui_folder_name_14d34e)) },
                isError = failed,
                supportingText = if (failed) ({ Text(stringResource(R.string.brink_bookmark_folder_save_failed)) }) else null)
        },
        confirmButton = {
            Button(enabled = name.isNotBlank() && !saving, shapes = ButtonDefaults.shapes(), onClick = {
                saving = true
                onSave(name.trim()) { success ->
                    saving = false
                    failed = !success
                    if (success) { feedback(BrinkHaptic.Confirm); onDismiss() }
                }
            }) { Text(stringResource(if (folder == null) R.string.brink_ui_create_475949 else R.string.brink_ui_save_1509f5)) }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
        },
    )
}

@Composable
internal fun BrinkBookmarkFolderPicker(bookmark: Bookmark, folders: List<BrinkBookmarkFolder>, model: BrinkViewModel,
    writable: Boolean, onDismiss: () -> Unit) {
    var current by remember(bookmark) { mutableStateOf<String?>(null) }
    var loaded by remember(bookmark) { mutableStateOf(false) }
    var readingFailed by remember(bookmark) { mutableStateOf(false) }
    var saving by remember(bookmark) { mutableStateOf(false) }
    var failed by remember(bookmark) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    LaunchedEffect(bookmark, retry) {
        readingFailed = false
        try {
            current = model.bookmarkFolder(bookmark)
            loaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            readingFailed = true
        }
    }
    val feedback = LocalBrinkFeedback.current
    BrinkPlaybackModalSheet(stringResource(R.string.brink_bookmark_move_to_folder), onDismiss, centeredTitle = true) { dismiss ->
        if (readingFailed || failed) item(key = "folder-move-error") {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                Text(stringResource(R.string.brink_bookmark_folder_move_failed))
                if (readingFailed) TextButton(onClick = { retry++ }) { Text(stringResource(R.string.brink_ui_retry_942087)) }
            }
        }
        item(key = "no-folder") {
            BookmarkFolderDestination(null, loaded && current == null, writable && loaded && !saving) {
                saving = true
                model.moveBookmarkToFolder(bookmark, null) { success ->
                    saving = false
                    failed = !success
                    if (success) { feedback(BrinkHaptic.Confirm); dismiss() }
                }
            }
        }
        items(folders, key = { "bookmark-folder:${it.id}" }) { folder ->
            BookmarkFolderDestination(folder, loaded && current == folder.id, writable && loaded && !saving) {
                saving = true
                model.moveBookmarkToFolder(bookmark, folder.id) { success ->
                    saving = false
                    failed = !success
                    if (success) { feedback(BrinkHaptic.Confirm); dismiss() }
                }
            }
        }
    }
}

@Composable
private fun BookmarkFolderDestination(folder: BrinkBookmarkFolder?, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    ListItem(
        onClick = onClick,
        selected = selected,
        enabled = enabled,
        content = { Text(folder?.name ?: stringResource(R.string.brink_bookmark_no_folder)) },
        leadingContent = { Icon(if (folder == null) Icons.Default.FolderOff else Icons.Default.Folder, null) },
        trailingContent = if (selected) ({ Icon(Icons.Default.Check, null) }) else null,
    )
}
