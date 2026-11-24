@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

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

/** Episode-scoped saved moments. Opening the sheet never creates a bookmark by itself. */
@Composable
internal fun BrinkPlayerBookmarkSheet(episode: Episode, state: BrinkState, model: BrinkViewModel,
    playerContext: Boolean = true, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val sort = if (playerContext) state.librarySettings.bookmarkSortPlayer else state.librarySettings.bookmarkSortEpisode
    var sorting by remember { mutableStateOf(false) }
    val entries = remember(episode.id, state.bookmarks, sort) {
        state.bookmarks.withIndex().filter { it.value.episodeId == episode.id }.let { rows -> when (sort) {
            BrinkBookmarkSort.Timestamp -> rows.sortedBy { it.value.positionMs }
            BrinkBookmarkSort.Newest -> rows.sortedByDescending { it.index }
            BrinkBookmarkSort.Oldest -> rows.sortedBy { it.index }
        } }
    }
    var excerpt by rememberSaveable(episode.id) { mutableStateOf("") }
    var editing by remember(episode.id) { mutableStateOf<Bookmark?>(null) }
    var note by rememberSaveable(episode.id) { mutableStateOf("") }
    val writable = state.loaded && !state.restoring && !state.loadFailed
    BrinkSheet(onDismiss) { dismiss ->
        Column(Modifier.fillMaxWidth().fillMaxHeight(.82f).imePadding()
            .padding(horizontal = 24.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(if (editing == null) "Bookmarks" else "Bookmark note", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                IconButton(onClick = dismiss, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Close, stringResource(R.string.brink_ui_close_bookmarks_da0800)) }
            }
            val selected = editing
            if (selected != null) {
                Text("Saved at ${timestamp(bookmarkPlaybackTimeMs(selected.positionMs))}", style = MaterialTheme.typography.labelLarge)
                OutlinedTextField(value = note, onValueChange = { note = it.take(20_000) },
                    modifier = Modifier.fillMaxWidth().weight(1f), label = { Text(stringResource(R.string.brink_ui_what_stood_out_5803f2)) }, enabled = writable)
                OutlinedTextField(value = excerpt, onValueChange = { excerpt = it.take(2_000) },
                    modifier = Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.brink_ui_transcript_excerpt_2eeff6)) }, enabled = writable, maxLines = 4)
                ButtonGroup(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
                    clickableItem(onClick = { feedback(BrinkHaptic.Press); editing = null }, label = "Cancel", weight = 1f)
                    clickableItem(onClick = { feedback(BrinkHaptic.Confirm); model.editBookmark(selected, note, excerpt); editing = null },
                        label = "Save note", weight = 1f, enabled = writable)
                }
            } else {
                FilledTonalButton(onClick = { feedback(BrinkHaptic.Confirm); model.bookmark() }, shapes = ButtonDefaults.shapes(),
                    enabled = writable && state.current?.id == episode.id, modifier = Modifier.fillMaxWidth()) {
                    Icon(Icons.Default.BookmarkAdd, null); Spacer(Modifier.width(8.dp)); Text("Add at ${timestamp(LocalBrinkPlaybackPosition.current.value)}")
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${entries.size} saved moments", style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                    Box {
                        TextButton(onClick = { sorting = true }) { Text(brinkUiLabel(sort.label)) }
                        DropdownMenu(sorting, { sorting = false }) { BrinkBookmarkSort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(brinkUiLabel(option.label)) }, onClick = { sorting = false; model.updateLibrarySettings {
                                if (playerContext) it.copy(bookmarkSortPlayer = option) else it.copy(bookmarkSortEpisode = option) } },
                                trailingIcon = { if (option == sort) Icon(Icons.Default.Check, null) })
                        } }
                    }
                }
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (entries.isEmpty()) item {
                        EmptyCollection(stringResource(R.string.brink_ui_keep_this_moment_648c95), stringResource(R.string.brink_ui_add_a_bookmark_to_return_to_its_exact_timestamp_or_888ca0), Icons.Default.BookmarkBorder)
                    }
                    items(entries, key = { "${it.index}:${it.value.positionMs}" }) { entry ->
                        val bookmark = entry.value
                        ListItem(onClick = { feedback(BrinkHaptic.Press); model.play(episode, bookmarkPlaybackTimeMs(bookmark.positionMs)); dismiss() },
                            enabled = state.connected && !state.restoring && !state.loadFailed,
                            content = { Text(timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs))) },
                            supportingContent = { Text(bookmark.note.ifBlank { bookmark.excerpt.takeIf { it.isNotBlank() }?.let { "“$it”" } ?: "Tap to play from here" }, maxLines = 3) },
                            leadingContent = { Icon(Icons.Default.Bookmark, null) },
                            trailingContent = {
                                BrinkIconActionGroup(listOf(
                                    BrinkIconAction(Icons.Default.Share, "Share bookmark at ${timestamp(bookmark.positionMs)}", writable && BrinkBookmarkSharing.canShare(episode)) {
                                        feedback(BrinkHaptic.Press); model.shareBookmark(episode, bookmark)
                                    },
                                    BrinkIconAction(Icons.Default.EditNote, "Edit note at ${timestamp(bookmark.positionMs)}", writable) {
                                        feedback(BrinkHaptic.Press); editing = bookmark; note = bookmark.note; excerpt = bookmark.excerpt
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
