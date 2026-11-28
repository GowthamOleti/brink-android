@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private const val UNFILED_FOLDER = "unfiled"
private const val NEW_FOLDER = "new"

@Composable
internal fun LibraryScreen(
    state: BrinkState,
    model: BrinkViewModel,
    collection: (String) -> Unit,
    show: (String) -> Unit,
    discover: () -> Unit,
    profile: (() -> Unit)?,
) {
    val feedback = LocalBrinkFeedback.current
    val settings = state.librarySettings
    var activePresentation by rememberSaveable { mutableStateOf<BrinkLibraryPresentation?>(null) }
    val presentation = activePresentation ?: settings.presentation
    var query by rememberSaveable { mutableStateOf("") }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var editor by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var sharing by rememberSaveable { mutableStateOf<String?>(null) }
    var sharingAll by rememberSaveable { mutableStateOf(false) }
    var arrangingShows by rememberSaveable { mutableStateOf(false) }
    var arrangingFolders by rememberSaveable { mutableStateOf(false) }
    var suggesting by rememberSaveable { mutableStateOf(false) }
    val rootScroll = rememberLazyListState()
    val folderScroll = key(selected) { rememberLazyListState() }
    BackHandler(selected != null || query.isNotEmpty()) {
        if (selected != null) selected = null else query = ""
    }

    val followed = remember(state.shows, state.followed) {
        state.shows.filter { it.id in state.followed && it.id != "local-files" }
    }
    val lastPlayed = remember(state.history) { state.history.associate { it.episodeId to it.lastPlayedAt } }
    val resumes = if (settings.badge == BrinkLibraryBadge.Unfinished) state.resumes else emptyMap()
    val facts by produceState(emptyMap<String, BrinkLibraryShowFacts>(), followed, state.catalogVersion, state.restoring,
        state.completed, state.archived, lastPlayed, resumes) {
        try {
            value = model.readCatalog { app, check ->
                followed.associate { show -> show.id to BrinkLibraryPolicy.facts(
                    BrinkCatalogStore.browseKeys(app, show.id, check).map { it.id to it.publishedAt },
                    state.completed, state.archived, lastPlayed, resumes)
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last counts while the catalog changes. */ }
    }
    val emptyFacts = BrinkLibraryShowFacts(0, 0, 0, false)
    val sorted = remember(followed, settings.sort, settings.followedAt, settings.customOrder, facts) {
        BrinkLibraryPolicy.sort(followed, settings.sort, settings) { facts[it.id] ?: emptyFacts }
    }
    val rank = remember(sorted) { sorted.withIndex().associate { it.value.id to it.index } }
    val byId = remember(followed) { followed.associateBy { it.id } }
    val suggestions = remember(followed, state.followed, state.folders) {
        BrinkLibraryPolicy.suggestedFolders(followed, state.followed, state.folders)
    }
    val folders = remember(state.folders, suggestions, settings.folderColors, byId, rank) {
        if (state.folders.isEmpty()) suggestions.map { (name, ids) ->
            BrinkLibraryFolder("genre:$name", name, ids.mapNotNull(byId::get).sortedBy { rank[it.id] })
        } else state.folders.map { folder ->
            BrinkLibraryFolder("saved:${folder.id}", folder.name,
                folder.showIds.mapNotNull(byId::get).sortedBy { rank[it.id] }, folder, settings.folderColors[folder.id])
        }
    }
    val unfiledName = stringResource(R.string.brink_ui_unfiled_d64dc9)
    val unfiled = remember(state.folders, sorted, unfiledName) {
        val assigned = state.folders.flatMapTo(HashSet()) { it.showIds }
        BrinkLibraryFolder(UNFILED_FOLDER, unfiledName, sorted.filterNot { it.id in assigned })
    }
    fun folderFor(key: String?) = if (key == UNFILED_FOLDER) unfiled else folders.firstOrNull { it.key == key }
    val openFolder = folderFor(selected)
    LaunchedEffect(selected, openFolder?.key) {
        if (selected != null && openFolder == null) selected = null
    }
    val hidden = rememberHiddenLibraryShows(state, followed)
    val trimmedQuery = query.trim()
    val searching = trimmedQuery.isNotEmpty()
    val searchKey = remember(trimmedQuery) { brinkLibrarySearchKey(trimmedQuery) }
    val matchingFolders = remember(folders, searchKey) {
        if (searchKey.isEmpty()) emptyList() else folders.filter { brinkLibrarySearchKey(it.name).contains(searchKey) }
    }
    val matchingShows = remember(sorted, hidden, searchKey, matchingFolders) {
        val folderMatches = HashSet<String>()
        matchingFolders.forEach { folder -> folder.shows.forEach { folderMatches.add(it.id) } }
        sorted.filter {
            if (searchKey.isEmpty()) it.id !in hidden else it.id in folderMatches || it.matchesLibrarySearch(searchKey)
        }
    }
    val folderResults = remember(folders, matchingFolders, matchingShows, searching, hidden) {
        when {
            searching -> {
                val matches = matchingShows.mapTo(HashSet()) { it.id }
                val names = matchingFolders.mapTo(HashSet()) { it.key }
                folders.mapNotNull { folder ->
                    if (folder.key in names) folder
                    else folder.shows.filter { it.id in matches }.takeIf { it.isNotEmpty() }?.let { folder.copy(shows = it) }
                }
            }
            hidden.isNotEmpty() -> folders.map { folder -> folder.copy(shows = folder.shows.filterNot { it.id in hidden }) }
            else -> folders
        }
    }
    val openShow: (String) -> Unit = { feedback(BrinkHaptic.Press); show(it) }
    val viewFolder: (BrinkLibraryFolder) -> Unit = { feedback(BrinkHaptic.Press); selected = it.key }
    val shareFolder: (BrinkLibraryFolder) -> Unit = { sharing = it.key }
    val editFolder: (BrinkLibraryFolder) -> Unit = { editor = it.key }
    val showBadge: @Composable (Show, Modifier) -> Unit = { podcast, modifier ->
        val text = facts[podcast.id]?.let { BrinkLibraryPolicy.badge(settings.badge, it) }
        BrinkLibraryBadgeView(text, settings.badge, modifier)
    }
    val folderSort = openFolder?.saved?.let { settings.folderSorts[it.id] }
    val detailShows = remember(openFolder, searching, hidden, folderSort, settings.customOrder, settings.followedAt, facts) {
        val members = openFolder?.shows.orEmpty()
        val visible = if (searching || hidden.isEmpty()) members else members.filterNot { it.id in hidden }
        if (folderSort == null) visible else BrinkLibraryPolicy.sort(visible, folderSort, settings) { facts[it.id] ?: emptyFacts }
    }

    val constrained = rememberBrinkDeviceProfile().constrained
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val gutter = BrinkSpacing.large
        val available = (maxWidth - gutter * 2).coerceAtLeast(0.dp)
        val folderColumns = if (fontScale >= 1.5f) 1 else ((available + 16.dp) / 150.dp).toInt().coerceIn(1, 5)
        val phoneShelf = maxWidth in 320.dp..599.dp
        val compactColumns = if (phoneShelf) 4 else ((available + 12.dp) / 104.dp).toInt().coerceIn(1, 7)
        val largeColumns = if (phoneShelf) 3 else ((available + 12.dp) / 150.dp).toInt().coerceIn(1, 6)
        val detailColumns = if (fontScale >= 1.5f) folderColumns else largeColumns
        LazyColumn(
            modifier = Modifier.fillMaxSize().imePadding(),
            state = if (openFolder == null) rootScroll else folderScroll,
            contentPadding = brinkPageContentPadding(horizontal = gutter),
        ) {
            if (openFolder != null) {
                item(key = "folder-header") {
                    BrinkLibraryFolderHeader(openFolder, detailShows.size, settings, state, model,
                        back = { selected = null }, edit = { editFolder(openFolder) }, share = { shareFolder(openFolder) },
                        remove = { deleting = openFolder.key })
                }
                if (detailShows.isEmpty()) item(key = "empty-folder") {
                    EmptyCollection(stringResource(R.string.brink_library_empty_folder), stringResource(R.string.brink_library_add_shows), Icons.Default.Folder) {
                        if (openFolder.canEdit) Button(onClick = { editFolder(openFolder) }) {
                            Text(stringResource(R.string.brink_library_edit_folder))
                        }
                    }
                } else libraryShowRows(detailShows, detailColumns, showLabels = true, shelf = false, showBadge, openShow)
            } else {
                item(key = "library-header") {
                    Column(Modifier.padding(bottom = BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                        BrinkLibraryHeader(state, model, presentation, followed.size, unfiled.shows.size,
                            onCreate = { editor = NEW_FOLDER }, onProfile = profile,
                            onSetDefault = { next ->
                                activePresentation = next
                                model.updateLibrarySettings { it.copy(presentation = next) }
                            },
                            onShare = { sharingAll = true }, onArrangeShows = { arrangingShows = true },
                            onArrangeFolders = { arrangingFolders = true }, onSuggest = { suggesting = true },
                            onUnfiled = { viewFolder(unfiled) })
                        BrinkPageSearchField(query, stringResource(R.string.brink_ui_search_shows_b67257)) { query = it }
                    }
                }
                if (!searching) item(key = "quick-access") {
                    // One section gap (32 dp) between the shortcuts and the shows; a tighter one under the switcher it labels.
                    Box(Modifier.padding(bottom = BrinkSpacing.section)) {
                        BrinkLibraryShortcuts(state) { feedback(BrinkHaptic.Press); collection(it) }
                    }
                }
                item(key = "presentation") {
                    SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.gutter)) {
                        BrinkLibraryPresentation.entries.forEachIndexed { index, option ->
                            SegmentedButton(
                                selected = presentation == option,
                                onClick = { feedback(BrinkHaptic.Selection); activePresentation = option },
                                shape = SegmentedButtonDefaults.itemShape(index, BrinkLibraryPresentation.entries.size),
                                label = { Text(stringResource(option.titleRes()), maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            )
                        }
                    }
                }
                when {
                    followed.isEmpty() -> item(key = "no-follows") {
                        EmptyCollection(stringResource(R.string.brink_library_no_follows), stringResource(R.string.brink_library_find_follows), Icons.Default.LibraryMusic) {
                            Button(onClick = discover) { Text(stringResource(R.string.brink_ui_find_podcasts_6701cc)) }
                        }
                    }
                    !searching && matchingShows.isEmpty() && hidden.isNotEmpty() -> item(key = "caught-up") {
                        EmptyCollection(stringResource(R.string.brink_library_caught_up),
                            stringResource(R.string.brink_library_caught_up_detail), Icons.Default.CheckCircle) {
                            Button(onClick = { model.updateLibrarySettings { it.copy(hidePlayedPodcasts = false) } }) {
                                Text(stringResource(R.string.brink_library_show_played))
                            }
                        }
                    }
                    presentation == BrinkLibraryPresentation.Folders && folderResults.isNotEmpty() ->
                        libraryFolderRows(folderResults, folderColumns, constrained, state.sharing, viewFolder, editFolder, shareFolder)
                    presentation == BrinkLibraryPresentation.Folders && !searching -> item(key = "no-folders") {
                        EmptyCollection(stringResource(R.string.brink_library_no_folders), stringResource(R.string.brink_library_create_group), Icons.Default.CreateNewFolder) {
                            Button(onClick = { editor = NEW_FOLDER }) { Text(stringResource(R.string.brink_library_create_folder)) }
                        }
                    }
                    matchingShows.isNotEmpty() || matchingFolders.isNotEmpty() -> {
                        if (matchingFolders.isNotEmpty()) {
                            item(key = "folder-results-title") { LibrarySectionHeading(stringResource(R.string.brink_ui_folders_c4d6bb)) }
                            libraryFolderRows(matchingFolders, folderColumns, constrained, state.sharing, viewFolder, editFolder, shareFolder)
                        }
                        if (matchingFolders.isNotEmpty() && matchingShows.isNotEmpty()) {
                            item(key = "podcast-results-title") { LibrarySectionHeading(stringResource(R.string.brink_library_your_podcasts)) }
                        }
                        val columns = when (settings.layout) {
                            BrinkLibraryLayout.List -> 1
                            BrinkLibraryLayout.LargeGrid -> largeColumns
                            BrinkLibraryLayout.SmallGrid -> compactColumns
                        }
                        if (settings.layout == BrinkLibraryLayout.List) {
                            items(matchingShows, key = { "list:${it.id}" }, contentType = { "library-row" }) { podcast ->
                                LibraryPodcastRow(podcast, showBadge, openShow)
                            }
                        } else libraryShowRows(matchingShows, columns, showLabels = false, shelf = !constrained, showBadge, openShow)
                    }
                    else -> item(key = "no-matches") {
                        EmptyCollection(stringResource(R.string.brink_library_no_matches),
                            stringResource(R.string.brink_library_search_empty, trimmedQuery), Icons.Default.Search)
                    }
                }
            }
        }
    }

    val share = folderFor(sharing)
    if (sharingAll || share != null) {
        BrinkPodcastListShareSheet(share?.shows ?: sorted, share?.name ?: stringResource(R.string.brink_library_your_podcasts),
            state, model) { sharing = null; sharingAll = false }
    }
    if (arrangingShows) BrinkLibraryShowOrderSheet(followed, settings, model) { arrangingShows = false }
    if (arrangingFolders) BrinkLibraryFolderOrderSheet(state.folders, model) { arrangingFolders = false }
    if (suggesting) BrinkLibrarySuggestionsSheet(suggestions, model) { suggesting = false }

    val editing = folderFor(editor)
    if (editor == NEW_FOLDER || editing != null) {
        BrinkFolderEditor(editing, followed, onSave = { name, ids, color ->
            if (model.saveFolder(editing?.saved?.id, name, ids, color, setColor = true)) {
                if (selected == editing?.key && editing?.saved == null) selected = null
                editor = null
            }
        }, onDismiss = { editor = null }, onDelete = editing?.saved?.let { { deleting = editing.key } })
    }
    val delete = folderFor(deleting)
    if (delete?.saved != null) {
        BrinkAlertDialog(onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.brink_library_delete_named_folder, delete.name)) },
            text = { Text(stringResource(R.string.brink_ui_your_followed_shows_episodes_and_downloads_stay_in_b60d06)) },
            confirmButton = {
                TextButton(onClick = {
                    model.deleteFolder(delete.saved.id)
                    deleting = null
                    if (editor == delete.key) editor = null
                }) { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
            })
    }
}

