@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.*

@Composable
internal fun BrinkBookmarksScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var notesOnly by rememberSaveable { mutableStateOf(false) }
    // Remembered per screen (Pocket Casts keeps separate bookmark sorts for each context).
    val sort = PocketBookmarkSort.valueOf(state.librarySettings.bookmarkSortLibrary.name)
    var sorting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Bookmark?>(null) }
    var note by rememberSaveable { mutableStateOf("") }
    val feedback = LocalBrinkFeedback.current
    // Only bookmarked episodes: a whole-library id map is large and rebuilt on every catalog change.
    val bookmarkIds = remember(state.bookmarks) { state.bookmarks.mapTo(HashSet()) { it.episodeId } }
    val episodes = remember(state.shows, bookmarkIds) {
        val found = HashMap<String, Episode>(bookmarkIds.size)
        for (show in state.shows) for (episode in show.episodes) if (episode.id in bookmarkIds) found[episode.id] = episode
        found
    }
    val entries = remember(state.bookmarks, episodes, query, notesOnly, sort) {
        bookmarkEntries(state.bookmarks, episodes, query, notesOnly, sort)
    }
    // A bookmark's Play always seeks to its saved point, even when that episode is already playing.
    // Keep the shared row's generic Pause shortcut from intercepting this distinct action.
    val bookmarkPlaybackState = remember(state) { state.copy(playing = false) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + 32.dp)) {
        item {
            OutlinedTextField(value = query, onValueChange = { query = it }, singleLine = true,
                placeholder = { Text("Search notes or episodes") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = { if (query.isNotEmpty()) IconButton(onClick = { feedback(BrinkHaptic.Press); query = "" }) { Icon(Icons.Default.Close, "Clear bookmark search") } },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp))
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                LazyRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { FilterChip(selected = !notesOnly, onClick = { feedback(BrinkHaptic.Selection); notesOnly = false }, shapes = FilterChipDefaults.shapes(), label = { Text("All · ${state.bookmarks.size}") }) }
                    item { FilterChip(selected = notesOnly, onClick = { feedback(BrinkHaptic.Selection); notesOnly = true }, shapes = FilterChipDefaults.shapes(), label = { Text("With notes") }) }
                }
                Box {
                    ActionIcon(Icons.Default.Sort, "Sort bookmarks: ${sort.label}") { sorting = true }
                    DropdownMenu(expanded = sorting, onDismissRequest = { sorting = false }) {
                        PocketBookmarkSort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { feedback(BrinkHaptic.Selection); sorting = false
                                model.updateLibrarySettings { it.copy(bookmarkSortLibrary = BrinkBookmarkSort.valueOf(option.name)) } },
                                trailingIcon = { if (sort == option) Icon(Icons.Default.Check, null) })
                        }
                    }
                }
            }
        }
        item { Text("${entries.size} saved moments · ${sort.label}", Modifier.padding(horizontal = 24.dp, vertical = 16.dp), style = MaterialTheme.typography.labelLarge) }
        items(entries, key = { it.key }) { entry ->
            val bookmark = entry.bookmark
            val episode = entry.episode
            Column(Modifier.padding(bottom = 24.dp)) {
                if (episode != null) EpisodeRow(episode, bookmarkPlaybackState,
                    { model.play(episode, bookmarkPlaybackTimeMs(bookmark.positionMs)) }, { show(episode.showId) },
                    { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model)
                else ListItem(content = { Text("Saved moment") }, supportingContent = { Text("Episode unavailable in this library. Your timestamp and note are kept.") },
                    leadingContent = { Icon(Icons.Default.Bookmark, null) })
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Saved at ${timestamp(bookmarkPlaybackTimeMs(bookmark.positionMs))}", style = MaterialTheme.typography.labelLarge)
                        if (bookmark.note.isNotBlank()) Text(bookmark.note, style = MaterialTheme.typography.bodyMedium)
                        if (bookmark.excerpt.isNotBlank()) Text("“${bookmark.excerpt}”", style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 4)
                    }
                    BrinkIconActionGroup(listOf(
                        BrinkIconAction(Icons.Default.EditNote, "Edit bookmark note") { feedback(BrinkHaptic.Press); editing = bookmark; note = bookmark.note },
                        BrinkIconAction(Icons.Default.DeleteOutline, "Delete bookmark at ${timestamp(bookmark.positionMs)}") { feedback(BrinkHaptic.Confirm); model.removeBookmark(bookmark) }))
                }
            }
        }
        if (entries.isEmpty()) item {
            EmptyCollection(if (state.bookmarks.isEmpty()) "Keep the good bits" else "No matching bookmarks",
                if (state.bookmarks.isEmpty()) "Save a moment from the player to return to its exact timestamp." else "Try another episode, note, or filter.", Icons.Default.BookmarkBorder)
        }
    }
    editing?.let { bookmark ->
        AlertDialog(onDismissRequest = { editing = null }, title = { Text("Bookmark note") },
            text = { OutlinedTextField(value = note, onValueChange = { note = it.take(2000) }, label = { Text("What stood out?") }) },
            confirmButton = { TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.editBookmark(bookmark, note); editing = null }) { Text("Save") } },
            dismissButton = { TextButton(onClick = { feedback(BrinkHaptic.Press); editing = null }) { Text("Cancel") } })
    }
}
