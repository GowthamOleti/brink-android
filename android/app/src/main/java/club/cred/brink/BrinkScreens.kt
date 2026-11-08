@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.os.Build
import club.cred.brink.thirdparty.PocketPodcastRow
import club.cred.brink.thirdparty.PocketShowHeader
import club.cred.brink.thirdparty.PocketPodcastGrid
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import android.app.DownloadManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import kotlinx.coroutines.launch
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp

@Composable
internal fun HomeScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, queue: () -> Unit, discover: () -> Unit) {
    BrinkInboxHome(state, model, play, show, queue, discover)
}

@Composable
internal fun ShowRow(show: Show, onShow: (String) -> Unit) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    PocketPodcastRow(title = show.title, author = show.publisher,
        artwork = { Cover(show.artwork, size = 56.dp, artworkUrl = show.artworkUrl) },
        onClick = { haptic(false); onShow(show.id) })
}

@Composable
internal fun LibraryScreen(state: BrinkState, model: BrinkViewModel, collection: (String) -> Unit, show: (String) -> Unit) {
    BrinkLibraryContent(state, model, collection, show)
}

private data class BrinkSearchPresentation(val query: String? = null, val category: String = "", val results: BrinkSearchResults = BrinkSearchResults())

@Composable
internal fun SearchScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, onClose: () -> Unit) {
    val input = rememberTextFieldState(initialText = state.searchQuery)
    val searchState = rememberSearchBarState(initialValue = SearchBarValue.Expanded)
    val keyboard = LocalSoftwareKeyboardController.current
    var category by rememberSaveable { mutableStateOf("All") }
    var addingFeed by rememberSaveable { mutableStateOf(false) }
    var feedUrl by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) { model.loadDiscover() }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val query = input.text.toString().trim()
    LaunchedEffect(query) { model.searchRemote(query) }
    val remote = state.searchShows.takeIf { state.searchQuery == BrinkSearchPolicy.requestKey(query) }.orEmpty()
    val derived by produceState(BrinkSearchPresentation(), query, category, state.shows, state.followed, remote, state.discoveryShows) {
        value = BrinkSearchPresentation(query, category, deriveBrinkSearchResults(query, category, state.shows, state.followed, remote, state.discoveryShows))
    }
    val ready = derived.query == query && derived.category == category
    val shows = if (ready) derived.results.shows else emptyList()
    val episodes = if (ready) derived.results.episodes else emptyList()
    var leavingForResult by remember { mutableStateOf(false) }
    val latestClose by rememberUpdatedState(onClose)
    DisposableEffect(Unit) { onDispose { model.stopSearch() } }
    LaunchedEffect(searchState.currentValue, addingFeed) {
        if (searchState.currentValue == SearchBarValue.Collapsed && !addingFeed && !leavingForResult) latestClose()
    }
    val scope = rememberCoroutineScope()
    val closeSearch: () -> Unit = { keyboard?.hide(); scope.launch { searchState.animateToCollapsed() } }
    val openShow: (String) -> Unit = { leavingForResult = true; model.stopSearch(); closeSearch(); show(it) }
    val playResult: (Episode) -> Unit = { leavingForResult = true; model.stopSearch(); closeSearch(); play(it) }
    val inputField: @Composable () -> Unit = {
        SearchBarDefaults.InputField(textFieldState = input, searchBarState = searchState,
            onSearch = { model.searchRemote(query, immediate = true); keyboard?.hide() },
            placeholder = { Text("Show, host, guest, or topic") },
            leadingIcon = {
                if (searchState.currentValue == SearchBarValue.Expanded) {
                    IconButton(onClick = { haptic(false); closeSearch() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Close search")
                    }
                } else Icon(Icons.Default.Search, null)
            },
            trailingIcon = {
                if (input.text.isNotEmpty()) IconButton(onClick = {
                    haptic(false); input.edit { replace(0, length, "") }
                }) { Icon(Icons.Default.Close, "Clear search") }
            })
    }
    val results: LazyListScope.() -> Unit = {
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp, vertical = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("All", "Technology", "Business", "News")) { item ->
                    FilledTonalToggleButton(checked = category == item, onCheckedChange = { feedback(BrinkHaptic.Selection); category = item }) { Text(item) }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text(if (query.isEmpty()) "Discover podcasts" else "Shows and episodes", style = MaterialTheme.typography.titleMedium)
                TextButton(onClick = { haptic(false); closeSearch(); addingFeed = true }) { Icon(Icons.Default.AddLink, null); Text("RSS feed") }
            }
        }
        val failure = if (query.isEmpty()) state.discoveryError else state.searchError
        if (failure != null) item {
            ListItem(content = { Text("Online results unavailable") }, supportingContent = { Text(failure) },
                trailingContent = { ActionIcon(Icons.Default.Refresh, "Retry online search") {
                    if (query.isEmpty()) model.loadDiscover(force = true) else model.searchRemote(query, immediate = true)
                } })
        }
        if (state.searching || state.discovering || !ready) item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BrinkLoadingIndicator() } }
        item { Text("Search live podcasts and your library", Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (shows.isNotEmpty()) item { SectionHeading(if (query.isEmpty()) "Browse shows" else "Shows") }
        items(shows, key = { "show-${it.id}" }) { ShowRow(it, openShow) }
        if (episodes.isNotEmpty()) item { SectionHeading("Episodes", "${episodes.size} results") }
        items(episodes, key = { it.id }) { episode ->
            EpisodeRow(episode, state, { playResult(episode) }, { openShow(episode.showId) }, { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model)
        }
        if (ready && !state.searching && !state.discovering && shows.isEmpty() && episodes.isEmpty() && failure == null) item { EmptyCollection("No results", "Try another show, guest, or topic.", Icons.Default.Search) }
    }
    Column(Modifier.fillMaxSize().padding(top = LocalBrinkPageTopInset.current)) {
        SearchBar(state = searchState, inputField = inputField,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = LocalBrinkPageBottomInset.current + 24.dp), content = results)
    }
    ExpandedFullScreenSearchBar(state = searchState, inputField = inputField) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBrinkPageBottomInset.current + 24.dp), content = results)
    }
    if (addingFeed) AlertDialog(onDismissRequest = { addingFeed = false }, title = { Text("Follow an RSS feed") },
        text = { OutlinedTextField(value = feedUrl, onValueChange = { feedUrl = it }, label = { Text("https://…") }, singleLine = true) },
        confirmButton = { TextButton(enabled = feedUrl.startsWith("https://"), onClick = { haptic(true); model.addFeed(feedUrl); addingFeed = false; feedUrl = "" }) { Text("Follow") } },
        dismissButton = { TextButton(onClick = { addingFeed = false }) { Text("Cancel") } })
}