@Composable
private fun rememberHiddenLibraryShows(state: BrinkState, followed: List<Show>): Set<String> {
    val context = LocalContext.current.applicationContext
    val hidden by produceState<Set<String>>(emptySet(), state.librarySettings.hidePlayedPodcasts, followed,
        state.completed, state.archived, state.restoring, state.catalogVersion) {
        // Keep the last result while recomputing: clearing first showed every hidden show for a moment
        // and laid the grid out twice on each mark-played or catalogue change.
        if (!state.librarySettings.hidePlayedPodcasts || state.restoring) { value = emptySet(); return@produceState }
        value = withContext(Dispatchers.IO) {
            val epoch = BrinkStorage.restoreEpoch()
            val generation = BrinkStorage.playbackRevision().library
            val task = currentCoroutineContext()
            fun checkCurrent() {
                task.ensureActive()
                check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && generation == BrinkStorage.playbackRevision().library)
            }
            try {
                followed.asSequence().filter { podcast ->
                    checkCurrent()
                    BrinkLibraryPolicy.hasOnlyPlayedEpisodes(BrinkCatalogStore.episodeIds(context, podcast.id),
                        state.completed, state.archived, ::checkCurrent)
                }.map { it.id }.toSet().also { checkCurrent() }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { emptySet() }
        }
    }
    return hidden
}

