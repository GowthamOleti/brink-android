@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneId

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
    openPlaylists: () -> Unit,
    openSettings: ((BrinkSettingsCategory) -> Unit)? = null,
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
    // iPhone YearInReviewLibraryBanner: December only, once the year has a story; the story opens full screen.
    val yearInReviewBanner = rememberBrinkYearInReviewBannerYear(model, state.restoring)
    var yearInReview by rememberSaveable { mutableStateOf<Int?>(null) }
    yearInReview?.let { year -> BrinkYearInReviewStory(year, state, model) { yearInReview = null } }
    val rootScroll = rememberLazyGridState()
    val folderScroll = key(selected) { rememberLazyGridState() }
    BackHandler(selected != null || query.isNotEmpty()) {
        if (selected != null) selected = null else query = ""
    }

    val followed = remember(state.shows, state.followed) {
        state.shows.filter { it.id in state.followed && it.id != "local-files" }
    }
    val lastPlayed = remember(state.history) { state.history.associate { it.episodeId to it.lastPlayedAt } }
    val resumes = if (settings.badge == BrinkLibraryBadge.Unfinished) state.resumes else emptyMap()
    // Seeded with the last facts: starting empty sorted the grid by defaults, then reshuffled it, on every
    // return from a show page.
    val factsMemory = BrinkPageMemory.key("library:facts")
    val facts by produceState(BrinkPageMemory.get(factsMemory) ?: emptyMap<String, BrinkLibraryShowFacts>(), followed, state.catalogVersion, state.restoring,
        state.completed, state.archived, lastPlayed, resumes, settings.inbox.windowDays) {
        try {
            value = BrinkPageMemory.remember(factsMemory, model.readCatalog { app, check ->
                val recentSince = System.currentTimeMillis() - settings.inbox.windowDays * 86_400_000L
                followed.associate { show -> show.id to BrinkLibraryPolicy.facts(
                    BrinkCatalogStore.browseKeys(app, show.id, check).map { it.id to it.publishedAt },
                    state.completed, state.archived, lastPlayed, resumes, recentSince)
                }
            })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last counts while the catalog changes. */ }
    }
    val emptyFacts = BrinkLibraryShowFacts(0, 0, 0, false)
    val sorted = remember(followed, settings.sort, settings.followedAt, settings.customOrder, facts) {
        BrinkLibraryPolicy.sort(followed, settings.sort, settings) { facts[it.id] ?: emptyFacts }
    }
    val rank = remember(sorted) { sorted.withIndex().associate { it.value.id to it.index } }
    val byId = remember(followed) { followed.associateBy { it.id } }
    val unfiledName = stringResource(R.string.brink_ui_unfiled_d64dc9)
    val automaticFolders = remember(followed, state.folders) { BrinkLibraryPolicy.automaticFolders(followed, state.folders) }
    val folders = remember(state.folders, automaticFolders, settings.folderColors, byId, rank, unfiledName) {
        buildList {
            state.folders.forEach { folder ->
                add(BrinkLibraryFolder("saved:${folder.id}", folder.name,
                    folder.showIds.mapNotNull(byId::get).sortedBy { rank[it.id] }, folder, settings.folderColors[folder.id]))
            }
            automaticFolders.forEach { folder ->
                val key = folder.key?.let { "genre:$it" } ?: UNFILED_FOLDER
                add(BrinkLibraryFolder(key, folder.name ?: unfiledName, folder.shows.sortedBy { rank[it.id] }))
            }
        }
    }
    fun folderFor(key: String?) = key?.let { folders.firstOrNull { folder -> folder.key == key } }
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
            hidden.isNotEmpty() -> folders.mapNotNull { folder ->
                val visible = folder.shows.filterNot { it.id in hidden }
                if (folder.saved != null || visible.isNotEmpty()) folder.copy(shows = visible) else null
            }
            else -> folders
        }
    }
    val openShow: (String) -> Unit = { feedback(BrinkHaptic.Press); show(it) }
    val viewFolder: (BrinkLibraryFolder) -> Unit = { feedback(BrinkHaptic.Press); selected = it.key }
    val shareFolder: (BrinkLibraryFolder) -> Unit = { sharing = it.key }
    val editFolder: (BrinkLibraryFolder) -> Unit = { editor = it.key }
    val badgeNow = remember(facts) { System.currentTimeMillis() }
    val showBadge: @Composable (Show, Modifier) -> Unit = { podcast, modifier ->
        val text = facts[podcast.id]?.let { BrinkLibraryPolicy.badge(settings.badge, it, badgeNow) }
        BrinkLibraryBadgeView(text, settings.badge, modifier)
    }
    val folderSort = openFolder?.saved?.let { settings.folderSorts[it.id] }
    val detailShows = remember(openFolder, searching, hidden, folderSort, settings.customOrder, settings.followedAt, facts) {
        val members = openFolder?.shows.orEmpty()
        val visible = if (searching || hidden.isEmpty()) members else members.filterNot { it.id in hidden }
        if (folderSort == null) visible else BrinkLibraryPolicy.sort(visible, folderSort, settings) { facts[it.id] ?: emptyFacts }
    }

    val device = rememberBrinkDeviceProfile()
    val constrained = device.constrained
    val fontScale = LocalDensity.current.fontScale
    var folderLayout by rememberSaveable { mutableStateOf(BrinkLibraryLayout.SmallGrid) }
    val layout = if (openFolder != null) folderLayout else settings.layout
    val scroll = if (openFolder == null) rootScroll else folderScroll
    BoxWithConstraints(Modifier.fillMaxSize().brinkPageArrival(openFolder?.key, back = openFolder == null)) {
        val gutter = BrinkSpacing.space200
        val available = (maxWidth - gutter * 2).coerceAtLeast(0.dp)
        val columns = if (fontScale >= 1.5f) 1 else layout.columnsForPane(available.value)
        // Show tiles sit close together; other full-width rows keep their own spacing.
        val tileGap = if (columns == 1) BrinkSpacing.space0 else BrinkSpacing.space50
        val anchorMoves = remember(scroll) { BrinkGridAnchorMoves() }
        val emptyHeight = maxHeight * .64f
        val folderColumns = if (fontScale >= 1.5f) 1 else ((available + 16.dp) / 150.dp).toInt().coerceIn(1, 5)
        val showAdd = openFolder == null && !state.restoring && state.loaded && !state.loadFailed
        // The empty illustration must stay above the floating bar and system navigation
        // as it scrolls into view. Move the chrome inset from content padding to the viewport.
        val emptyFolders = openFolder == null && followed.isEmpty() && presentation == BrinkLibraryPresentation.Folders
        val bottomChrome = LocalBrinkPageBottomInset.current
        val viewportClearance = if (emptyFolders) bottomChrome else 0.dp
        val listChrome = bottomChrome - viewportClearance
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            modifier = Modifier.fillMaxSize().brinkVelocityRate().imePadding()
                .then(if (emptyFolders) Modifier.padding(bottom = viewportClearance).clipToBounds() else Modifier)
                .libraryPinch(
                    scroll, anchorMoves, layout, available.value,
                    enabled = columns > 1 && state.loaded && !state.restoring && !state.loadFailed,
                ) { next ->
                    if (openFolder != null) folderLayout = next
                    else model.updateLibrarySettings { it.copy(layout = next) }
                    feedback(BrinkHaptic.Selection)
                },
            state = scroll,
            contentPadding = brinkPageContentPadding(horizontal = gutter,
                additionalBottom = if (showAdd) BrinkCreateButtonClearance else BrinkSpacing.space0,
                bottomInset = listChrome),
            horizontalArrangement = Arrangement.spacedBy(tileGap),
            verticalArrangement = Arrangement.spacedBy(tileGap),
        ) {
            if (openFolder != null) {
                fullLineItem("folder-header") {
                    BrinkLibraryFolderHeader(openFolder, detailShows.size, settings, state, model,
                        back = { selected = null }, edit = { editFolder(openFolder) }, share = { shareFolder(openFolder) },
                        remove = { deleting = openFolder.key },
                        largeTiles = layout == BrinkLibraryLayout.LargeGrid, onToggleTiles = {
                            folderLayout = if (layout == BrinkLibraryLayout.LargeGrid) BrinkLibraryLayout.SmallGrid
                                else BrinkLibraryLayout.LargeGrid
                        })
                }
                if (detailShows.isEmpty()) fullLineItem("empty-folder") {
                    val detail = if (openFolder.saved != null) R.string.brink_library_add_shows else R.string.brink_library_caught_up_detail
                    EmptyCollection(stringResource(R.string.brink_library_empty_folder), stringResource(detail), icon = BrinkSymbols.Folder,
                        modifier = Modifier.heightIn(min = emptyHeight), centerInList = true) {
                        if (openFolder.canEdit) BrinkEmptyAction(stringResource(R.string.brink_library_edit_folder)) { editFolder(openFolder) }
                    }
                } else libraryShowTiles(detailShows, showBadge, openShow, anchorMoves,
                    // iPhone: long press a show in a folder to follow or unfollow it.
                    tileMenu = { podcast, dismiss ->
                        val following = podcast.id in state.followed
                        BrinkMoreItem(text = { Text(stringResource(if (following) R.string.brink_p15_lib_unfollow else R.string.brink_p15_list_follow)) },
                            leadingIcon = { Icon(if (following) BrinkSymbols.RemoveCircleOutline else BrinkSymbols.Add, null) },
                            enabled = !state.restoring, onClick = { dismiss(); feedback(BrinkHaptic.Confirm); model.follow(podcast.id) })
                    })
            } else {
                fullLineItem("library-header") {
                    Column(Modifier.padding(bottom = BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        BrinkLibraryHeader(state, model, followed.size, onProfile = profile,
                            onPlaylists = openPlaylists,
                            onSetDefault = { next ->
                                activePresentation = next
                                model.updateLibrarySettings { it.copy(presentation = next) }
                            },
                            onShare = { sharingAll = true }, onArrangeShows = { arrangingShows = true },
                            onArrangeFolders = { arrangingFolders = true },
                            onSuggestFolders = { feedback(BrinkHaptic.Confirm)
                                model.addSuggestedFolders(automaticFolders.mapNotNull { folder ->
                                    folder.name?.takeIf { folder.key != null && folder.shows.size >= 2 }?.let { it to folder.shows.map(Show::id) }
                                })
                                Unit
                            }.takeIf { followed.size > 1 },
                            openSettings = openSettings)
                        BrinkPageSearchField(query, stringResource(R.string.brink_p12_search_your_library)) { query = it }
                    }
                }
                if (!searching) yearInReviewBanner?.let { year ->
                    fullLineItem("year-in-review") {
                        BrinkYearInReviewEntryCard(year, Modifier.padding(bottom = BrinkSpacing.space200)) { yearInReview = year }
                    }
                }
                if (!searching) fullLineItem("quick-access") {
                    // One section gap (32 dp) between the shortcuts and the shows; a tighter one under the switcher it labels.
                    Box(Modifier.padding(bottom = BrinkSpacing.space400)) {
                        BrinkLibraryShortcuts(state) { feedback(BrinkHaptic.Press); collection(it) }
                    }
                }
                fullLineItem("presentation") {
                    // A Material 3 Expressive connected (segmented) group across the content width: pill ends, tight
                    // inner corners, and the selected view morphs into a full pill.
                    val pillColors = monochromeColors(dark = MaterialTheme.colorScheme.onSurface == Color.White)
                    BrinkSegmentedChoices(BrinkLibraryPresentation.entries, presentation,
                        Modifier.padding(bottom = BrinkSpacing.space300), colorScheme = pillColors,
                        label = { stringResource(it.titleRes()) }) { activePresentation = it }
                }
                when {
                    followed.isEmpty() -> fullLineItem("no-follows") {
                        val height = if (emptyFolders) Modifier else Modifier.heightIn(min = emptyHeight)
                        CompositionLocalProvider(LocalBrinkPageBottomInset provides listChrome) {
                            EmptyCollection(stringResource(R.string.brink_library_no_follows), stringResource(R.string.brink_library_find_follows),
                                icon = BrinkSymbols.LibraryMusic, modifier = height, centerInList = true) {
                                BrinkEmptyAction(stringResource(R.string.brink_ui_find_podcasts_6701cc), BrinkSymbols.Search, discover)
                            }
                        }
                    }
                    !searching && matchingShows.isEmpty() && hidden.isNotEmpty() -> fullLineItem("caught-up") {
                        EmptyCollection(stringResource(R.string.brink_library_caught_up),
                            stringResource(R.string.brink_library_caught_up_detail), icon = BrinkSymbols.CheckCircle, centerInList = true) {
                            BrinkEmptyAction(stringResource(R.string.brink_library_show_played)) {
                                model.updateLibrarySettings { it.copy(hidePlayedPodcasts = false) }
                            }
                        }
                    }
                    presentation == BrinkLibraryPresentation.Folders && folderResults.isNotEmpty() ->
                        libraryFolderRows(folderResults, folderColumns, constrained, state.sharing, viewFolder, editFolder, shareFolder,
                            requestDelete = if (searching) null else { folder -> deleting = folder.key })
                    matchingShows.isNotEmpty() || matchingFolders.isNotEmpty() -> {
                        if (matchingFolders.isNotEmpty()) {
                            fullLineItem("folder-results-title") { LibrarySectionHeading(stringResource(R.string.brink_ui_folders_c4d6bb)) }
                            libraryFolderRows(matchingFolders, folderColumns, constrained, state.sharing, viewFolder, editFolder, shareFolder)
                        }
                        if (matchingFolders.isNotEmpty() && matchingShows.isNotEmpty()) {
                            fullLineItem("podcast-results-title") { LibrarySectionHeading(stringResource(R.string.brink_library_your_podcasts)) }
                        }
                        if (layout == BrinkLibraryLayout.List) {
                            items(matchingShows, key = { "show:${it.id}" }, contentType = { "library-row" }) { podcast ->
                                Box(Modifier.brinkAnimateGridItem(this)) {
                                    LibraryPodcastRow(podcast, showBadge, openShow)
                                }
                            }
                        } else libraryShowTiles(matchingShows, showBadge, openShow, anchorMoves)
                    }
                    else -> fullLineItem("no-matches") {
                        EmptyCollection(stringResource(R.string.brink_library_no_matches),
                            stringResource(R.string.brink_p12_library_search_catalog), icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                            // iPhone 12-12: a miss in the library offers the same words in the podcast catalog.
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                BrinkEmptyAction(stringResource(R.string.brink_p12_search_all_podcasts), BrinkSymbols.Search) {
                                    model.searchRemote(trimmedQuery, immediate = true); discover()
                                }
                                BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { query = "" }
                            }
                        }
                    }
                }
            }
        }
        if (showAdd) {
            if (presentation == BrinkLibraryPresentation.Folders) {
                BrinkCreateButton(stringResource(R.string.brink_ui_new_folder_cf28f4)) { editor = NEW_FOLDER }
            } else BrinkCreateButton(stringResource(R.string.brink_ui_find_podcasts_6701cc), discover)
        }
    }

    val share = folderFor(sharing)
    if (sharingAll || share != null) {
        BrinkPodcastListShareSheet(share?.shows ?: sorted, share?.name ?: stringResource(R.string.brink_library_your_podcasts),
            state, model) { sharing = null; sharingAll = false }
    }
    if (arrangingShows) BrinkLibraryShowOrderSheet(followed, settings, model) { arrangingShows = false }
    if (arrangingFolders) BrinkLibraryFolderOrderSheet(state.folders, model) { arrangingFolders = false }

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
                TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                    model.deleteFolder(delete.saved.id)
                    deleting = null
                    if (editor == delete.key) editor = null
                }) { Text(stringResource(R.string.brink_ui_delete_folder_39f35f)) }
            },
            dismissButton = {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { deleting = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
            })
    }
}

