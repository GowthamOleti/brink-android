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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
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
internal fun HomeScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, queue: () -> Unit, discover: () -> Unit, openEpisode: (String) -> Unit) {
    BrinkInboxHome(state, model, play, show, queue, discover, openEpisode)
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
internal fun SearchScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, onClose: () -> Unit,
    openEpisode: (String) -> Unit = {}) {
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
    // Keep the previous results on screen while the next keystroke computes; blanking them
    // tears down and rebuilds every visible row on each key. The spinner marks them as stale.
    val shows = derived.results.shows
    val episodes = derived.results.episodes
    var leavingForResult by remember { mutableStateOf(false) }
    val latestClose by rememberUpdatedState(onClose)
    DisposableEffect(Unit) { onDispose { model.stopSearch(); BrinkSearchPolicy.clearIndex() } }
    LaunchedEffect(searchState.currentValue, addingFeed) {
        if (searchState.currentValue == SearchBarValue.Collapsed && !addingFeed && !leavingForResult) latestClose()
    }
    val scope = rememberCoroutineScope()
    val closeSearch: () -> Unit = { keyboard?.hide(); scope.launch { searchState.animateToCollapsed() } }
    val openShow: (String) -> Unit = { model.recordSearch(query); leavingForResult = true; model.stopSearch(); closeSearch(); show(it) }
    val directoryEpisodes = remember(state.searchEpisodes, state.searchQuery, query, episodes, category) {
        if (state.searchQuery == BrinkSearchPolicy.requestKey(query)) BrinkRemoteEpisodes.visible(state.searchEpisodes, episodes, category) else emptyList() }
    val openDirectoryEpisode: (BrinkRemoteEpisode) -> Unit = { row -> model.recordSearch(query); leavingForResult = true; model.stopSearch(); closeSearch()
        model.openRemoteEpisode(row, openEpisode) }
    val playResult: (Episode) -> Unit = { model.recordSearch(query); leavingForResult = true; model.stopSearch(); closeSearch(); play(it) }
    var clearingHistory by remember { mutableStateOf(false) }
    val inputField: @Composable () -> Unit = {
        SearchBarDefaults.InputField(textFieldState = input, searchBarState = searchState,
            onSearch = { model.searchRemote(query, immediate = true); model.recordSearch(query); keyboard?.hide() },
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
        if (query.isEmpty() && state.searchHistory.isNotEmpty()) {
            item(key = "recent-heading") { Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Recent searches", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { clearingHistory = true }) { Text("Clear all") }
            } }
            items(state.searchHistory, key = { "recent:$it" }) { term ->
                ListItem(onClick = { feedback(BrinkHaptic.Selection); input.edit { replace(0, length, term) } },
                    content = { Text(term, maxLines = 1) }, leadingContent = { Icon(Icons.Default.History, null) },
                    trailingContent = { IconButton(onClick = { model.removeSearch(term) }) { Icon(Icons.Default.Close, "Remove $term from recent searches") } })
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
        if (query.isNotEmpty() && directoryEpisodes.isNotEmpty()) item { SectionHeading("Episodes from all podcasts", "${directoryEpisodes.size} results") }
        if (query.isNotEmpty()) items(directoryEpisodes, key = { "directory:" + it.feedUrl + "|" + it.guid.ifBlank { it.audio } }) { row ->
            val details = listOfNotNull(row.showTitle.ifBlank { null },
                row.publishedAt.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
                row.durationMs.takeIf { it > 0 }?.let(::brinkDuration)).joinToString(" · ")
            ListItem(onClick = { feedback(BrinkHaptic.Press); openDirectoryEpisode(row) },
                content = { Text(row.title, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                supportingContent = { Text(details, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                leadingContent = { Cover(R.drawable.brink_podcast_placeholder, size = 48.dp, artworkUrl = row.artworkUrl, label = row.showTitle) })
        }
        if (ready && !state.searching && !state.discovering && shows.isEmpty() && episodes.isEmpty() && directoryEpisodes.isEmpty() && failure == null) item { EmptyCollection("No results", "Try another show, guest, or topic.", Icons.Default.Search) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = LocalBrinkPageTopInset.current,
        bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item(key = "search-input") {
            SearchBar(state = searchState, inputField = inputField,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        }
        // The expanded full-screen bar below already composes the results; never build them twice.
        if (searchState.currentValue != SearchBarValue.Expanded) results()
    }
    ExpandedFullScreenSearchBar(state = searchState, inputField = inputField) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBrinkPageBottomInset.current + 24.dp), content = results)
    }
    if (clearingHistory) AlertDialog(onDismissRequest = { clearingHistory = false }, title = { Text("Clear recent searches?") },
        text = { Text("Your search history on this phone will be removed.") },
        confirmButton = { TextButton(onClick = { clearingHistory = false; model.clearSearchHistory() }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { clearingHistory = false }) { Text("Cancel") } })
    if (addingFeed) AlertDialog(onDismissRequest = { addingFeed = false }, title = { Text("Follow an RSS feed") },
        text = { OutlinedTextField(value = feedUrl, onValueChange = { feedUrl = it }, label = { Text("https://…") }, singleLine = true) },
        confirmButton = { TextButton(enabled = feedUrl.startsWith("https://"), onClick = { haptic(true); model.addFeed(feedUrl); addingFeed = false; feedUrl = "" }) { Text("Follow") } },
        dismissButton = { TextButton(onClick = { addingFeed = false }) { Text("Cancel") } })
}

@Composable
internal fun ShowScreen(show: Show, state: BrinkState, model: BrinkViewModel, openShow: (String) -> Unit = {}, play: (Episode) -> Unit) {
    var filter by rememberSaveable(show.id) { mutableStateOf("Episodes") }
    var showArchived by rememberSaveable(show.id) { mutableStateOf(state.librarySettings.showArchived) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    var requested by remember(show.id) { mutableStateOf(false) }
    LaunchedEffect(show.id) { model.openShow(show.id); requested = true }
    val loading = !requested || show.id in state.loadingShows
    val loadError = state.showLoadErrors[show.id]
    val episodePage = rememberBrinkShowEpisodes(show, filter, state, model, includeArchived = showArchived)
    val page = episodePage.episodes
    val listState = rememberLazyListState()
    var previousFilter by rememberSaveable(show.id) { mutableStateOf(filter) }
    val selection = rememberBrinkEpisodeSelection("show:${show.id}:$filter:${episodePage.display}")
    val shownIds = remember(page) { page.map { it.id } }
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    LaunchedEffect(filter) {
        if (previousFilter != filter) { listState.scrollToItem(0); previousFilter = filter }
    }
    LaunchedEffect(show.id, filter, page.size, episodePage.hasMore, episodePage.loading, listState) {
        snapshotFlow {
            val layout = listState.layoutInfo
            (layout.visibleItemsInfo.lastOrNull()?.index ?: -1) to layout.totalItemsCount
        }.collect { (lastVisible, renderedCount) ->
            if (!episodePage.loading && episodePage.hasMore && BrinkEpisodePaging.nearEnd(lastVisible, renderedCount)) episodePage.more()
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
        if (show.link.isNotEmpty() || show.fundingUrl.isNotEmpty() || show.podroll.isNotEmpty()) item(key = "show-links") {
            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun open(url: String) = runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                    if (show.link.isNotEmpty()) item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); open(show.link) }, label = { Text("Website") },
                        leadingIcon = { Icon(Icons.Default.Language, null, Modifier.size(18.dp)) }) }
                    if (show.fundingUrl.isNotEmpty()) item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); open(show.fundingUrl) }, label = { Text("Support") },
                        leadingIcon = { Icon(Icons.Default.VolunteerActivism, null, Modifier.size(18.dp)) }) }
                }
                if (show.podroll.isNotEmpty()) {
                    Text("Recommended by this show", Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleSmall)
                    LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(show.podroll, key = { it.feedUrl }) { pick ->
                            BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); model.openFeed(pick.feedUrl, openShow) },
                                label = { Text(pick.title.ifBlank { android.net.Uri.parse(pick.feedUrl).host ?: "Podcast" }, maxLines = 1) },
                                leadingIcon = { Icon(Icons.Default.Podcasts, null, Modifier.size(18.dp)) })
                        }
                    }
                }
            }
        }
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("Episodes", "In progress", "Liked", "Completed", "Archived")) { option ->
                    BrinkSelectionChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) })
                }
                if (filter == "Episodes") item { BrinkSelectionChip(selected = showArchived, onClick = { feedback(BrinkHaptic.Selection); showArchived = !showArchived },
                    label = { Text("Show archived") }, leadingIcon = { Icon(Icons.Default.Inventory2, null, Modifier.size(18.dp)) }) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (episodePage.loading && page.isEmpty()) "Loading episodes…" else "${episodePage.total} episodes", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!selection.active) TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() },
                    enabled = !state.bulkWorking && !state.restoring && page.isNotEmpty()) { Text("Select") }
                if (loading || episodePage.loading) BrinkLoadingIndicator(Modifier.size(32.dp))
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
        if (episodePage.error != null) item(key = "episode-query-error") {
            Column(Modifier.padding(24.dp)) {
                Text(episodePage.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = episodePage.retry) { Text("Retry loading episodes") }
            }
        }
        var previousGroup: String? = null
        episodePage.pages.forEachIndexed { pageIndex, result ->
            result.groups.forEach { group ->
                if (group.label != null && group.key != previousGroup) item(key = "group:$pageIndex:${group.key}") {
                    Text(group.label, Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
                }
                previousGroup = group.key
                items(group.episodes, key = { it.id }, contentType = { "episode" }) { episode ->
                    EpisodeRow(episode, state, { play(episode) }, {}, { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
                }
            }
        }
        if (episodePage.hasMore) item(key = "load-more") {
            TextButton(onClick = { haptic(false); episodePage.more() }, enabled = !episodePage.loading,
                modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("Load more episodes · ${page.size} of ${episodePage.total}") }
        }
        if (page.isEmpty() && episodePage.error == null) item {
            if (loading || episodePage.loading) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            } else if (loadError == null || show.episodes.isNotEmpty()) Column {
                EmptyCollection("Nothing here yet", when (filter) {
                    "Completed" -> "Episodes you finish or mark as listened appear here, including archived episodes."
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

}

@Composable
internal fun CollectionScreen(title: String, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit,
    playFrom: ((Episode, BrinkAutoPlaySource) -> Unit)? = null) {
    when (title) {
        "Downloads" -> BrinkDownloadsScreen(state, model, play, show)
        "Bookmarks" -> BrinkBookmarksScreen(state, model, play, show)
        "Up Next" -> BrinkUpNext(state, model, play, show, openEpisode)
        "Playlists" -> PlaylistsScreen(state, model, play, show, playFrom)
        else -> BrinkSavedEpisodeCollection(title, state, model, play, show)
    }
}

@Composable
internal fun SettingsScreen(state: BrinkState, model: BrinkViewModel, onBackup: () -> Unit, onImportOpml: () -> Unit = {}, onRestore: () -> Unit = {}) {
    var legal by rememberSaveable { mutableStateOf(false) }
    if (legal) {
        androidx.activity.compose.BackHandler { legal = false }
        BrinkOpenSourceScreen { legal = false }
        return
    }
    // Pocket Casts layout: one list of categories; each opens its own page.
    var page by rememberSaveable { mutableStateOf<String?>(null) }
    androidx.activity.compose.BackHandler(page != null) { page = null }
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
    var playback by rememberSaveable { mutableStateOf(false) }
    var playlists by rememberSaveable { mutableStateOf(false) }
    var repairDownloads by rememberSaveable { mutableStateOf(false) }
    val automation = state.downloadAutomation
    val feedback = LocalBrinkFeedback.current
    val playlistOptions = state.playlists.map { "manual:${it.id}" to it.name } + state.smartPlaylists.map { "smart:${it.id}" to it.name }
    val current = BrinkSettingsCategory.entries.firstOrNull { it.name == page }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp,
        top = LocalBrinkPageTopInset.current + 16.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        if (current == null) {
            item { Text("Settings", style = MaterialTheme.typography.headlineLargeEmphasized, modifier = Modifier.padding(bottom = 20.dp)) }
            // Expressive segmented groups; each category icon sits in a tonal circle that cycles container roles.
            BrinkSettingsCategory.groups.forEachIndexed { group, categories ->
                item(key = "settings-group-$group") {
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
                        categories.forEach { category ->
                            val (container, content) = brinkPastelPair(category.ordinal)
                            ListItem(onClick = { feedback(BrinkHaptic.Press); page = category.name },
                                content = { Text(category.title) }, supportingContent = { Text(category.summary, maxLines = 1) },
                                leadingContent = { BrinkShapedIcon(category.icon, MaterialShapes.Circle, container, content, size = 40.dp) },
                                trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                                modifier = Modifier.heightIn(min = 72.dp),
                                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer))
                        }
                    }
                }
            }
            item {
                Text("Your library is stored on this device. Save a backup in Google Drive to recover it on another Android phone.",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
            }
            return@LazyColumn
        }
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                ActionIcon(Icons.AutoMirrored.Filled.ArrowBack, "Back to settings") { page = null }
                Text(current.title, style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.padding(start = 8.dp))
            }
        }
        when (current) {
            BrinkSettingsCategory.General -> {
                item { BrinkSettingsSection("Playback", "Applied to podcasts without custom settings") {
                    BrinkSettingsAction("Speed and effects", "${brinkPlaybackSpeedLabel(state.playbackSettings.speed)} · Trim silence: ${brinkTrimModeLabel(state.playbackSettings.trimMode)}",
                        Icons.Default.Tune, enabled) { playback = true }
                    BrinkSettingsSwitch("Skip silence", "Shorten silent pauses while listening", state.playbackSettings.skipSilence, enabled, model::skipSilence)
                    BrinkSettingsSwitch("Voice boost", "Make quieter voices easier to hear", state.playbackSettings.volumeBoost, enabled, model::volumeBoost)
                } }
                item { BrinkSettingsSection("Episode lists", "Choose the main row button and the first queue swipe. Explicit Play and queue actions remain in More.") {
                    BrinkSettingsChoice("Episode row button", state.playbackSettings.episodeRowDefault, BrinkEpisodeRowDefault.entries,
                        { if (it == BrinkEpisodeRowDefault.Play) "Play" else "Download" }, enabled) { value -> model.updatePlaybackSettings { it.copy(episodeRowDefault = value) } }
                    BrinkSettingsChoice("Up Next swipe", state.playbackSettings.queueSwipeDefault, BrinkQueueSwipeDefault.entries,
                        { if (it == BrinkQueueSwipeDefault.Next) "Play next" else "Play last" }, enabled) { value -> model.updatePlaybackSettings { it.copy(queueSwipeDefault = value) } }
                } }
                item { BrinkSettingsSection("Player") {
                    BrinkSettingsSwitch("Play Up Next on tap", "Turn off to open episode details. Hold a row to reorder in either mode.", state.playbackSettings.upNextTapToPlay, enabled) { value -> model.updatePlaybackSettings { it.copy(upNextTapToPlay = value) } }
                    BrinkSettingsSwitch("Keep screen awake", "While audio is playing and Brink is open", state.playbackSettings.keepScreenAwake, enabled) { value -> model.updatePlaybackSettings { it.copy(keepScreenAwake = value) } }
                    BrinkSettingsSwitch("Open player when playback starts", "Expand the player when you choose an episode", state.playbackSettings.autoOpenPlayer, enabled) { value -> model.updatePlaybackSettings { it.copy(autoOpenPlayer = value) } }
                    BrinkSettingsSwitch("Adjust remaining time", "Account for playback speed in the player’s time remaining", state.playbackSettings.adjustRemainingTime, enabled) { value -> model.updatePlaybackSettings { it.copy(adjustRemainingTime = value) } }
                } }
                item { BrinkSettingsSection("Continuous playback") {
                    BrinkSettingsSwitch("Autoplay", "When Up Next ends, keep playing the next unplayed episode from the show, playlist, Downloads or Liked list you last played from", state.playbackSettings.autoPlayOnEmpty, enabled) { value -> model.updatePlaybackSettings { it.copy(autoPlayOnEmpty = value) } }
                    BrinkSettingsSwitch("Intelligent playback resumption", "Rewind 10 seconds after a 5-minute pause, 15 after an hour and 30 after a day", state.playbackSettings.intelligentResumption, enabled) { value -> model.updatePlaybackSettings { it.copy(intelligentResumption = value) } }
                    BrinkSettingsChoice("Play over notifications", state.playbackSettings.playOverNotifications, BrinkPlayOverNotifications.entries,
                        ::brinkPlayOverNotificationsLabel, enabled) { value -> model.updatePlaybackSettings { it.copy(playOverNotifications = value) } }
                    BrinkSettingsSwitch("Follow shows you play", "Automatically follow a podcast when you play one of its episodes", state.playbackSettings.autoFollowOnPlay, enabled) { value -> model.updatePlaybackSettings { it.copy(autoFollowOnPlay = value) } }
                } }
                item { BrinkShowDisplaySettingsSection(model, state.showDisplayVersion, enabled) }
                item { BrinkAppearanceSettingsSection(state, model, enabled, parts = setOf("library")) }
                item { BrinkSettingsSection("App") {
                    BrinkSettingsSwitch("Haptic feedback", "Feel selections, playback and saved moments", state.haptics, enabled, model::haptics)
                } }
            }
            BrinkSettingsCategory.Notifications -> item { BrinkNotificationSettingsSection(state, model, enabled) }
            BrinkSettingsCategory.Appearance -> {
                item { BrinkAppearanceSettingsSection(state, model, enabled, parts = setOf("appearance")) }
                item { BrinkHomeScreenSettingsCard(state) }
            }
            BrinkSettingsCategory.Storage -> {
                item { BrinkStorageSettingsSection(state, model, enabled, onImportOpml, parts = setOf("storage", "data")) }
                item { BrinkSettingsSection("Offline listening", "Saved downloads stay on this device. Streaming cache is temporary.") {
                    BrinkSettingsAction("Fix downloads", "Find completed files and restore offline links", Icons.Default.Build, enabled) { repairDownloads = true }
                    BrinkSettingsSwitch("Downloads on mobile data", "Applies to new manual downloads", state.meteredDownloads, enabled, model::meteredDownloads)
                } }
            }
            BrinkSettingsCategory.AutoArchive -> item { BrinkSettingsSection("Auto archive", "Archive hides episodes and removes offline copies. Listening history and saved moments stay.") {
                BrinkSettingsChoice("Archive played episodes", state.retentionSettings.played, BrinkArchivePlayed.entries, ::brinkPlayedRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(played = value) } }
                BrinkSettingsChoice("Archive inactive episodes", state.retentionSettings.inactive, BrinkArchiveInactive.entries, ::brinkInactiveRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(inactive = value) } }
                BrinkSettingsSwitch("Include liked episodes", "Allow automatic archive to include episodes you liked", state.retentionSettings.includeLiked, enabled) { value -> model.updateRetentionSettings { it.copy(includeLiked = value) } }
            } }
            BrinkSettingsCategory.AutoDownload -> item { BrinkSettingsSection("Auto download") {
                BrinkSettingsSwitch("Automatic downloads", "Allow background download rules", automation.enabled, enabled) { value -> model.updateDownloadAutomation { it.copy(enabled = value) } }
                BrinkSettingsSwitch("Download Up Next", "Save queued episodes for offline listening", automation.autoDownloadUpNext, enabled) { value -> model.updateDownloadAutomation { it.copy(autoDownloadUpNext = value) } }
                BrinkSettingsSwitch("Download when following", "Save the latest episode when you follow a show", automation.autoDownloadOnFollow, enabled) { value -> model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = value) } }
                BrinkSettingsAction("Download playlists automatically", "${playlistOptions.count { it.first in automation.playlistIds }} selected", Icons.Default.PlaylistPlay,
                    enabled && playlistOptions.isNotEmpty()) { playlists = true }
                BrinkSettingsChoice("Limit per show", automation.perShowLimit, listOf(1, 2, 3, 5, 10), { "$it episodes" }, enabled) { value -> model.updateDownloadAutomation { it.copy(perShowLimit = value) } }
                BrinkSettingsSwitch("Only on Wi-Fi", "Manual downloads use the mobile-data setting in Storage & data use", automation.wifiOnly, enabled) { value -> model.updateDownloadAutomation { it.copy(wifiOnly = value) } }
                BrinkSettingsSwitch("Only while charging", "Applies to automatic downloads", automation.onlyWhenCharging, enabled) { value -> model.updateDownloadAutomation { it.copy(onlyWhenCharging = value) } }
                BrinkSettingsSwitch("Clean up played automatic downloads", "After 24 hours. Keeps manual copies, likes, bookmarks and Up Next.", automation.cleanupPlayed, enabled) { value -> model.updateDownloadAutomation { it.copy(cleanupPlayed = value) } }
            } }
            BrinkSettingsCategory.AutoAdd -> item { BrinkAutoQueueSettingsSection(model, state, enabled) }
            BrinkSettingsCategory.Headphones -> item { BrinkSettingsSection("Headphone controls", "Previous and next buttons on headphones, cars and Bluetooth devices") {
                BrinkSettingsAction("Previous button", brinkHeadphoneLabel(state.playbackSettings.headphonePrevious), Icons.Default.SkipPrevious, enabled) { playback = true }
                BrinkSettingsAction("Next button", brinkHeadphoneLabel(state.playbackSettings.headphoneNext), Icons.Default.SkipNext, enabled) { playback = true }
                BrinkSettingsSwitch("Bookmark confirmation sound", "Play a short tone when a headphone bookmark is saved", state.playbackSettings.bookmarkConfirmationSound, enabled) { value ->
                    model.updatePlaybackSettings { it.copy(bookmarkConfirmationSound = value) } }
            } }
            BrinkSettingsCategory.ImportExport -> {
                item { BrinkStorageSettingsSection(state, model, enabled, onImportOpml, parts = setOf("import")) }
                item { BrinkSettingsSection("Export and backup") {
                    BrinkOpmlExportAction(model, enabled)
                    BrinkSettingsAction("Library Backup", "Google Drive backups and portable recovery files", Icons.Default.Backup, enabled, onBackup)
                    BrinkSettingsAction("Restore library", "Choose a Brink Android backup", Icons.Default.Restore, !state.restoring && !state.bulkWorking, onRestore)
                } }
            }
            BrinkSettingsCategory.Privacy -> item { BrinkSettingsSection("Privacy") {
                Text("Brink has no accounts, ads, analytics or tracking. Your library, listening history and stats stay on this phone; " +
                    "Google Drive backups happen only when you connect Drive. Publisher feeds and audio are fetched directly from each podcast's servers.",
                    style = MaterialTheme.typography.bodyMedium)
                val context = androidx.compose.ui.platform.LocalContext.current
                BrinkSettingsAction("Privacy policy", "How Brink handles your information", Icons.Default.PrivacyTip) { openBrinkLink(context, "https://www.gowthamoleti.com/brink/privacy") }
            } }
            BrinkSettingsCategory.Advanced -> item { BrinkSettingsSection("Advanced") {
                BrinkSettingsSwitch("Prioritise seek accuracy", "Slower but exact seeking in some MP3 files. Applies to the next episode loaded.", state.playbackSettings.prioritizeSeekAccuracy, enabled) { value -> model.updatePlaybackSettings { it.copy(prioritizeSeekAccuracy = value) } }
                BrinkSettingsSwitch("Cache whole episode while streaming", "Save the rest of a streamed episode to temporary storage for smoother listening. Uses Wi-Fi unless mobile-data downloads are on.", state.playbackSettings.cacheWholeEpisode, enabled) { value -> model.updatePlaybackSettings { it.copy(cacheWholeEpisode = value) } }
            } }
            BrinkSettingsCategory.Help -> item { BrinkHelpContent(state, model) }
            BrinkSettingsCategory.About -> item { BrinkSettingsSection("About") {
                val aboutContext = androidx.compose.ui.platform.LocalContext.current
                BrinkSettingsAction("Rate Brink", "Leave a review on Google Play", Icons.Default.StarRate, true) {
                    runCatching { aboutContext.startActivity(BrinkReviewPrompt.storeIntent(aboutContext)) }
                }
                BrinkSettingsAction("Brink website", "News and help", Icons.Default.Info) { openBrinkLink(aboutContext, "https://www.gowthamoleti.com/brink") }
                BrinkSettingsAction("Open source licenses", "Licenses and source acknowledgements", Icons.Default.Code) { legal = true }
                ListItem(content = { Text("Brink for Android") }, supportingContent = { Text("Native Material 3 Expressive · 0.1.0") },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            } }
        }
    }
    if (repairDownloads) BrinkDownloadRepairSheet(enabled) { repairDownloads = false }
    if (playback) BrinkPlaybackSettingsSheet(state.playbackSettings, null, null, null, enabled = enabled,
        onApply = model::applyPlaybackSettings, onDismiss = { playback = false })
    if (playlists) BrinkPlaybackModalSheet("Automatic playlist downloads", { playlists = false }) {
        items(playlistOptions, key = { it.first }) { (id, name) -> Column {
            BrinkSettingsSwitch(name, if (id.startsWith("smart:")) "Smart playlist" else "Playlist", id in automation.playlistIds, enabled) { value ->
                model.updateDownloadAutomation { it.copy(playlistIds = if (value) it.playlistIds + id else it.playlistIds - id,
                    playlistLimits = if (value) it.playlistLimits else it.playlistLimits - id) }
            }
            if (id in automation.playlistIds) BrinkSettingsChoice("Download limit", automation.playlistLimits[id],
                listOf<Int?>(null) + BrinkDownloadAutomationSettings.PLAYLIST_LIMITS, { it?.let { n -> "First $n episodes" } ?: "All matching episodes" }, enabled) { value ->
                model.updateDownloadAutomation { it.copy(playlistLimits = if (value == null) it.playlistLimits - id else it.playlistLimits + (id to value)) }
            } }
        }
    }
}