@Composable
private fun LibrarySectionHeading(text: String) {
    Text(text, Modifier.padding(bottom = BrinkSpacing.medium).semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)
}

private fun LazyListScope.libraryShowRows(
    shows: List<Show>,
    columns: Int,
    showLabels: Boolean,
    shelf: Boolean,
    badge: @Composable (Show, Modifier) -> Unit,
    open: (String) -> Unit,
) {
    items((shows.size + columns - 1) / columns, key = { "shelf:${shows[it * columns].id}" }, contentType = { "library-shelf" }) { row ->
        Column(Modifier.padding(bottom = BrinkSpacing.large)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                repeat(columns) { column ->
                    val podcast = shows.getOrNull(row * columns + column)
                    if (podcast == null) Spacer(Modifier.weight(1f))
                    else key(podcast.id) {
                        Column(Modifier.weight(1f).clip(RoundedCornerShape(8.dp))
                            .semantics { if (!showLabels) contentDescription = podcast.title }
                            .clickable(role = Role.Button) { open(podcast.id) }) {
                            Box {
                                Cover(podcast.artwork, Modifier.fillMaxWidth().aspectRatio(1f),
                                    artworkUrl = podcast.artworkUrl, cornerRadius = if (shelf) 4.dp else 12.dp)
                                badge(podcast, Modifier.align(Alignment.TopEnd).padding(6.dp))
                            }
                            if (showLabels) Text(podcast.title, Modifier.padding(top = BrinkSpacing.small), maxLines = 2,
                                overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmallEmphasized)
                        }
                    }
                }
            }
            if (shelf) {
                Box(Modifier.fillMaxWidth().height(6.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest, RoundedCornerShape(2.dp)))
            }
        }
    }
}