@Composable
internal fun ShowScreen(show: Show, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit) {
    var filter by rememberSaveable(show.id) { mutableStateOf("Episodes") }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    var showActions by remember(show.id) { mutableStateOf(false) }
    var archivePlayedConfirmation by rememberSaveable(show.id) { mutableStateOf(false) }
    var markAllConfirmation by rememberSaveable(show.id) { mutableStateOf(false) }
    var requested by remember(show.id) { mutableStateOf(false) }
    LaunchedEffect(show.id) { model.openShow(show.id); requested = true }
    val loading = !requested || show.id in state.loadingShows
    val loadError = state.showLoadErrors[show.id]
    val showPreferences = state.showPreferences[show.id] ?: BrinkShowPreferences()
    val relevantResumes = if (filter == "In progress") state.resumes else emptyMap()
    val episodes = remember(show.episodes, filter, state.archived, state.liked, state.completed, relevantResumes, showPreferences.sortOrder, showPreferences.includeCompleted) {
        show.episodes.filter { episode -> if (filter == "Archived") episode.id in state.archived else episode.id !in state.archived && (showPreferences.includeCompleted || episode.id !in state.completed) }.filter { when (filter) {
            "Liked" -> it.id in state.liked
            "In progress" -> it.id !in state.completed && (state.resumes[it.id]?.positionMs ?: 0) > 0
            else -> true
        } }.let { if (showPreferences.sortOrder == BrinkShowSortOrder.Oldest) it.sortedBy { episode -> episode.publishedAt } else it.sortedByDescending { episode -> episode.publishedAt } }
    }
    var visibleCount by rememberSaveable(show.id, filter, showPreferences.sortOrder, showPreferences.includeCompleted) { mutableIntStateOf(BrinkEpisodePaging.PAGE_SIZE) }
    val listState = rememberLazyListState()
    var previousFilter by rememberSaveable(show.id) { mutableStateOf(filter) }
    val page = remember(episodes, visibleCount) { episodes.take(visibleCount) }
    val selection = rememberBrinkEpisodeSelection("show:${show.id}:$filter:${showPreferences.sortOrder}:${showPreferences.includeCompleted}")
    val shownIds = remember(page) { page.map { it.id } }
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    LaunchedEffect(filter) {
        if (previousFilter != filter) { listState.scrollToItem(0); previousFilter = filter }
    }
    LaunchedEffect(show.id, filter, episodes.size, listState) {
        snapshotFlow {
            val layout = listState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.collect { (lastVisible, renderedCount) ->
            if (visibleCount < episodes.size && BrinkEpisodePaging.nearEnd(lastVisible, renderedCount)) {
                visibleCount = BrinkEpisodePaging.next(visibleCount, episodes.size)
            }
        }
    }
    Column(Modifier.fillMaxSize()) {
    if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
        BrinkBulkSelectionBar(selection, state, model, shownIds)
    }
    LazyColumn(Modifier.weight(1f), state = listState, contentPadding = PaddingValues(top = if (selection.active) 0.dp else LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item {
            PocketShowHeader(title = show.title, author = show.publisher, category = show.category, description = show.description,
                artwork = { size -> Cover(show.artwork, size = size, artworkUrl = show.artworkUrl, elevation = BrinkElevation.level5) },
                actions = { BrinkShowHeaderActions(show, state, model, play) })
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("Episodes", "In progress", "Liked", "Archived")) { option ->
                    FilledTonalToggleButton(checked = filter == option, onCheckedChange = { feedback(BrinkHaptic.Selection); filter = option }) { Text(option) }
                }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (loading && show.episodes.isEmpty()) "Loading episodes…" else "${episodes.size} episodes", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!selection.active) BrinkIconActionGroup(listOf(
                    BrinkIconAction(Icons.Default.Checklist, "Select episodes", !state.bulkWorking && !state.restoring && episodes.isNotEmpty()) {
                        feedback(BrinkHaptic.Selection); selection.start()
                    },
                    BrinkIconAction(Icons.Default.MoreVert, "Show actions", !state.bulkWorking && !state.restoring && !state.loadFailed) {
                        feedback(BrinkHaptic.Press); showActions = true
                    },
                )) {
                    DropdownMenu(expanded = showActions, onDismissRequest = { showActions = false }) {
                        DropdownMenuItem(text = { Text("Archive all played episodes…") }, enabled = show.episodes.isNotEmpty(),
                            leadingIcon = { Icon(Icons.Default.Archive, null) },
                            onClick = { showActions = false; archivePlayedConfirmation = true })
                        DropdownMenuItem(text = { Text("Unarchive all episodes") }, enabled = show.episodes.isNotEmpty(),
                            leadingIcon = { Icon(Icons.Default.Unarchive, null) },
                            onClick = { feedback(BrinkHaptic.Confirm); showActions = false; selection.clear(); model.archiveShow(show.id, false) })
                        DropdownMenuItem(text = { Text("Mark all as listened") }, enabled = show.episodes.isNotEmpty(),
                            leadingIcon = { Icon(Icons.Default.DoneAll, null) },
                            onClick = { showActions = false; markAllConfirmation = true })
                    }
                }
                if (loading) BrinkLoadingIndicator(Modifier.size(32.dp))
            }
        }
        if (loadError != null) item(key = "refresh-error") {
            Surface(Modifier.fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                ListItem(content = { Text(if (show.episodes.isEmpty()) "Couldn't load episodes" else "Couldn't refresh episodes") },
                    supportingContent = { Text(loadError, maxLines = 3) },
                    trailingContent = { ActionIcon(Icons.Default.Refresh, "Retry loading episodes") { model.refreshShow(show.id) } },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
            }
        }
        items(page, key = { it.id }, contentType = { "episode" }) { episode ->
            Column {
                EpisodeRow(episode, state, { play(episode) }, {}, { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
            }
        }
        if (visibleCount < episodes.size) item(key = "load-more") {
            TextButton(onClick = { haptic(false); visibleCount = BrinkEpisodePaging.next(visibleCount, episodes.size) },
                modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("Load more episodes · ${page.size} of ${episodes.size}") }
        }
        if (episodes.isEmpty()) item {
            if (loading) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            } else if (loadError == null || show.episodes.isNotEmpty()) Column {
                EmptyCollection("Nothing here yet", when (filter) {
                    "Archived" -> "Archived episodes appear here. Unarchive an episode to restore it to your feed."
                    "Liked" -> "Like an episode to find it here."
                    "In progress" -> "Start listening to see your current episode here."
                    else -> "No episodes are available. Try refreshing the show."
                })
                if (show.feedUrl.isNotBlank()) TextButton(onClick = { model.refreshShow(show.id) }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text("Refresh show") }
            }
        }
    }
    }
    if (archivePlayedConfirmation) AlertDialog(onDismissRequest = { archivePlayedConfirmation = false },
        title = { Text("Archive all played episodes?") },
        text = { Text("Archive every played episode in ${show.title}’s saved catalogue, including episodes hidden by filters or not yet shown. Offline copies and pending queue entries are removed. The current episode, likes, bookmarks and listening history are kept.") },
        confirmButton = { TextButton(enabled = !state.bulkWorking && !state.restoring && !state.loadFailed, onClick = {
            feedback(BrinkHaptic.Confirm); archivePlayedConfirmation = false; selection.clear(); model.archiveShow(show.id, true, playedOnly = true)
        }) { Text("Archive played episodes") } },
        dismissButton = { TextButton(onClick = { archivePlayedConfirmation = false }) { Text("Cancel") } })
    if (markAllConfirmation) AlertDialog(onDismissRequest = { markAllConfirmation = false },
        title = { Text("Mark all episodes as listened?") },
        text = { Text("This marks every episode in ${show.title}’s saved catalogue, including episodes hidden by filters or not yet shown. Downloads, bookmarks and listening history are kept.") },
        confirmButton = { TextButton(enabled = !state.bulkWorking && !state.restoring && !state.loadFailed, onClick = {
            feedback(BrinkHaptic.Confirm); markAllConfirmation = false; selection.clear(); model.markAllListened(show.id)
        }) { Text("Mark all as listened") } },
        dismissButton = { TextButton(onClick = { markAllConfirmation = false }) { Text("Cancel") } })
}

