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
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = LocalBrinkPageTopInset.current,
        bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item(key = "search-input") {
            SearchBar(state = searchState, inputField = inputField,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        }
        results()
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
    var requested by remember(show.id) { mutableStateOf(false) }
    LaunchedEffect(show.id) { model.openShow(show.id); requested = true }
    val loading = !requested || show.id in state.loadingShows
    val loadError = state.showLoadErrors[show.id]
    val episodePage = rememberBrinkShowEpisodes(show, filter, state, model)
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
        item {
            LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("Episodes", "In progress", "Liked", "Completed", "Archived")) { option ->
                    BrinkSelectionChip(selected = filter == option, onClick = { filter = option }, label = { Text(option) })
                }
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
internal fun CollectionScreen(title: String, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit) {
    when (title) {
        "Downloads" -> BrinkDownloadsScreen(state, model, play, show)
        "Bookmarks" -> BrinkBookmarksScreen(state, model, play, show)
        "Up Next" -> BrinkUpNext(state, model, play, show, openEpisode)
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
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
    var playback by rememberSaveable { mutableStateOf(false) }
    var playlists by rememberSaveable { mutableStateOf(false) }
    var repairDownloads by rememberSaveable { mutableStateOf(false) }
    val automation = state.downloadAutomation
    val playlistOptions = state.playlists.map { "manual:${it.id}" to it.name } + state.smartPlaylists.map { "smart:${it.id}" to it.name }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp,
        top = LocalBrinkPageTopInset.current + 24.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item {
            Text("Make Brink yours", style = MaterialTheme.typography.headlineMedium)
            Text("Your preferences, your listening experience", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp, bottom = 24.dp))
        }
        item { BrinkSettingsSection("App") {
            BrinkSettingsSwitch("Haptic feedback", "Feel selections, playback and saved moments", state.haptics, enabled, model::haptics)
        } }
        item { BrinkSettingsSection("Playback defaults", "Applied to podcasts without custom settings") {
            BrinkSettingsAction("Playback settings", "${brinkPlaybackSpeedLabel(state.playbackSettings.speed)} · Trim silence: ${brinkTrimModeLabel(state.playbackSettings.trimMode)}",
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
        item { BrinkSettingsSection("Player behaviour") {
            BrinkSettingsSwitch("Play Up Next on tap", "Turn off to open episode details. Hold a row to reorder in either mode.", state.playbackSettings.upNextTapToPlay, enabled) { value -> model.updatePlaybackSettings { it.copy(upNextTapToPlay = value) } }
            BrinkSettingsSwitch("Keep screen awake", "While audio is playing and Brink is open", state.playbackSettings.keepScreenAwake, enabled) { value -> model.updatePlaybackSettings { it.copy(keepScreenAwake = value) } }
            BrinkSettingsSwitch("Open player when playback starts", "Expand the player when you choose an episode", state.playbackSettings.autoOpenPlayer, enabled) { value -> model.updatePlaybackSettings { it.copy(autoOpenPlayer = value) } }
            BrinkSettingsSwitch("Adjust remaining time", "Account for playback speed in the player’s time remaining", state.playbackSettings.adjustRemainingTime, enabled) { value -> model.updatePlaybackSettings { it.copy(adjustRemainingTime = value) } }
        } }
        item { BrinkShowDisplaySettingsSection(model, state.showDisplayVersion, enabled) }
        item { BrinkAutoQueueSettingsSection(model, state, enabled) }
        item { BrinkSettingsSection("Offline listening", "Saved downloads stay on this device. Streaming cache is temporary.") {
            BrinkSettingsAction("Fix downloads", "Find completed files and restore offline links", Icons.Default.Build, enabled) { repairDownloads = true }
            BrinkSettingsSwitch("Downloads on mobile data", "Applies to new manual downloads", state.meteredDownloads, enabled, model::meteredDownloads)
            BrinkSettingsSwitch("Automatic downloads", "Allow background download rules", automation.enabled, enabled) { value -> model.updateDownloadAutomation { it.copy(enabled = value) } }
            BrinkSettingsSwitch("Download Up Next", "Save queued episodes for offline listening", automation.autoDownloadUpNext, enabled) { value -> model.updateDownloadAutomation { it.copy(autoDownloadUpNext = value) } }
            BrinkSettingsSwitch("Download when following", "Save the latest episode when you follow a show", automation.autoDownloadOnFollow, enabled) { value -> model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = value) } }
            BrinkSettingsSwitch("Automatic downloads on Wi-Fi only", "Manual downloads use the mobile-data setting above", automation.wifiOnly, enabled) { value -> model.updateDownloadAutomation { it.copy(wifiOnly = value) } }
            BrinkSettingsSwitch("Only while charging", "Applies to automatic downloads", automation.onlyWhenCharging, enabled) { value -> model.updateDownloadAutomation { it.copy(onlyWhenCharging = value) } }
            BrinkSettingsChoice("Automatic download limit per show", automation.perShowLimit, listOf(1, 2, 3, 5, 10), { "$it episodes" }, enabled) { value -> model.updateDownloadAutomation { it.copy(perShowLimit = value) } }
            BrinkSettingsAction("Download playlists automatically", "${playlistOptions.count { it.first in automation.playlistIds }} selected", Icons.Default.PlaylistPlay,
                enabled && playlistOptions.isNotEmpty()) { playlists = true }
            BrinkSettingsSwitch("Clean up played automatic downloads", "After 24 hours. Keeps manual copies, likes, bookmarks and Up Next.", automation.cleanupPlayed, enabled) { value -> model.updateDownloadAutomation { it.copy(cleanupPlayed = value) } }
        } }
        item { BrinkSettingsSection("Retention", "Archive hides episodes and removes offline copies. Listening history and saved moments stay.") {
            BrinkSettingsChoice("Archive played episodes", state.retentionSettings.played, BrinkArchivePlayed.entries, ::brinkPlayedRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(played = value) } }
            BrinkSettingsChoice("Archive inactive episodes", state.retentionSettings.inactive, BrinkArchiveInactive.entries, ::brinkInactiveRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(inactive = value) } }
            BrinkSettingsSwitch("Include liked episodes", "Allow automatic archive to include episodes you liked", state.retentionSettings.includeLiked, enabled) { value -> model.updateRetentionSettings { it.copy(includeLiked = value) } }
        } }
        item { BrinkSettingsSection("Library & backup") {
            BrinkSettingsAction("Library Backup", "Google Drive backups and portable recovery files", Icons.Default.Backup, enabled, onBackup)
        } }
        item { BrinkHomeScreenSettingsCard(state) }
        item { BrinkSettingsSection("About") {
            BrinkSettingsAction("Open source licenses", "Licenses and source acknowledgements", Icons.Default.Code) { legal = true }
            ListItem(content = { Text("Brink for Android") }, supportingContent = { Text("Native Material 3 Expressive · 0.1.0") },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
            Text("Your library is stored on this device. Save a backup in Google Drive to recover it on another Android phone.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (repairDownloads) BrinkDownloadRepairSheet(enabled) { repairDownloads = false }
    if (playback) BrinkPlaybackSettingsSheet(state.playbackSettings, null, null, null, enabled = enabled,
        onApply = model::applyPlaybackSettings, onDismiss = { playback = false })
    if (playlists) BrinkPlaybackModalSheet("Automatic playlist downloads", { playlists = false }) {
        items(playlistOptions, key = { it.first }) { (id, name) ->
            BrinkSettingsSwitch(name, if (id.startsWith("smart:")) "Smart playlist" else "Playlist", id in automation.playlistIds, enabled) { value ->
                model.updateDownloadAutomation { it.copy(playlistIds = if (value) it.playlistIds + id else it.playlistIds - id) }
            }
        }
    }
}