/** Top-level settings categories, in Pocket Casts order (Plus, developer and beta entries do not apply). */
internal enum class BrinkSettingsCategory(val title: String, val summary: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    General("General", "Playback, episode lists, player and library", Icons.Default.Tune),
    Notifications("Notifications", "Media controls, lock screen and new episodes", Icons.Default.Notifications),
    Appearance("Appearance", "Theme, artwork, widgets and shortcuts", Icons.Default.Palette),
    Storage("Storage & data use", "Usage, cleanup, location and mobile data", Icons.Default.Storage),
    AutoArchive("Auto archive", "Archive played and inactive episodes", Icons.Default.Archive),
    AutoDownload("Auto download", "Up Next, new episodes, playlists and limits", Icons.Default.Download),
    AutoAdd("Auto add to Up Next", "Add new releases from chosen podcasts", Icons.Default.PlaylistAdd),
    Headphones("Headphone controls", "Previous and next buttons, bookmark sound", Icons.Default.Headphones),
    ImportExport("Import & export", "OPML, other apps and backups", Icons.Default.ImportExport),
    Privacy("Privacy", "What Brink keeps and where", Icons.Default.PrivacyTip),
    Advanced("Advanced", "Seek accuracy and caching", Icons.Default.Science),
    Help("Help & feedback", "Playback problems and diagnostics", Icons.Default.HelpOutline),
    About("About", "Rate Brink, licenses and version", Icons.Default.Info);

    companion object {
        /** Landing-page groups: listening, downloads and library, then help. */
        val groups: List<List<BrinkSettingsCategory>> = listOf(
            listOf(General, Notifications, Appearance, Headphones),
            listOf(Storage, AutoArchive, AutoDownload, AutoAdd),
            listOf(ImportExport, Privacy, Advanced),
            listOf(Help, About))
    }
}

internal fun brinkHeadphoneLabel(action: BrinkHeadphoneAction): String = when (action) {
    BrinkHeadphoneAction.SkipBack -> "Skip back"; BrinkHeadphoneAction.SkipForward -> "Skip forward"; BrinkHeadphoneAction.AddBookmark -> "Add bookmark"
}

internal fun brinkPlayOverNotificationsLabel(value: BrinkPlayOverNotifications): String = when (value) {
    BrinkPlayOverNotifications.Never -> "Never — pause"
    BrinkPlayOverNotifications.Duck -> "Lower volume"
    BrinkPlayOverNotifications.Always -> "Always — full volume"
}