@Composable
internal fun CollectionScreen(title: String, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit) {
    when (title) {
        "Downloads" -> BrinkDownloadsScreen(state, model, play, show)
        "Bookmarks" -> BrinkBookmarksScreen(state, model, play, show)
        "Up Next" -> BrinkUpNext(state, model, play, show)
        "Playlists" -> PlaylistsScreen(state, model, play, show)
        else -> BrinkSavedEpisodeCollection(title, state, model, play, show)
    }
}

@Composable
internal fun SettingsScreen(state: BrinkState, model: BrinkViewModel, onBackup: () -> Unit) {
    var legal by rememberSaveable { mutableStateOf(false) }
    if (legal) {
        androidx.activity.compose.BackHandler { legal = false }
        BrinkOpenSourceScreen { legal = false }
        return
    }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(top = LocalBrinkPageTopInset.current + 24.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Make Brink yours", style = MaterialTheme.typography.headlineMedium)
        Card {
            ListItem(headlineContent = { Text("Haptic feedback") }, supportingContent = { Text("Feel selections, playback, and saved moments") },
                leadingContent = { Icon(Icons.Default.Vibration, null) }, trailingContent = {
                    Switch(checked = state.haptics, onCheckedChange = { feedback(if (it) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff); model.haptics(it) })
                })

        }
        Card {
            ListItem(headlineContent = { Text("Skip silence") }, supportingContent = { Text("Shorten silent pauses while listening") }, trailingContent = {
                Switch(checked = state.skipSilence, onCheckedChange = { feedback(if (it) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff); model.skipSilence(it) })
            })
            ListItem(headlineContent = { Text("Voice boost") }, supportingContent = { Text("Boost speech where the device supports it") }, trailingContent = {
                Switch(checked = state.volumeBoost, onCheckedChange = { feedback(if (it) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff); model.volumeBoost(it) })
            })
            ListItem(headlineContent = { Text("Downloads on mobile data") }, supportingContent = { Text("Applies to new downloads") }, trailingContent = {
                Switch(checked = state.meteredDownloads, onCheckedChange = { feedback(if (it) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff); model.meteredDownloads(it) })
            })
        }
        BrinkDownloadAutomationSettingsCard(state.downloadAutomation, model::updateDownloadAutomation, state.playlists.map { "manual:${it.id}" to it.name } + state.smartPlaylists.map { "smart:${it.id}" to it.name })
        BrinkArchiveSettingsCard(state, model)
        OutlinedButton(onClick = { feedback(BrinkHaptic.Press); onBackup() }, modifier = Modifier.fillMaxWidth()) { Text("Library Backup · Google Drive") }
        OutlinedButton(onClick = { feedback(BrinkHaptic.Press); legal = true }, modifier = Modifier.fillMaxWidth()) { Text("Open source licenses") }
        Text("Brink for Android", style = MaterialTheme.typography.titleLarge)
        Text("Native Material 3 Expressive · 0.1.0", style = MaterialTheme.typography.bodyMedium)
        Text("Discover and follow podcasts, listen offline, and keep your moments, playlists, and history. Your library is stored on this device. Use Library Backup to save to Google Drive or restore on another Android phone.",
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