@Composable
private fun rememberHiddenLibraryShows(state: BrinkState, followed: List<Show>): Set<String> {
    val context = LocalContext.current.applicationContext
    val hiddenMemory = BrinkPageMemory.key("library:hidden")
    val hidden by produceState<Set<String>>(BrinkPageMemory.get(hiddenMemory) ?: emptySet(), state.librarySettings.hidePlayedPodcasts, followed,
        state.completed, state.archived, state.restoring, state.catalogVersion) {
        // Keep the last result while recomputing: clearing first showed every hidden show for a moment
        // and laid the grid out twice on each mark-played or catalogue change.
        if (!state.librarySettings.hidePlayedPodcasts || state.restoring) { value = BrinkPageMemory.remember(hiddenMemory, emptySet()); return@produceState }
        value = BrinkPageMemory.remember(hiddenMemory, withContext(Dispatchers.IO) {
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
        })
    }
    return hidden
}

@Composable
private fun LibrarySectionHeading(text: String) {
    Text(text, Modifier.padding(bottom = BrinkSpacing.space100).semantics { heading() }, style = MaterialTheme.typography.titleLargeEmphasized)
}

private fun LazyGridScope.fullLineItem(key: String, contentType: Any = key, content: @Composable () -> Unit) {
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = contentType) { content() }
}

