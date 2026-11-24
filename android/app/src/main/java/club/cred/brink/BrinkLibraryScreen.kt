@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cred.brink.thirdparty.PocketPodcastGrid
import java.util.Locale
import kotlinx.coroutines.ensureActive

@Composable
internal fun BrinkLibraryContent(state: BrinkState, model: BrinkViewModel, collection: (String) -> Unit, show: (String) -> Unit,
    discover: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val settings = state.librarySettings
    val smallLibrary = BrinkLibraryPolicy.hasFewFollowedShows(state.followed)
    var sorting by remember { mutableStateOf(false) }
    var viewing by remember { mutableStateOf(false) }
    var arranging by rememberSaveable { mutableStateOf(false) }
    var suggesting by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editing by rememberSaveable { mutableStateOf<String?>(null) }
    var managing by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var sharingList by rememberSaveable { mutableStateOf(false) }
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
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val hidden by produceState<Set<String>>(emptySet(), settings.hidePlayedPodcasts, followedAll, state.completed, state.archived, state.restoring) {
        value = emptySet()
        if (settings.hidePlayedPodcasts && !state.restoring) value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val epoch = BrinkStorage.restoreEpoch()
            val generation = BrinkStorage.playbackRevision().library
            val task = kotlinx.coroutines.currentCoroutineContext()
            fun checkCurrent() {
                task.ensureActive()
                check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && generation == BrinkStorage.playbackRevision().library)
            }
            try {
                followedAll.asSequence().filter { show ->
                    checkCurrent()
                    BrinkLibraryPolicy.hasOnlyPlayedEpisodes(BrinkCatalogStore.episodeIds(context, show.id), state.completed, state.archived, ::checkCurrent)
                }.map { it.id }.toSet().also { checkCurrent() }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { emptySet() }
        }
    }
    val followed = remember(followedAll, state.folders, selected, sort, settings, facts, hidden) {
        val assigned = state.folders.asSequence().flatMap { it.showIds.asSequence() }.toSet()
        val members = folder?.showIds?.toSet()
        BrinkLibraryPolicy.sort(followedAll.filter { it.id !in hidden }.filter { when {
            selected == "__unfiled__" -> it.id !in assigned
            members != null -> it.id in members
            else -> true
        } }, sort, settings) { facts[it.id] ?: BrinkLibraryShowFacts(0, 0, 0, false) }
    }
    val suggestions = remember(followedAll, state.followed, state.folders) { BrinkLibraryPolicy.suggestedFolders(followedAll, state.followed, state.folders) }
    fun badgeFor(show: Show): String? = facts[show.id]?.let { BrinkLibraryPolicy.badge(settings.badge, it) }
    val openCollection: (String) -> Unit = { name -> feedback(BrinkHaptic.Press); collection(name) }
    val header: @Composable () -> Unit = {
        Column(Modifier.padding(top = LocalBrinkPageTopInset.current), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            if (!smallLibrary) BrinkLibraryShortcuts(state, open = openCollection)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(folder?.name ?: stringResource(if (selected == "__unfiled__") R.string.brink_ui_unfiled_d64dc9 else R.string.brink_library_your_podcasts),
                        style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                    Text(pluralStringResource(R.plurals.brink_library_followed_shows, followed.size, followed.size),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                BrinkIconActionGroup(listOf(
                    BrinkIconAction(Icons.Default.CreateNewFolder, "New folder") { editing = "__new__" },
                    BrinkIconAction(when (settings.layout) { BrinkLibraryLayout.List -> Icons.Default.ViewList; else -> Icons.Default.GridView },
                        "Layout and badges: ${settings.layout.label}") { viewing = true },
                    BrinkIconAction(Icons.Default.Sort, "Sort podcasts: ${sort.label}") { sorting = true }
                )) {
                    DropdownMenu(viewing, { viewing = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_share_podcast_list_8c565b)) }, enabled = followedAll.isNotEmpty() && !state.sharing,
                            onClick = { viewing = false; sharingList = true }, leadingIcon = { Icon(Icons.Default.Share, null) })
                        DropdownMenuItem(text = { Text(if (settings.hidePlayedPodcasts) "Show fully played podcasts" else "Hide fully played podcasts") },
                            onClick = { viewing = false; model.updateLibrarySettings { it.copy(hidePlayedPodcasts = !it.hidePlayedPodcasts) } },
                            trailingIcon = { if (settings.hidePlayedPodcasts) Icon(Icons.Default.Check, null) })
                        HorizontalDivider()
                        Text(stringResource(R.string.brink_ui_layout_a51190), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
                        BrinkLibraryLayout.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(brinkUiLabel(option.label)) }, onClick = { feedback(BrinkHaptic.Selection); viewing = false; model.updateLibrarySettings { it.copy(layout = option) } },
                                trailingIcon = { if (settings.layout == option) Icon(Icons.Default.Check, null) })
                        }
                        HorizontalDivider()
                        Text(stringResource(R.string.brink_ui_badges_185d8e), Modifier.padding(horizontal = 16.dp, vertical = 8.dp), style = MaterialTheme.typography.labelMedium)
                        BrinkLibraryBadge.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(brinkUiLabel(option.label)) }, onClick = { feedback(BrinkHaptic.Selection); viewing = false; model.updateLibrarySettings { it.copy(badge = option) } },
                                trailingIcon = { if (settings.badge == option) Icon(Icons.Default.Check, null) })
                        }
                    }
                    DropdownMenu(sorting, { sorting = false }) {
                        if (folder != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_use_library_order_3b7603)) }, onClick = { feedback(BrinkHaptic.Selection); sorting = false
                            model.updateLibrarySettings { it.copy(folderSorts = it.folderSorts - folder.id) } },
                            trailingIcon = { if (folder.id !in settings.folderSorts) Icon(Icons.Default.Check, null) })
                        BrinkLibrarySort.entries.forEach { option ->
                            DropdownMenuItem(text = { Text(brinkUiLabel(option.label)) }, onClick = {
                                feedback(BrinkHaptic.Selection); sorting = false
                                model.updateLibrarySettings { if (folder != null) it.copy(folderSorts = it.folderSorts + (folder.id to option)) else it.copy(sort = option) }
                                if (option == BrinkLibrarySort.Custom) arranging = true
                            }, trailingIcon = { if (sort == option && (folder == null || folder.id in settings.folderSorts)) Icon(Icons.Default.Check, null) })
                        }
                        if (sort == BrinkLibrarySort.Custom) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_arrange_custom_order_33e74c)) }, onClick = { sorting = false; arranging = true })
                    }
                }
            }
            val showFolderFilters = !smallLibrary || state.folders.isNotEmpty() || selected != null
            if (showFolderFilters || suggestions.isNotEmpty()) LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (showFolderFilters) {
                    item { BrinkSelectionChip(selected == null, { selected = null }, label = { Text(stringResource(R.string.brink_ui_all_podcasts_e9ac2c)) }) }
                    item { BrinkSelectionChip(selected == "__unfiled__", { selected = "__unfiled__" }, label = { Text(stringResource(R.string.brink_ui_unfiled_d64dc9)) }) }
                }
                if (suggestions.isNotEmpty()) item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); suggesting = true },
                    label = { Text(stringResource(R.string.brink_ui_suggested_folders_557d63)) }, leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)) }) }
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
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_move_earlier_736612)) }, enabled = state.folders.firstOrNull()?.id != folder.id,
                            onClick = { managing = false; model.moveFolder(folder.id, -1) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_move_later_d6e856)) }, enabled = state.folders.lastOrNull()?.id != folder.id,
                            onClick = { managing = false; model.moveFolder(folder.id, 1) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_share_folder_podcasts_6a66a5)) }, enabled = folder.showIds.isNotEmpty() && !state.sharing,
                            onClick = { managing = false; sharingList = true })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) }, onClick = { managing = false; deleting = true })
                    }
                }
            }
            if (followed.isEmpty()) EmptyCollection(if (folder == null && selected == null) "Your shelf starts here" else "No followed shows here",
                if (folder != null) "Edit this folder to choose its podcasts." else "Follow a podcast from Search or a show page.", Icons.Default.LibraryMusic)
        }
    }
    val footer: (@Composable () -> Unit)? = if (smallLibrary) ({
        Column(Modifier.fillMaxWidth().padding(top = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (selected == null) TextButton(onClick = { feedback(BrinkHaptic.Press); discover() }) {
                Icon(Icons.Default.Search, null)
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.brink_ui_find_podcasts_6701cc))
            }
            BrinkLibraryShortcuts(state, compact = true, open = openCollection)
        }
    }) else null
    if (settings.layout != BrinkLibraryLayout.List) BoxWithConstraints(Modifier.fillMaxSize()) {
        val largeGrid = settings.layout == BrinkLibraryLayout.LargeGrid
        val cellSize = if (maxWidth >= 600.dp) {
            if (largeGrid) 180.dp else 140.dp
        } else if (largeGrid) 140.dp else 96.dp
        PocketPodcastGrid(podcasts = followed, key = { it.id }, header = header,
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp),
            minCellSize = cellSize, footer = footer) { podcast ->
            Column(Modifier.clickable(role = Role.Button, onClick = { feedback(BrinkHaptic.Press); show(podcast.id) }), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Box {
                    Cover(podcast.artwork, modifier = Modifier.fillMaxWidth().aspectRatio(1f), artworkUrl = podcast.artworkUrl)
                    BrinkLibraryBadgeView(badgeFor(podcast), Modifier.align(Alignment.TopEnd).padding(6.dp))
                }
                Text(podcast.title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
            }
        }
    } else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item { Box(Modifier.padding(horizontal = 16.dp)) { header() } }
        items(followed, key = { it.id }) { podcast -> Box {
            ShowRow(podcast, show)
            BrinkLibraryBadgeView(badgeFor(podcast), Modifier.align(Alignment.CenterEnd).padding(end = 24.dp))
        } }
        if (footer != null) item { Box(Modifier.padding(horizontal = 16.dp)) { footer() } }
    }
    if (sharingList) BrinkPodcastListShareSheet(followedAll.filter { folder == null || it.id in folder.showIds }, folder?.name ?: "My podcasts", state, model) { sharingList = false }
    if (arranging) {
    // The sheet body is a list builder that reruns on every recomposition; sort and index once.
    val order = remember(settings, followedAll) { BrinkLibraryPolicy.customOrder(settings, followedAll.sortedBy { it.title.lowercase(Locale.ROOT) }.map { it.id }) }
    val titles = remember(followedAll) { followedAll.associate { it.id to it.title } }
    val positions = remember(order) { HashMap<String, Int>(order.size).apply { order.forEachIndexed { index, id -> put(id, index) } } }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_custom_order_8c750b), { arranging = false }) { _ ->
        item { Text(stringResource(R.string.brink_ui_move_shows_up_or_down_new_shows_join_the_end_6917e7), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp)) }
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
    if (suggesting) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_suggested_folders_557d63), { suggesting = false }) { dismiss ->
        val titles = followedAll.associate { it.id to it.title }
        item { Text(stringResource(R.string.brink_ui_group_unfiled_shows_that_share_a_category_nothing__cb7fe9),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 12.dp)) }
        items(suggestions, key = { it.first }) { (name, ids) ->
            ListItem(headlineContent = { Text(name) },
                supportingContent = { Text(ids.mapNotNull(titles::get).joinToString(", "), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                trailingContent = { TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.saveFolder(null, name, ids) }) { Text(stringResource(R.string.brink_ui_create_475949)) } },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
        item { TextButton(onClick = { feedback(BrinkHaptic.Confirm); suggestions.forEach { (name, ids) -> model.saveFolder(null, name, ids) }; dismiss() }) {
            Text("Create all ${suggestions.size}") } }
    }
    if (editing != null) BrinkFolderEditor(state.folders.firstOrNull { it.id == editing }, state.shows, state.followed,
        color = editing?.let { settings.folderColors[it] }, onColor = editing?.takeIf { it != "__new__" }?.let { id -> { index: Int? ->
            model.updateLibrarySettings { it.copy(folderColors = if (index == null) it.folderColors - id else it.folderColors + (id to index)) } } },
        onSave = { name, ids -> model.saveFolder(editing.takeUnless { it == "__new__" }, name, ids); editing = null }, onDismiss = { editing = null })
    if (deleting && folder != null) BrinkAlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete ${folder.name}?") },
        text = { Text(stringResource(R.string.brink_ui_your_followed_shows_episodes_and_downloads_stay_in_b60d06)) },
        confirmButton = { TextButton(onClick = { model.deleteFolder(folder.id); deleting = false }) { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) } },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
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
private data class BrinkLibraryShortcutArt(val drawable: Int, val url: String)

