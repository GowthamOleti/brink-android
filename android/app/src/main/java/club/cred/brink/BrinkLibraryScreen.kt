@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.PocketPodcastGrid
import java.util.Locale

@Composable
internal fun BrinkLibraryContent(state: BrinkState, model: BrinkViewModel, collection: (String) -> Unit, show: (String) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val settings = state.librarySettings
    var sorting by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf(false) }
    var arranging by rememberSaveable { mutableStateOf(false) }
    var suggesting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var managing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    val folder = state.folders.firstOrNull { it.id == selected }
    LaunchedEffect(state.folders, selected) {
        if (selected != null && selected != "__unfiled__" && folder == null) selected = null
    }
    BackHandler(selected != null) { selected = null }
    val sort = folder?.let { settings.folderSorts[it.id] } ?: settings.sort
    val lastPlayed = remember(state.history) { state.history.associate { it.episodeId to it.lastPlayedAt } }
    val facts = remember(state.shows, state.completed, state.archived, lastPlayed) {
        state.shows.associate { it.id to BrinkLibraryPolicy.facts(it, state.completed, state.archived, lastPlayed) }
    }
    val followedAll = remember(state.shows, state.followed) { state.shows.filter { it.id in state.followed && it.id != "local-files" } }
    val followed = remember(followedAll, state.folders, selected, sort, settings, facts) {
        val assigned = state.folders.asSequence().flatMap { it.showIds.asSequence() }.toSet()
        val members = folder?.showIds?.toSet()
        BrinkLibraryPolicy.sort(followedAll.filter { when {
            selected == "__unfiled__" -> it.id !in assigned
            members != null -> it.id in members
            else -> true
        } }, sort, settings) { facts[it.id] ?: BrinkLibraryShowFacts(0, 0, 0, false) }
    }
    val suggestions = remember(followedAll, state.followed, state.folders) { BrinkLibraryPolicy.suggestedFolders(followedAll, state.followed, state.folders) }
    fun badgeFor(show: Show): String? = facts[show.id]?.let { BrinkLibraryPolicy.badge(settings.badge, it) }
    val header: @Composable () -> Unit = {
        Column(Modifier.padding(top = LocalBrinkPageTopInset.current), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            BrinkLibraryShortcutGrid(state) { name -> feedback(BrinkHaptic.Press); collection(name) }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val shortcuts = listOf("History" to Icons.Default.History, "Files" to Icons.Default.AudioFile)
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
                    BrinkIconAction(when (settings.layout) { BrinkLibraryLayout.List -> Icons.Default.ViewList; else -> Icons.Default.GridView },
                        "Layout and badges: ${settings.layout.label}") { viewing = true },
                    BrinkIconAction(Icons.Default.Sort, "Sort podcasts: ${sort.label}") { sorting = true }
                )) {
                    DropdownMenu(viewing, { viewing = false }) {
                        Text("Layout", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
                        BrinkLibraryLayout.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { feedback(BrinkHaptic.Selection); viewing = false; model.updateLibrarySettings { it.copy(layout = option) } },
                                trailingIcon = { if (settings.layout == option) Icon(Icons.Default.Check, null) })
                        }
                        HorizontalDivider()
                        Text("Badges", Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
                        BrinkLibraryBadge.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = { feedback(BrinkHaptic.Selection); viewing = false; model.updateLibrarySettings { it.copy(badge = option) } },
                                trailingIcon = { if (settings.badge == option) Icon(Icons.Default.Check, null) })
                        }
                    }
                    DropdownMenu(sorting, { sorting = false }) {
                        if (folder != null) DropdownMenuItem(text = { Text("Use library order") }, onClick = { feedback(BrinkHaptic.Selection); sorting = false
                            model.updateLibrarySettings { it.copy(folderSorts = it.folderSorts - folder.id) } },
                            trailingIcon = { if (folder.id !in settings.folderSorts) Icon(Icons.Default.Check, null) })
                        BrinkLibrarySort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(option.label) }, onClick = {
                                feedback(BrinkHaptic.Selection); sorting = false
                                model.updateLibrarySettings { if (folder != null) it.copy(folderSorts = it.folderSorts + (folder.id to option)) else it.copy(sort = option) }
                                if (option == BrinkLibrarySort.Custom) arranging = true
                            }, trailingIcon = { if (sort == option && (folder == null || folder.id in settings.folderSorts)) Icon(Icons.Default.Check, null) })
                        }
                        if (sort == BrinkLibrarySort.Custom) DropdownMenuItem(text = { Text("Arrange custom order…") }, onClick = { sorting = false; arranging = true })
                    }
                }
            }
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item { BrinkSelectionChip(selected == null, { selected = null }, label = { Text("All podcasts") }) }
                item { BrinkSelectionChip(selected == "__unfiled__", { selected = "__unfiled__" }, label = { Text("Unfiled") }) }
                if (suggestions.isNotEmpty()) item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); suggesting = true },
                    label = { Text("Suggested folders") }, leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)) }) }
                items(state.folders, key = { it.id }) { value ->
                    val colorIndex = settings.folderColors[value.id]
                    BrinkSelectionChip(selected == value.id, { feedback(BrinkHaptic.Selection); selected = value.id }, label = { Text(value.name) },
                        leadingIcon = colorIndex?.let { index -> { Box(Modifier.size(12.dp).background(androidx.compose.ui.graphics.Color(BrinkFolderColors.palette[index]), androidx.compose.foundation.shape.CircleShape)) } })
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
    if (settings.layout != BrinkLibraryLayout.List) PocketPodcastGrid(podcasts = followed, key = { it.id }, header = header,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp),
        minCellSize = if (settings.layout == BrinkLibraryLayout.LargeGrid) 140.dp else 96.dp) { podcast ->
        Column(Modifier.clickable(role = Role.Button, onClick = { feedback(BrinkHaptic.Press); show(podcast.id) }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box {
                Cover(podcast.artwork, modifier = Modifier.fillMaxWidth().aspectRatio(1f), artworkUrl = podcast.artworkUrl)
                BrinkLibraryBadgeView(badgeFor(podcast), Modifier.align(Alignment.TopEnd).padding(6.dp))
            }
            Text(podcast.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
        }
    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item { Box(Modifier.padding(horizontal = 16.dp)) { header() } }
        items(followed, key = { it.id }) { podcast -> Box {
            ShowRow(podcast, show)
            BrinkLibraryBadgeView(badgeFor(podcast), Modifier.align(Alignment.CenterEnd).padding(end = 24.dp))
        } }
    }
    if (arranging) {
    // The sheet body is a list builder that reruns on every recomposition; sort and index once.
    val order = remember(settings, followedAll) { BrinkLibraryPolicy.customOrder(settings, followedAll.sortedBy { it.title.lowercase(Locale.ROOT) }.map { it.id }) }
    val titles = remember(followedAll) { followedAll.associate { it.id to it.title } }
    val positions = remember(order) { HashMap<String, Int>(order.size).apply { order.forEachIndexed { index, id -> put(id, index) } } }
    BrinkPlaybackModalSheet("Custom order", { arranging = false }) { _ ->
        item { Text("Move shows up or down. New shows join the end.", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp)) }
        items(order, key = { it }) { id ->
            val index = positions[id] ?: -1
            ListItem(headlineContent = { Text(titles[id].orEmpty(), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = { Row {
                    IconButton(onClick = { model.updateLibrarySettings { it.copy(customOrder = BrinkOrderedChoices.move(order, id, -order.size)) } }, enabled = index > 0) {
                        Icon(Icons.Default.VerticalAlignTop, "Move ${titles[id]} to the top") }
                    IconButton(onClick = { model.updateLibrarySettings { it.copy(customOrder = BrinkOrderedChoices.move(order, id, -1)) } }, enabled = index > 0) {
                        Icon(Icons.Default.KeyboardArrowUp, "Move ${titles[id]} up") }
                    IconButton(onClick = { model.updateLibrarySettings { it.copy(customOrder = BrinkOrderedChoices.move(order, id, 1)) } }, enabled = index < order.lastIndex) {
                        Icon(Icons.Default.KeyboardArrowDown, "Move ${titles[id]} down") }
                } }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
    }
    }
    if (suggesting) BrinkPlaybackModalSheet("Suggested folders", { suggesting = false }) { dismiss ->
        val titles = followedAll.associate { it.id to it.title }
        item { Text("Group unfiled shows that share a category. Nothing changes until you create a folder.",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp)) }
        items(suggestions, key = { it.first }) { (name, ids) ->
            ListItem(headlineContent = { Text(name) },
                supportingContent = { Text(ids.mapNotNull(titles::get).joinToString(", "), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = { TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.saveFolder(null, name, ids) }) { Text("Create") } },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
        item { TextButton(onClick = { feedback(BrinkHaptic.Confirm); suggestions.forEach { (name, ids) -> model.saveFolder(null, name, ids) }; dismiss() }) {
            Text("Create all ${suggestions.size}") } }
    }
    if (editing != null) BrinkFolderEditor(state.folders.firstOrNull { it.id == editing }, state.shows, state.followed,
        color = editing?.let { settings.folderColors[it] }, onColor = editing?.takeIf { it != "__new__" }?.let { id -> { index: Int? ->
            model.updateLibrarySettings { it.copy(folderColors = if (index == null) it.folderColors - id else it.folderColors + (id to index)) } } },
        onSave = { name, ids -> model.saveFolder(editing.takeUnless { it == "__new__" }, name, ids); editing = null }, onDismiss = { editing = null })
    if (deleting && folder != null) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete ${folder.name}?") },
        text = { Text("Your followed shows, episodes and downloads stay in your library. Smart playlists using this folder must be edited first.") },
        confirmButton = { TextButton(onClick = { model.deleteFolder(folder.id); deleting = false }) { Text("Delete folder") } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
}

/** Monochrome badge: ink on paper, never a coloured alert dot. */
@Composable
internal fun BrinkLibraryBadgeView(text: String?, modifier: Modifier = Modifier) {
    if (text == null) return
    Badge(modifier, containerColor = MaterialTheme.colorScheme.onSurface, contentColor = MaterialTheme.colorScheme.surface) {
        if (text.isNotEmpty()) Text(text, modifier = Modifier.semantics { contentDescription = "$text unplayed episodes" })
    }
}

private data class BrinkLibraryShortcut(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val polygon: androidx.graphics.shapes.RoundedPolygon, val count: Int, val noun: String)

/**
 * Downloads, Playlists, Liked and Bookmarks as a connected 2×2 grid: large outer corners, tight joined
 * corners, and each destination in its own library shape and pastel with black/white ink; counts are cheap set sizes.
 */
@Composable
private fun BrinkLibraryShortcutGrid(state: BrinkState, open: (String) -> Unit) {
    val downloaded = remember(state.downloads) { state.downloads.values.count { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL } }
    val tiles = listOf(
        BrinkLibraryShortcut("Downloads", Icons.Default.Download, MaterialShapes.Cookie4Sided, downloaded, "episode"),
        BrinkLibraryShortcut("Playlists", Icons.Default.QueueMusic, MaterialShapes.Clover4Leaf, state.playlists.size + state.smartPlaylists.size, "playlist"),
        BrinkLibraryShortcut("Liked", Icons.Default.FavoriteBorder, MaterialShapes.Heart, state.liked.size, "episode"),
        BrinkLibraryShortcut("Bookmarks", Icons.Default.BookmarkBorder, MaterialShapes.Cookie9Sided, state.bookmarks.size, "bookmark"))
    val outer = 28.dp; val inner = 8.dp
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        tiles.chunked(2).forEachIndexed { row, pair ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                pair.forEachIndexed { column, tile ->
                    val top = if (row == 0) outer else inner; val bottom = if (row == 1) outer else inner
                    val shape = androidx.compose.foundation.shape.RoundedCornerShape(
                        topStart = if (column == 0) top else inner, topEnd = if (column == 1) top else inner,
                        bottomStart = if (column == 0) bottom else inner, bottomEnd = if (column == 1) bottom else inner)
                    Surface(onClick = { open(tile.name) }, shape = shape, color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 76.dp)) {
                        Row(Modifier.padding(horizontal = 14.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            val (badge, ink) = brinkPastelPair(row * 2 + column)
                            BrinkShapedIcon(tile.icon, tile.polygon, badge, ink, size = 44.dp)
                            Column(Modifier.weight(1f)) {
                                Text(tile.name, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(if (tile.count == 0) "None yet" else "${tile.count} ${tile.noun}${if (tile.count == 1) "" else "s"}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                            }
                        }
                    }
                }
            }
        }
    }
}
