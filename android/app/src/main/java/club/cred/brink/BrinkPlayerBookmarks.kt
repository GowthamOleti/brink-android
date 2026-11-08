@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.bookmarkPlaybackTimeMs
import kotlinx.coroutines.launch

/** Episode-scoped saved moments. Opening the sheet never creates a bookmark by itself. */
@Composable
internal fun BrinkPlayerBookmarkSheet(episode: Episode, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = { scope.launch { sheet.hide(); onDismiss() } }
    val entries = remember(episode.id, state.bookmarks) {
        state.bookmarks.withIndex().filter { it.value.episodeId == episode.id }.sortedBy { it.value.positionMs }
    }
    var editing by remember(episode.id) { mutableStateOf<Bookmark?>(null) }
    var note by rememberSaveable(episode.id) { mutableStateOf("") }
    val writable = state.loaded && !state.restoring && !state.loadFailed
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow, tonalElevation = BrinkElevation.level1) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(.82f).imePadding()
            .padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (editing == null) "Bookmarks" else "Bookmark note", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = dismiss, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Close, "Close bookmarks") }
            }
            val selected = editing
            if (selected != null) {
                Text("Saved at ${timestamp(bookmarkPlaybackTimeMs(selected.positionMs))}", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(value = note, onValueChange = { note = it.take(20_000) },
                    modifier = Modifier.fillMaxWidth().weight(1f), label = { Text("What stood out?") }, enabled = writable)
                ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                    clickableItem(onClick = { feedback(BrinkHaptic.Press); editing = null }, label = "Cancel", weight = 1f)
                    clickableItem(onClick = { feedback(BrinkHaptic.Confirm); model.editBookmark(selected, note); editing = null },
                        label = "Save note", weight = 1f, enabled = writable)
                }
            } else {
                FilledTonalButton(onClick = { feedback(BrinkHaptic.Confirm); model.bookmark() }, shapes = ButtonDefaults.shapes(),
                    enabled = writable && state.current?.id == episode.id, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.BookmarkAdd, null); Spacer(Modifier.width(8.dp)); Text("Add at ${timestamp(state.positionMs)}")
                }
                Text("${entries.size} saved moments", style = MaterialTheme.typography.labelLarge)
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (entries.isEmpty()) item {
                        EmptyCollection("Keep this moment", "Add a bookmark to return to its exact timestamp or save a note.", Icons.Default.BookmarkBorder)
                    }
                    items(entries, key = { "${it.index}:${it.value.positionMs}" }) { entry ->
                        val bookmark = entry.value
                        ListItem(onClick = { feedback(BrinkHaptic.Press); model.play(episode, bookmarkPlaybackTimeMs(bookmark.positionMs)); dismiss() },
                            enabled = state.connected && !state.restoring && !state.loadFailed,
                            content = { Text(timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs))) },
                            supportingContent = { Text(bookmark.note.ifBlank { "Tap to play from here" }, maxLines = 3) },
                            leadingContent = { Icon(Icons.Default.Bookmark, null) },
                            trailingContent = {
                                BrinkIconActionGroup(listOf(
                                    BrinkIconAction(Icons.Default.EditNote, "Edit note at ${timestamp(bookmark.positionMs)}", writable) {
                                        feedback(BrinkHaptic.Press); editing = bookmark; note = bookmark.note
                                    },
                                    BrinkIconAction(Icons.Default.DeleteOutline, "Delete bookmark at ${timestamp(bookmark.positionMs)}", writable) {
                                        feedback(BrinkHaptic.Confirm); model.removeBookmark(bookmark)
                                    }
                                ))
                            }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
                    }
                }
            }
        }
    }
}
