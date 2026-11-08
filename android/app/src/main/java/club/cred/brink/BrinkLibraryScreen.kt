@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.PocketPodcastGrid
import java.util.Locale

@Composable
internal fun BrinkLibraryContent(state: BrinkState, model: BrinkViewModel, collection: (String) -> Unit, show: (String) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    var layout by rememberSaveable { mutableStateOf("Grid") }
    var sort by rememberSaveable { mutableStateOf("Name") }
    var sorting by remember { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var managing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val folder = state.folders.firstOrNull { it.id == selected }
    LaunchedEffect(state.folders, selected) {
        if (selected != null && selected != "__unfiled__" && folder == null) selected = null
    }
    BackHandler(selected != null) { selected = null }
    val followed = remember(state.shows, state.followed, state.folders, selected, sort) {
        val assigned = state.folders.asSequence().flatMap { it.showIds.asSequence() }.toSet()
        val members = folder?.showIds?.toSet()
        state.shows.filter { it.id in state.followed && when {
            selected == "__unfiled__" -> it.id !in assigned
            members != null -> it.id in members
            else -> true
        } }.let { shows ->
            if (sort == "Name") shows.sortedBy { it.title.lowercase(Locale.ROOT) }
            else shows.sortedByDescending { it.episodes.maxOfOrNull(Episode::publishedAt) ?: 0 }
        }
    }
    val header: @Composable () -> Unit = {
        Column(Modifier.padding(top = LocalBrinkPageTopInset.current), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val shortcuts = listOf("Downloads" to Icons.Default.Download, "Liked" to Icons.Default.FavoriteBorder,
                    "Bookmarks" to Icons.Default.BookmarkBorder, "Playlists" to Icons.Default.QueueMusic,
                    "History" to Icons.Default.History, "Files" to Icons.Default.AudioFile)
                items(shortcuts, key = { it.first }) { (name, icon) ->
                    BrinkActionPill(onClick = { collection(name) }, label = { Text(name) },
                        leadingIcon = { Icon(icon, null, Modifier.size(18.dp)) })
                }
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(folder?.name ?: if (selected == "__unfiled__") "Unfiled" else "Your podcasts",
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text("${followed.size} followed shows", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BrinkIconActionGroup(listOf(
                    BrinkIconAction(Icons.Default.CreateNewFolder, "New folder") { editing = "__new__" },
                    BrinkIconAction(if (layout == "Grid") Icons.Default.ViewList else Icons.Default.GridView,
                        if (layout == "Grid") "Show podcasts as list" else "Show podcasts as grid") { layout = if (layout == "Grid") "List" else "Grid" },
                    BrinkIconAction(Icons.Default.Sort, "Sort podcasts: $sort") { sorting = true }
                )) {
                    DropdownMenu(sorting, { sorting = false }) {
                        listOf("Name", "Latest release").forEach { option ->
                            DropdownMenuItem(text = { Text(option) }, onClick = { feedback(BrinkHaptic.Selection); sort = option; sorting = false },
                                trailingIcon = { if (sort == option) Icon(Icons.Default.Check, null) })
                        }
                    }
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { BrinkSelectionChip(selected == null, { selected = null }, label = { Text("All podcasts") }) }
                item { BrinkSelectionChip(selected == "__unfiled__", { selected = "__unfiled__" }, label = { Text("Unfiled") }) }
                items(state.folders, key = { it.id }) { value ->
                    BrinkSelectionChip(selected == value.id, { feedback(BrinkHaptic.Selection); selected = value.id }, label = { Text(value.name) })
                }
            }
            if (folder != null) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                BrinkIconActionGroup(listOf(
                    BrinkIconAction(Icons.Default.Edit, "Edit folder and shows") { editing = folder.id },
                    BrinkIconAction(Icons.Default.MoreVert, "Folder actions") { managing = true }
                )) {
                    DropdownMenu(managing, { managing = false }) {
                        DropdownMenuItem(text = { Text("Move earlier") }, enabled = state.folders.firstOrNull()?.id != folder.id,
                            onClick = { managing = false; model.moveFolder(folder.id, -1) })
                        DropdownMenuItem(text = { Text("Move later") }, enabled = state.folders.lastOrNull()?.id != folder.id,
                            onClick = { managing = false; model.moveFolder(folder.id, 1) })
                        DropdownMenuItem(text = { Text("Delete folder") }, onClick = { managing = false; deleting = true })
                    }
                }
            }
            if (followed.isEmpty()) EmptyCollection(if (folder == null && selected == null) "Your shelf starts here" else "No followed shows here",
                if (folder != null) "Edit this folder to choose its podcasts." else "Follow a podcast from Search or a show page.", Icons.Default.LibraryMusic)
        }
    }
    if (layout == "Grid") PocketPodcastGrid(podcasts = followed, key = { it.id }, header = header,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp)) { podcast ->
        Column(Modifier.clickable(role = Role.Button, onClick = { feedback(BrinkHaptic.Press); show(podcast.id) }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Cover(podcast.artwork, modifier = Modifier.fillMaxWidth().aspectRatio(1f), artworkUrl = podcast.artworkUrl)
            Text(podcast.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        }
    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item { Box(Modifier.padding(horizontal = 16.dp)) { header() } }
        items(followed, key = { it.id }) { ShowRow(it, show) }
    }
    if (editing != null) BrinkFolderEditor(state.folders.firstOrNull { it.id == editing }, state.shows, state.followed,
        onSave = { name, ids -> model.saveFolder(editing.takeUnless { it == "__new__" }, name, ids); editing = null }, onDismiss = { editing = null })
    if (deleting && folder != null) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete ${folder.name}?") },
        text = { Text("Your followed shows, episodes and downloads stay in your library. Smart playlists using this folder must be edited first.") },
        confirmButton = { TextButton(onClick = { model.deleteFolder(folder.id); deleting = false }) { Text("Delete folder") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
}