@Composable
private fun LibraryPodcastRow(podcast: Show, badge: @Composable (Show, Modifier) -> Unit, open: (String) -> Unit) {
    ListItem(content = { Text(podcast.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(podcast.publisher, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = { open(podcast.id) },
        leadingContent = { Cover(podcast.artwork, size = 64.dp, artworkUrl = podcast.artworkUrl, cornerRadius = 12.dp) },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                badge(podcast, Modifier)
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background))
    HorizontalDivider(Modifier.padding(start = 84.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun BrinkLibraryBadgeView(text: String?, type: BrinkLibraryBadge, modifier: Modifier) {
    if (text == null) return
    val label = when (type) {
        BrinkLibraryBadge.Latest -> stringResource(R.string.brink_library_badge_latest)
        BrinkLibraryBadge.Unfinished -> stringResource(R.string.brink_library_badge_unfinished, text)
        BrinkLibraryBadge.Count -> stringResource(R.string.brink_library_badge_unplayed, text)
        BrinkLibraryBadge.Off -> return
    }
    Badge(modifier.semantics { contentDescription = label }, containerColor = MaterialTheme.colorScheme.onSurface,
        contentColor = MaterialTheme.colorScheme.surface) {
        if (text.isNotEmpty()) Text(text)
    }
}

private data class BrinkLibraryShortcut(val name: String, val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val polygon: androidx.graphics.shapes.RoundedPolygon, val count: Int, val noun: String)
private data class BrinkLibraryShortcutArt(val drawable: Int, val url: String)

@Composable
private fun BrinkLibraryShortcuts(state: BrinkState, open: (String) -> Unit) {
    val downloaded = remember(state.downloads) { state.downloads.values.count { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL } }
    val tiles = listOf(
        BrinkLibraryShortcut("Downloads", Icons.Default.Download, MaterialShapes.Cookie4Sided, downloaded, "episode"),
        BrinkLibraryShortcut("Liked", Icons.Default.FavoriteBorder, MaterialShapes.Heart, state.liked.size, "episode"),
        BrinkLibraryShortcut("Bookmarks", Icons.Default.BookmarkBorder, MaterialShapes.Cookie9Sided, state.bookmarks.size, "bookmark"),
        BrinkLibraryShortcut("Playlists", Icons.AutoMirrored.Filled.QueueMusic, MaterialShapes.Clover4Leaf, state.playlists.size + state.smartPlaylists.size, "playlist"))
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
        // Keep the current covers until the new ones load, so tiles don't flash to their icon and back.
        if (state.restoring) { value = emptyList(); return@produceState }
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
            // The unfolded content column is capped near 610 dp; four tiles still fit their labels there.
            maxWidth >= 560.dp -> 4
            else -> 2
        }
        // Each shortcut sits in its own Material shape. Library polygons need a square slot, so the single
        // column used at large font sizes keeps the rounded card, where long labels have room to wrap.
        val shaped = columns > 1
        // Four across an unfolded fold leaves ~140 dp polygons; tighter content stays inside their outlines.
        val dense = columns == 4 && maxWidth < 720.dp
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            tiles.chunked(columns).forEachIndexed { row, group ->
                Row(if (shaped) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    group.forEachIndexed { column, tile ->
                        val index = row * columns + column
                        val art = artwork.getOrNull(index).orEmpty()
                        val count = if (tile.count == 0) "None yet" else "${tile.count} ${tile.noun}${if (tile.count == 1) "" else "s"}"
                        if (shaped) Surface(onClick = { open(tile.name) }, shape = tile.polygon.toShape(),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            modifier = Modifier.weight(1f).aspectRatio(1f)) {
                            Column(Modifier.fillMaxSize().padding(if (dense) 12.dp else 24.dp), verticalArrangement = Arrangement.Center,
                                horizontalAlignment = Alignment.CenterHorizontally) {
                                BrinkLibraryArtworkBadge(tile, art, centered = true, dense = dense)
                                Spacer(Modifier.height(if (dense) 2.dp else 6.dp))
                                Text(brinkUiLabel(tile.name), style = if (dense) MaterialTheme.typography.titleSmallEmphasized else MaterialTheme.typography.titleMediumEmphasized,
                                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            }
                        } else Surface(onClick = { open(tile.name) }, shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 144.dp)) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                BrinkLibraryArtworkBadge(tile, art)
                                Spacer(Modifier.height(8.dp))
                                Text(brinkUiLabel(tile.name), style = MaterialTheme.typography.titleMediumEmphasized)
                                Text(count, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkLibraryArtworkBadge(tile: BrinkLibraryShortcut, artwork: List<BrinkLibraryShortcutArt>, centered: Boolean = false,
    dense: Boolean = false) {
    val cover = if (dense) 28.dp else 40.dp
    val fan = if (dense) 12 else 16
    // Centred inside a shaped tile, the box hugs the fanned covers so the stack sits on the tile's axis.
    val width = if (centered) cover + (fan * (artwork.size - 1).coerceAtLeast(0)).dp else 86.dp
    Box(Modifier.width(width).height(if (dense) 32.dp else 48.dp), contentAlignment = if (centered && artwork.isEmpty()) Alignment.Center else Alignment.CenterStart) {
        if (artwork.isEmpty()) {
            val colors = MaterialTheme.colorScheme
            // The tile is already this polygon; a second one inside it would only repeat the outline.
            if (centered) Icon(tile.icon, null, Modifier.size(if (dense) 24.dp else 28.dp), tint = colors.onSurface)
            else BrinkShapedIcon(tile.icon, tile.polygon, colors.secondaryContainer, colors.onSecondaryContainer, size = 44.dp)
        } else artwork.asReversed().forEachIndexed { layer, art ->
            val depth = artwork.lastIndex - layer
            val tilt = when (depth) { 1 -> 7f; 2 -> -6f; else -> 0f }
            Cover(art.drawable, artworkUrl = art.url, size = cover, cornerRadius = if (dense) 7.dp else 9.dp,
                modifier = Modifier.offset(x = (depth * fan).dp).rotate(tilt))
        }
    }
}