@Composable
private fun BrinkLibraryShortcuts(state: BrinkState, compact: Boolean = false, open: (String) -> Unit) {
    val downloaded = remember(state.downloads) { state.downloads.values.count { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL } }
    val tiles = listOf(
        BrinkLibraryShortcut("Downloads", Icons.Default.Download, MaterialShapes.Cookie4Sided, downloaded, "episode"),
        BrinkLibraryShortcut("Liked", Icons.Default.FavoriteBorder, MaterialShapes.Heart, state.liked.size, "episode"),
        BrinkLibraryShortcut("Bookmarks", Icons.Default.BookmarkBorder, MaterialShapes.Cookie9Sided, state.bookmarks.size, "bookmark"),
        BrinkLibraryShortcut("Playlists", Icons.Default.QueueMusic, MaterialShapes.Clover4Leaf, state.playlists.size + state.smartPlaylists.size, "playlist"))
    if (compact) {
        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerLow, Modifier.fillMaxWidth()) {
            tiles.forEach { tile ->
                ListItem(onClick = { open(tile.name) }, content = { Text(brinkUiLabel(tile.name)) },
                    leadingContent = { Icon(tile.icon, null) },
                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
            }
        }
        return
    }
    val context = LocalContext.current.applicationContext
    val device = rememberBrinkDeviceProfile()
    val artworkLimit = if (device.constrained) 1 else 3
    val candidates = remember(state.downloads, state.liked, state.bookmarks, state.playlists) {
        listOf(
            state.downloads.values.asSequence().filter { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL }
                .map { it.episodeId }.take(9).toList(),
            state.liked.asSequence().take(9).toList(),
            state.bookmarks.asReversed().asSequence().take(20).map { it.episodeId }.distinct().take(9).toList(),
            state.playlists.asSequence().take(9).mapNotNull { it.episodeIds.firstOrNull() }.distinct().toList(),
        )
    }
    val epoch = BrinkStorage.restoreEpoch()
    val artwork by produceState(emptyList<List<BrinkLibraryShortcutArt>>(), candidates, artworkLimit, epoch, state.restoring) {
        value = emptyList()
        if (state.restoring) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val task = kotlinx.coroutines.currentCoroutineContext()
            BrinkStorage.transaction(context) {
                if (epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring) return@transaction emptyList()
                candidates.map { ids -> ids.asSequence().mapNotNull { id ->
                    task.ensureActive()
                    runCatching { BrinkCatalogStore.preview(context, id) }.getOrNull()?.let { episode ->
                        BrinkLibraryShortcutArt(episode.artwork, episode.artworkUrl)
                    }
                }.distinct().take(artworkLimit).toList() }
            }
        }
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val columns = when {
            fontScale >= 1.5f -> 1
            maxWidth >= 624.dp -> 4
            else -> 2
        }
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tiles.chunked(columns).forEachIndexed { row, group ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    group.forEachIndexed { column, tile ->
                        val index = row * columns + column
                        Surface(onClick = { open(tile.name) }, shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 136.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                BrinkLibraryArtworkBadge(tile, index, artwork.getOrNull(index).orEmpty())
                                Spacer(Modifier.height(8.dp))
                                Text(brinkUiLabel(tile.name), style = MaterialTheme.typography.titleMediumEmphasized)
                                Text(if (tile.count == 0) "None yet" else "${tile.count} ${tile.noun}${if (tile.count == 1) "" else "s"}",
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkLibraryArtworkBadge(tile: BrinkLibraryShortcut, index: Int, artwork: List<BrinkLibraryShortcutArt>) {
    Box(Modifier.width(86.dp).height(48.dp), contentAlignment = Alignment.CenterStart) {
        if (artwork.isEmpty()) {
            val (badge, ink) = brinkPastelPair(index)
            BrinkShapedIcon(tile.icon, tile.polygon, badge, ink, size = 44.dp)
        } else artwork.asReversed().forEachIndexed { layer, art ->
            val depth = artwork.lastIndex - layer
            val tilt = when (depth) { 1 -> 7f; 2 -> -6f; else -> 0f }
            Cover(art.drawable, artworkUrl = art.url, size = 40.dp, cornerRadius = 9.dp,
                modifier = Modifier.offset(x = (depth * 16).dp).rotate(tilt))
        }
    }
}