private fun LazyGridScope.libraryShowTiles(
    shows: List<Show>,
    badge: @Composable (Show, Modifier) -> Unit,
    open: (String) -> Unit,
    anchorMoves: BrinkGridAnchorMoves,
    tileMenu: (@Composable (Show, dismiss: () -> Unit) -> Unit)? = null,
) {
    // Artwork-only tiles in a tight, even grid: no frame, no title. The title stays available to accessibility.
    items(shows, key = { "show:${it.id}" }, contentType = { "library-tile" }) { podcast ->
        var menu by remember { mutableStateOf(false) }
        Box(
            Modifier.brinkAnimateGridItem(this, anchorMoves).fillMaxWidth().aspectRatio(1f)
                .clip(RoundedCornerShape(BrinkPodcastTileCornerRadius))
                .then(if (tileMenu == null) Modifier.clickable(role = Role.Button) { open(podcast.id) }
                    else Modifier.combinedClickable(role = Role.Button, onLongClick = { menu = true }) { open(podcast.id) })
                .semantics(mergeDescendants = true) { contentDescription = podcast.title },
        ) {
            Cover(podcast.artwork, Modifier.brinkSharedShowArtwork(podcast.id).fillMaxSize(),
                artworkUrl = podcast.artworkUrl, cornerRadius = BrinkPodcastTileCornerRadius,
                decodeSizePx = BrinkArtworkSizing.LIBRARY_BUCKET)
            badge(podcast, Modifier.align(Alignment.TopEnd).padding(BrinkSpacing.space75))
            if (tileMenu != null && menu) BrinkMoreMenu(true, { menu = false }) { tileMenu(podcast) { menu = false } }
        }
    }
}

@Composable
private fun LibraryPodcastRow(podcast: Show, badge: @Composable (Show, Modifier) -> Unit, open: (String) -> Unit) {
    ListItem(content = { Text(podcast.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(podcast.publisher, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        onClick = { open(podcast.id) },
        leadingContent = {
            val decodeSizePx = with(LocalDensity.current) { 64.dp.roundToPx().coerceAtLeast(1) }
            Cover(podcast.artwork, modifier = Modifier.brinkSharedShowArtwork(podcast.id).brinkArtworkBorder(12.dp),
                size = 64.dp, artworkUrl = podcast.artworkUrl, cornerRadius = 10.dp, decodeSizePx = decodeSizePx)
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                badge(podcast, Modifier)
                Icon(BrinkSymbols.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background))
    HorizontalDivider(Modifier.padding(start = 84.dp), color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun BrinkLibraryBadgeView(text: String?, type: BrinkLibraryBadge, modifier: Modifier) {
    if (text == null) return
    val label = when (type) {
        BrinkLibraryBadge.Latest -> if (text == BrinkLibraryPolicy.NEW_BADGE) stringResource(R.string.brink_p15_lib_badge_new)
            else stringResource(R.string.brink_library_badge_latest)
        BrinkLibraryBadge.Unfinished -> stringResource(R.string.brink_library_badge_unfinished, text)
        BrinkLibraryBadge.Count -> stringResource(R.string.brink_library_badge_unplayed, text)
        BrinkLibraryBadge.Off -> return
    }
    Badge(modifier.semantics { contentDescription = label }, containerColor = MaterialTheme.colorScheme.inverseSurface,
        contentColor = MaterialTheme.colorScheme.inverseOnSurface) {
        if (text == BrinkLibraryPolicy.NEW_BADGE) Text(stringResource(R.string.brink_p15_lib_badge_new))
        else if (text.isNotEmpty()) Text(text)
    }
}

private data class BrinkLibraryShortcut(val collection: BrinkLibraryCollection, val count: Int)
private data class BrinkLibraryShortcutArt(val drawable: Int, val url: String)

@Composable
private fun BrinkLibraryShortcuts(state: BrinkState, open: (String) -> Unit) {
    val downloaded = remember(state.downloads) { state.downloads.values.count { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL } }
    val zone = ZoneId.systemDefault()
    val today = LocalDate.now(zone)
    val playedThisWeek = remember(state.history, today, zone) { BrinkProgressPolicy.historyThisWeekCount(state.history, today, zone) }
    val tiles = listOf(
        BrinkLibraryShortcut(BrinkLibraryCollection.Downloads, downloaded),
        BrinkLibraryShortcut(BrinkLibraryCollection.Liked, state.liked.size),
        BrinkLibraryShortcut(BrinkLibraryCollection.Bookmarks, state.bookmarks.size),
        BrinkLibraryShortcut(BrinkLibraryCollection.History, playedThisWeek))
    val context = LocalContext.current.applicationContext
    val device = rememberBrinkDeviceProfile()
    val artworkLimit = if (device.constrained) 1 else 3
    val candidates = remember(state.downloads, state.liked, state.bookmarks, state.history) {
        listOf(
            state.downloads.values.asSequence().filter { it.status == android.app.DownloadManager.STATUS_SUCCESSFUL }
                .map { it.episodeId }.take(9).toList(),
            state.liked.asSequence().take(9).toList(),
            state.bookmarks.asReversed().asSequence().take(20).map { it.episodeId }.distinct().take(9).toList(),
            state.history.asSequence().take(9).map { it.episodeId }.toList(),
        )
    }
    val epoch = BrinkStorage.restoreEpoch()
    val artworkMemory = BrinkPageMemory.key("library:shortcuts")
    val artwork by produceState(BrinkPageMemory.get(artworkMemory) ?: emptyList<List<BrinkLibraryShortcutArt>>(), candidates, artworkLimit, epoch, state.restoring) {
        // Keep the current covers until the new ones load, so tiles don't flash to their icon and back.
        if (state.restoring) { value = emptyList(); return@produceState }
        value = BrinkPageMemory.remember(artworkMemory, kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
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
        })
    }
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = BrinkSpacing.space100
        val minimumTile = 132.dp * fontScale
        val columns = when {
            fontScale >= 1.5f || maxWidth < minimumTile * 2 + gap -> 1
            maxWidth >= minimumTile * 4 + gap * 3 -> 4
            else -> 2
        }
        val shaped = columns > 1
        val compact = shaped && (maxWidth - gap * (columns - 1)) / columns < 152.dp
        Column(verticalArrangement = Arrangement.spacedBy(gap)) {
            tiles.chunked(columns).forEachIndexed { row, group ->
                Row(
                    if (shaped) Modifier.fillMaxWidth() else Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(gap),
                ) {
                    group.forEachIndexed { column, tile ->
                        val collection = tile.collection
                        val art = if (collection == BrinkLibraryCollection.History && state.history.isEmpty()) emptyList()
                            else artwork.getOrNull(row * columns + column).orEmpty()
                        val count = when (collection) {
                            BrinkLibraryCollection.Downloads -> if (tile.count == 0)
                                stringResource(R.string.brink_shortcut_no_downloads)
                            else pluralStringResource(R.plurals.brink_queue_episodes, tile.count, tile.count)
                            BrinkLibraryCollection.Liked -> if (tile.count == 0)
                                stringResource(R.string.brink_shortcut_no_likes)
                            else pluralStringResource(R.plurals.brink_shortcut_items, tile.count, tile.count)
                            BrinkLibraryCollection.Bookmarks -> if (tile.count == 0)
                                stringResource(R.string.brink_shortcut_no_bookmarks)
                            else pluralStringResource(R.plurals.brink_shortcut_moments, tile.count, tile.count)
                            BrinkLibraryCollection.History -> if (state.history.isEmpty())
                                stringResource(R.string.brink_history_no_episodes)
                            else if (tile.count == 0) stringResource(R.string.brink_p15_lib_nothing_this_week)
                            else stringResource(R.string.brink_collection_count_and_detail,
                                pluralStringResource(R.plurals.brink_queue_episodes, tile.count, tile.count),
                                stringResource(R.string.brink_home_filter_this_week))
                        }
                        val (panel, ink) = brinkPastelPair(collection.accent)
                        val shape = if (shaped) collection.shape.toShape() else MaterialTheme.shapes.extraLarge
                        val tileModifier = Modifier.weight(1f).then(
                            if (shaped) Modifier.aspectRatio(1f) else Modifier.fillMaxHeight().heightIn(min = 144.dp)
                        )
                        Surface(onClick = { open(collection.title) }, shape = shape, color = panel, contentColor = ink,
                            modifier = tileModifier) {
                            Column(
                                if (shaped) Modifier.brinkFractionalInset(collection.textInset, if (compact) 20.dp else 24.dp)
                                    .padding(vertical = BrinkSpacing.space100)
                                else Modifier.padding(BrinkSpacing.space200),
                                verticalArrangement = if (shaped) Arrangement.Center else Arrangement.SpaceBetween,
                                horizontalAlignment = if (shaped) Alignment.CenterHorizontally else Alignment.Start,
                            ) {
                                BrinkLibraryArtworkBadge(collection, art, centered = shaped, compact = compact)
                                Spacer(Modifier.height(if (shaped) BrinkSpacing.space50 else BrinkSpacing.space100))
                                val textAlign = if (shaped) TextAlign.Center else TextAlign.Start
                                Text(brinkUiLabel(collection.title), textAlign = textAlign,
                                    style = if (shaped && compact) MaterialTheme.typography.titleSmallEmphasized
                                        else MaterialTheme.typography.titleMediumEmphasized,
                                    maxLines = if (shaped) 2 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
                                Text(count, style = MaterialTheme.typography.bodySmall, textAlign = textAlign,
                                    color = ink.copy(alpha = .8f), maxLines = if (shaped) 2 else Int.MAX_VALUE,
                                    overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkLibraryArtworkBadge(
    collection: BrinkLibraryCollection,
    artwork: List<BrinkLibraryShortcutArt>,
    centered: Boolean,
    compact: Boolean,
) {
    val cover = if (compact) 30.dp else 38.dp
    val step = if (compact) 11.dp else 14.dp
    val width = cover + step * (artwork.size - 1).coerceAtLeast(0)
    Box(Modifier.width(if (artwork.isEmpty()) 44.dp else width).height(if (compact) 36.dp else 48.dp),
        contentAlignment = if (centered && artwork.isEmpty()) Alignment.Center else Alignment.CenterStart) {
        if (artwork.isEmpty()) {
            if (centered) Icon(collection.icon, contentDescription = null, Modifier.size(if (compact) 24.dp else 28.dp))
            else {
                val (badge, ink) = brinkPastelPair(collection.accent + 1)
                BrinkShapedIcon(collection.icon, collection.shape, badge, ink, size = 44.dp)
            }
        } else artwork.asReversed().forEachIndexed { layer, art ->
            val depth = artwork.lastIndex - layer
            val tilt = when (depth) { 1 -> 5f; 2 -> -7f; else -> -3f }
            Cover(art.drawable, artworkUrl = art.url, size = cover, cornerRadius = 9.dp,
                modifier = Modifier.offset(x = step * depth).rotate(tilt)
                    .then(if (depth == 0 && artwork.size > 1) Modifier.brinkArtworkBorder(9.dp, 1.dp) else Modifier))
        }
    }
}
