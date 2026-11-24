@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.os.Build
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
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
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
internal fun HomeScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, discover: () -> Unit, openEpisode: (String) -> Unit) {
    BrinkInboxHome(state, model, play, show, discover, openEpisode)
}

@Composable
internal fun ShowRow(show: Show, onShow: (String) -> Unit) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    var preview by rememberSaveable(show.id) { mutableStateOf(false) }
    ListItem(onClick = { haptic(false); onShow(show.id) },
        onLongClick = { feedback(BrinkHaptic.Selection); preview = true },
        onLongClickLabel = stringResource(R.string.brink_preview_show),
        leadingContent = { Cover(show.artwork, size = 56.dp, artworkUrl = show.artworkUrl) },
        content = { Text(show.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(show.publisher, maxLines = 1, overflow = TextOverflow.Ellipsis) })
    if (preview) BrinkAlertDialog(onDismissRequest = { preview = false },
        title = { Text(show.title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Cover(show.artwork, size = 88.dp, artworkUrl = show.artworkUrl)
            if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.titleSmall)
            if (show.description.isNotBlank()) Text(show.description, maxLines = 6, overflow = TextOverflow.Ellipsis)
        } },
        confirmButton = { TextButton(onClick = { preview = false; onShow(show.id) }) { Text(stringResource(R.string.brink_open_show)) } },
        dismissButton = { TextButton(onClick = { preview = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
internal fun LibraryScreen(state: BrinkState, model: BrinkViewModel, collection: (String) -> Unit, show: (String) -> Unit, discover: () -> Unit) {
    BrinkLibraryContent(state, model, collection, show, discover)
}

private data class BrinkSearchPresentation(val query: String? = null, val category: String = "", val results: BrinkSearchResults = BrinkSearchResults())

@Composable
internal fun SearchScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, onClose: () -> Unit,
    openEpisode: (String) -> Unit = {}, inline: Boolean = false) {
    val input = rememberTextFieldState(initialText = state.searchQuery)
    val searchState = rememberSearchBarState(initialValue = SearchBarValue.Expanded)
    val keyboard = LocalSoftwareKeyboardController.current
    var category by rememberSaveable { mutableStateOf("All") }
    var addingFeed by rememberSaveable { mutableStateOf(false) }
    var feedUrl by rememberSaveable { mutableStateOf("") }
    var addingYouTube by rememberSaveable { mutableStateOf(false) }
    var youtubeExpanded by rememberSaveable { mutableStateOf(false) }
    var youtubeUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var youtubeTitle by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { model.loadDiscover() }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val query = input.text.toString().trim()
    val youtubeChannels = remember(query, category) { if (category == "All") BrinkYouTubeDirectory.matching(query) else emptyList() }
    val youtubeSource = remember(query) { BrinkYouTubeCatalog.source(query) }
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
    LaunchedEffect(searchState.currentValue, addingFeed, inline) {
        if (!inline && searchState.currentValue == SearchBarValue.Collapsed && !addingFeed && !leavingForResult) latestClose()
    }
    val scope = rememberCoroutineScope()
    val closeSearch: () -> Unit = {
        keyboard?.hide()
        if (inline) { if (!leavingForResult) latestClose() }
        else scope.launch { searchState.animateToCollapsed() }
    }
    val submitSearch: () -> Unit = { model.searchRemote(query, immediate = true); model.recordSearch(query); keyboard?.hide() }
    val openShow: (String) -> Unit = { model.recordSearch(query); leavingForResult = true; model.stopSearch(); closeSearch(); show(it) }
    val directoryEpisodes = remember(state.searchEpisodes, state.searchQuery, query, episodes, category) {
        if (state.searchQuery == BrinkSearchPolicy.requestKey(query)) BrinkRemoteEpisodes.visible(state.searchEpisodes, episodes, category) else emptyList() }
    val openDirectoryEpisode: (BrinkRemoteEpisode) -> Unit = { row -> model.recordSearch(query); leavingForResult = true; model.stopSearch(); closeSearch()
        model.openRemoteEpisode(row, openEpisode) }
    val playResult: (Episode) -> Unit = { model.recordSearch(query); leavingForResult = true; model.stopSearch(); closeSearch(); play(it) }
    var clearingHistory by remember { mutableStateOf(false) }
    val inputField: @Composable () -> Unit = {
        SearchBarDefaults.InputField(textFieldState = input, searchBarState = searchState,
            onSearch = { submitSearch() },
            placeholder = { Text(stringResource(R.string.brink_ui_show_host_guest_or_topic_a58df1)) },
            leadingIcon = {
                if (searchState.currentValue == SearchBarValue.Expanded) {
                    IconButton(onClick = { haptic(false); closeSearch() }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_close_search_55656b))
                    }
                } else Icon(Icons.Default.Search, null)
            },
            trailingIcon = {
                if (input.text.isNotEmpty()) IconButton(onClick = {
                    haptic(false); input.edit { replace(0, length, "") }
                }) { Icon(Icons.Default.Close, stringResource(R.string.brink_ui_clear_search_3b7ea5)) }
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
                Text(stringResource(R.string.brink_ui_recent_searches_228c84), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { clearingHistory = true }) { Text(stringResource(R.string.brink_ui_clear_all_29a390)) }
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
                TextButton(onClick = { haptic(false); keyboard?.hide(); addingFeed = true }) { Icon(Icons.Default.AddLink, null); Text(stringResource(R.string.brink_ui_rss_feed_8058db)) }
            }
        }
        val failure = if (query.isEmpty()) state.discoveryError else state.searchError
        if (failure != null) item {
            ListItem(content = { Text(stringResource(R.string.brink_ui_online_results_unavailable_d85aa9)) }, supportingContent = { Text(failure) },
                trailingContent = { ActionIcon(Icons.Default.Refresh, stringResource(R.string.brink_ui_retry_online_search_9ef373)) {
                    if (query.isEmpty()) model.loadDiscover(force = true) else model.searchRemote(query, immediate = true)
                } })
        }
        if (state.searching || state.discovering || !ready) item { Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BrinkLoadingIndicator() } }
        item { Text(stringResource(R.string.brink_ui_search_live_podcasts_and_your_library_203e7e), Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        if (shows.isNotEmpty()) item { SectionHeading(if (query.isEmpty()) "Browse shows" else "Shows") }
        items(shows.take(4), key = { "show-${it.id}" }) { ShowRow(it, openShow) }
        if (youtubeSource != null) item(key = "youtube-search-link") {
            TextButton(onClick = { keyboard?.hide(); youtubeTitle = null; youtubeUrl = youtubeSource.url }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.brink_youtube_open_link))
            }
        }
        brinkYouTubeDirectory(youtubeChannels, youtubeExpanded, toggleExpanded = { youtubeExpanded = !youtubeExpanded },
            open = { channel -> keyboard?.hide(); youtubeTitle = channel.name; youtubeUrl = channel.webUrl },
            addLink = { keyboard?.hide(); addingYouTube = true })
        items(shows.drop(4), key = { "show-${it.id}" }) { ShowRow(it, openShow) }
        if (episodes.isNotEmpty()) item { SectionHeading(stringResource(R.string.brink_ui_episodes_83f972), "${episodes.size} results") }
        items(episodes, key = { it.id }) { episode ->
            EpisodeRow(episode, state, { playResult(episode) }, { openShow(episode.showId) }, { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model)
        }
        if (query.isNotEmpty() && directoryEpisodes.isNotEmpty()) item { SectionHeading(stringResource(R.string.brink_ui_episodes_from_all_podcasts_415fef), "${directoryEpisodes.size} results") }
        if (query.isNotEmpty()) items(directoryEpisodes, key = { "directory:" + it.feedUrl + "|" + it.guid.ifBlank { it.audio } }) { row ->
            val details = listOfNotNull(row.showTitle.ifBlank { null },
                row.publishedAt.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
                row.durationMs.takeIf { it > 0 }?.let(::brinkDuration)).joinToString(" · ")
            ListItem(onClick = { feedback(BrinkHaptic.Press); openDirectoryEpisode(row) },
                content = { Text(row.title, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                supportingContent = { Text(details, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                leadingContent = { Cover(R.drawable.brink_podcast_placeholder, size = 48.dp, artworkUrl = row.artworkUrl, label = row.showTitle) })
        }
        if (ready && !state.searching && !state.discovering && shows.isEmpty() && episodes.isEmpty() && directoryEpisodes.isEmpty() &&
            youtubeChannels.isEmpty() && youtubeSource == null && failure == null) item { EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_ui_try_another_show_guest_or_topic_cb57d4), Icons.Default.Search) }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = LocalBrinkPageTopInset.current,
        bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        item(key = "search-input") {
            if (inline) OutlinedTextField(state = input,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                placeholder = { Text(stringResource(R.string.brink_ui_show_host_guest_or_topic_a58df1)) },
                leadingIcon = { IconButton(onClick = closeSearch) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_close_search_55656b))
                } },
                trailingIcon = if (input.text.isNotEmpty()) ({ IconButton(onClick = { input.edit { replace(0, length, "") } }) {
                    Icon(Icons.Default.Close, stringResource(R.string.brink_ui_clear_search_3b7ea5))
                } }) else null,
                lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { submitSearch() })
            else SearchBar(state = searchState, inputField = inputField,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
        }
        // The expanded full-screen bar below already composes the results; never build them twice.
        if (inline || searchState.currentValue != SearchBarValue.Expanded) results()
    }
    if (!inline) ExpandedFullScreenSearchBar(state = searchState, inputField = inputField) {
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = LocalBrinkPageBottomInset.current + 24.dp), content = results)
    }
    if (clearingHistory) BrinkAlertDialog(onDismissRequest = { clearingHistory = false }, title = { Text(stringResource(R.string.brink_ui_clear_recent_searches_7c4fe3)) },
        text = { Text(stringResource(R.string.brink_ui_your_search_history_on_this_phone_will_be_removed_5c840a)) },
        confirmButton = { TextButton(onClick = { clearingHistory = false; model.clearSearchHistory() }) { Text(stringResource(R.string.brink_ui_clear_83b12c)) } },
        dismissButton = { TextButton(onClick = { clearingHistory = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (addingFeed) BrinkAlertDialog(onDismissRequest = { addingFeed = false }, title = { Text(stringResource(R.string.brink_ui_follow_an_rss_feed_2c49dc)) },
        text = { OutlinedTextField(value = feedUrl, onValueChange = { feedUrl = it }, label = { Text(stringResource(R.string.brink_ui_https_ab04e2)) }, singleLine = true) },
        confirmButton = {
            val source = remember(feedUrl) { BrinkYouTubeCatalog.source(feedUrl) }
            TextButton(enabled = source != null || feedUrl.startsWith("https://"), onClick = {
                haptic(true)
                if (source != null) { youtubeTitle = null; youtubeUrl = source.url } else model.addFeed(feedUrl)
                addingFeed = false; feedUrl = ""
            }) { Text(stringResource(if (source == null) R.string.brink_ui_follow_641d1e else R.string.brink_youtube_lookup)) }
        },
        dismissButton = { TextButton(onClick = { addingFeed = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (addingYouTube) BrinkYouTubeLinkDialog(youtubeSource?.url.orEmpty(), onOpen = { source ->
        addingYouTube = false; youtubeTitle = null; youtubeUrl = source.url
    }, onDismiss = { addingYouTube = false })
    val selectedYouTube = remember(youtubeUrl) { youtubeUrl?.let(BrinkYouTubeCatalog::source) }
    if (selectedYouTube != null) BrinkYouTubeUploadsSheet(youtubeTitle ?: stringResource(R.string.brink_youtube_podcasts),
        selectedYouTube, onDismiss = { youtubeUrl = null })
}

@Composable
internal fun ShowScreen(show: Show, state: BrinkState, model: BrinkViewModel, openShow: (String) -> Unit = {},
    onHeaderScrolled: (Boolean) -> Unit = {}, play: (Episode) -> Unit) {
    var filter by rememberSaveable(show.id) { mutableStateOf("Episodes") }
    var showArchived by rememberSaveable(show.id) { mutableStateOf(state.librarySettings.showArchived) }
    var bookmarks by rememberSaveable(show.id) { mutableStateOf(false) }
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
    val updateHeader by rememberUpdatedState(onHeaderScrolled)
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex > 0 }.collect { updateHeader(it) }
    }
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
        item(key = "show-header") {
            BrinkShowHeader(show) { BrinkShowHeaderActions(show, state, model, play) }
        }
        if (show.link.isNotEmpty() || show.fundingUrl.isNotEmpty() || show.podroll.isNotEmpty() || show.publisherFeeds.isNotEmpty()) item(key = "show-links") {
            Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    fun open(url: String) = runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
                    if (show.link.isNotEmpty()) item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); open(show.link) }, label = { Text(stringResource(R.string.brink_ui_website_b5a229)) },
                        leadingIcon = { Icon(Icons.Default.Language, null, Modifier.size(18.dp)) }) }
                    if (show.fundingUrl.isNotEmpty()) item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); open(show.fundingUrl) }, label = { Text(stringResource(R.string.brink_ui_support_be9194)) },
                        leadingIcon = { Icon(Icons.Default.VolunteerActivism, null, Modifier.size(18.dp)) }) }
                }
                if (show.publisherFeeds.isNotEmpty()) {
                    Text(stringResource(R.string.brink_ui_publisher_network_55541f), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleSmall)
                    LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(show.publisherFeeds, key = { it.feedUrl }) { publisher ->
                            BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); model.openFeed(publisher.feedUrl, openShow) },
                                label = { Text(publisher.title.ifBlank { "Publisher network" }, maxLines = 1) },
                                leadingIcon = { Icon(Icons.Default.Hub, null, Modifier.size(18.dp)) })
                        }
                    }
                }
                if (show.podroll.isNotEmpty()) {
                    Text(stringResource(R.string.brink_ui_recommended_by_this_show_ae1637), Modifier.padding(horizontal = 24.dp), style = MaterialTheme.typography.titleSmall)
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
                    label = { Text(stringResource(R.string.brink_ui_show_archived_e9de9f)) }, leadingIcon = { Icon(Icons.Default.Inventory2, null, Modifier.size(18.dp)) }) }
                item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); bookmarks = true },
                    label = { Text(stringResource(R.string.brink_ui_bookmarks_96316f)) }, leadingIcon = { Icon(Icons.Default.BookmarkBorder, null, Modifier.size(18.dp)) }) }
            }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (episodePage.loading && page.isEmpty()) "Loading episodes…" else "${episodePage.total} episodes", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!selection.active) TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() },
                    enabled = !state.bulkWorking && !state.restoring && page.isNotEmpty()) { Text(stringResource(R.string.brink_ui_select_2a7802)) }
                if (loading || episodePage.loading) BrinkLoadingIndicator(Modifier.size(32.dp))
            }
        }
        if (loadError != null) item(key = "refresh-error") {
            Surface(Modifier.fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                ListItem(content = { Text(if (show.episodes.isEmpty()) "Couldn't load episodes" else "Couldn't refresh episodes") },
                    supportingContent = { Text(loadError, maxLines = 3) },
                    trailingContent = { ActionIcon(Icons.Default.Refresh, stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) { model.refreshShow(show.id) } },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
            }
        }
        if (episodePage.error != null) item(key = "episode-query-error") {
            Column(Modifier.padding(24.dp)) {
                Text(episodePage.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = episodePage.retry) { Text(stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) }
            }
        }
        var previousGroup: String? = null
        episodePage.pages.forEachIndexed { pageIndex, result ->
            result.groups.forEach { group ->
                if (group.label != null && group.key != previousGroup) item(key = "group:$pageIndex:${group.key}") {
                    Text(brinkUiLabel(group.label), Modifier.padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 8.dp), style = MaterialTheme.typography.titleMedium)
                }
                previousGroup = group.key
                items(group.episodes, key = { it.id }, contentType = { "episode" }) { episode ->
                    Surface(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                        EpisodeRow(episode, state, { play(episode) }, {}, { model.enqueue(episode) }, { model.like(episode.id) },
                            { model.requestPlaylist(episode.id) }, model, selection = selection)
                    }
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
                EmptyCollection(stringResource(R.string.brink_ui_nothing_here_yet_49abaf), when (filter) {
                    "Completed" -> "Episodes you finish or mark as listened appear here, including archived episodes."
                    "Archived" -> "Archived episodes appear here. Unarchive an episode to restore it to your feed."
                    "Liked" -> "Like an episode to find it here."
                    "In progress" -> "Start listening to see your current episode here."
                    else -> "No episodes are available. Try refreshing the show."
                })
                if (show.feedUrl.isNotBlank()) TextButton(onClick = { model.refreshShow(show.id) }, modifier = Modifier.align(Alignment.CenterHorizontally)) { Text(stringResource(R.string.brink_ui_refresh_show_8afdef)) }
            }
        }
    }
    }

    if (bookmarks) BrinkShowBookmarksSheet(show, state, model) { bookmarks = false }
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
            item { Text(stringResource(R.string.brink_ui_settings_74a883), style = MaterialTheme.typography.headlineLargeEmphasized, modifier = Modifier.padding(bottom = 20.dp)) }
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
                Text(stringResource(R.string.brink_ui_your_library_is_stored_on_this_device_save_a_backu_749956),
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 16.dp))
            }
            return@LazyColumn
        }
        item {
            Row(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                ActionIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_to_settings_dc9c60)) { page = null }
                Text(current.title, style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.padding(start = 8.dp))
            }
        }
        when (current) {
            BrinkSettingsCategory.General -> {
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_playback_2db1db), stringResource(R.string.brink_ui_applied_to_podcasts_without_custom_settings_a9f945)) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_speed_and_effects_fa1697), "${brinkPlaybackSpeedLabel(state.playbackSettings.speed)} · Trim silence: ${brinkTrimModeLabel(state.playbackSettings.trimMode)}",
                        Icons.Default.Tune, enabled) { playback = true }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_skip_silence_cf24c6), stringResource(R.string.brink_ui_shorten_silent_pauses_while_listening_bf3f6b), state.playbackSettings.skipSilence, enabled, model::skipSilence)
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_voice_boost_331120), stringResource(R.string.brink_ui_make_quieter_voices_easier_to_hear_8b3569), state.playbackSettings.volumeBoost, enabled, model::volumeBoost)
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_episode_lists_ebb746), stringResource(R.string.brink_ui_choose_the_main_row_button_and_the_first_queue_swi_363b16)) {
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_episode_row_button_a28a06), state.playbackSettings.episodeRowDefault, BrinkEpisodeRowDefault.entries,
                        { if (it == BrinkEpisodeRowDefault.Play) "Play" else "Download" }, enabled) { value -> model.updatePlaybackSettings { it.copy(episodeRowDefault = value) } }
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_up_next_swipe_4ee858), state.playbackSettings.queueSwipeDefault, BrinkQueueSwipeDefault.entries,
                        { if (it == BrinkQueueSwipeDefault.Next) "Play next" else "Play last" }, enabled) { value -> model.updatePlaybackSettings { it.copy(queueSwipeDefault = value) } }
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_player_64aee8)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_play_up_next_on_tap_8ffd15), stringResource(R.string.brink_ui_turn_off_to_open_episode_details_hold_a_row_to_reo_a963e2), state.playbackSettings.upNextTapToPlay, enabled) { value -> model.updatePlaybackSettings { it.copy(upNextTapToPlay = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_keep_screen_awake_4a6be3), stringResource(R.string.brink_ui_while_audio_is_playing_and_brink_is_open_10c337), state.playbackSettings.keepScreenAwake, enabled) { value -> model.updatePlaybackSettings { it.copy(keepScreenAwake = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_open_player_when_playback_starts_ca2fcc), stringResource(R.string.brink_ui_expand_the_player_when_you_choose_an_episode_6c1142), state.playbackSettings.autoOpenPlayer, enabled) { value -> model.updatePlaybackSettings { it.copy(autoOpenPlayer = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_adjust_remaining_time_025558), stringResource(R.string.brink_ui_account_for_playback_speed_in_the_player_s_time_re_5b4dd0), state.playbackSettings.adjustRemainingTime, enabled) { value -> model.updatePlaybackSettings { it.copy(adjustRemainingTime = value) } }
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_continuous_playback_75efaf)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_autoplay_892aea), stringResource(R.string.brink_ui_when_up_next_ends_keep_playing_the_next_unplayed_e_405cee), state.playbackSettings.autoPlayOnEmpty, enabled) { value -> model.updatePlaybackSettings { it.copy(autoPlayOnEmpty = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_intelligent_playback_resumption_aa6f56), stringResource(R.string.brink_ui_rewind_10_seconds_after_a_5_minute_pause_15_after__6d90bb), state.playbackSettings.intelligentResumption, enabled) { value -> model.updatePlaybackSettings { it.copy(intelligentResumption = value) } }
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_play_over_notifications_91001f), state.playbackSettings.playOverNotifications, BrinkPlayOverNotifications.entries,
                        ::brinkPlayOverNotificationsLabel, enabled) { value -> model.updatePlaybackSettings { it.copy(playOverNotifications = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_follow_shows_you_play_9e9079), stringResource(R.string.brink_ui_automatically_follow_a_podcast_when_you_play_one_o_7c2ef5), state.playbackSettings.autoFollowOnPlay, enabled) { value -> model.updatePlaybackSettings { it.copy(autoFollowOnPlay = value) } }
                } }
                item { BrinkShowDisplaySettingsSection(model, state.showDisplayVersion, enabled) }
                item { BrinkAppearanceSettingsSection(state, model, enabled, parts = setOf("library")) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_app_0d04bf)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_haptic_feedback_153d8b), stringResource(R.string.brink_ui_feel_selections_playback_and_saved_moments_d63f74), state.haptics, enabled, model::haptics)
                } }
            }
            BrinkSettingsCategory.Notifications -> item { BrinkNotificationSettingsSection(state, model, enabled) }
            BrinkSettingsCategory.Appearance -> {
                item { BrinkAppearanceSettingsSection(state, model, enabled, parts = setOf("appearance")) }
                item { BrinkHomeScreenSettingsCard(state) }
            }
            BrinkSettingsCategory.Storage -> {
                item { BrinkStorageSettingsSection(state, model, enabled, onImportOpml, parts = setOf("storage", "data")) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_offline_listening_5f59e9), stringResource(R.string.brink_ui_saved_downloads_stay_on_this_device_streaming_cach_05e929)) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_fix_downloads_81b6c2), stringResource(R.string.brink_ui_find_completed_files_and_restore_offline_links_f67e29), Icons.Default.Build, enabled) { repairDownloads = true }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_downloads_on_mobile_data_4fc46f), stringResource(R.string.brink_ui_applies_to_new_manual_downloads_c52c5c), state.meteredDownloads, enabled, model::meteredDownloads)
                } }
            }
            BrinkSettingsCategory.AutoArchive -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_auto_archive_eca6b8), stringResource(R.string.brink_ui_archive_hides_episodes_and_removes_offline_copies__77b5d2)) {
                BrinkSettingsChoice(stringResource(R.string.brink_ui_archive_played_episodes_1f3ea4), state.retentionSettings.played, BrinkArchivePlayed.entries, ::brinkPlayedRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(played = value) } }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_archive_inactive_episodes_0140ff), state.retentionSettings.inactive, BrinkArchiveInactive.entries, ::brinkInactiveRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(inactive = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_include_liked_episodes_b4c1bc), stringResource(R.string.brink_ui_allow_automatic_archive_to_include_episodes_you_li_79c5e1), state.retentionSettings.includeLiked, enabled) { value -> model.updateRetentionSettings { it.copy(includeLiked = value) } }
            } }
            BrinkSettingsCategory.AutoDownload -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_auto_download_7bfee2)) {
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_automatic_downloads_349326), stringResource(R.string.brink_ui_allow_background_download_rules_27ad66), automation.enabled, enabled) { value -> model.updateDownloadAutomation { it.copy(enabled = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_download_up_next_ba42ff), stringResource(R.string.brink_ui_save_queued_episodes_for_offline_listening_a4bf1e), automation.autoDownloadUpNext, enabled) { value -> model.updateDownloadAutomation { it.copy(autoDownloadUpNext = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_download_when_following_89693a), stringResource(R.string.brink_ui_save_the_latest_episode_when_you_follow_a_show_9821b1), automation.autoDownloadOnFollow, enabled) { value -> model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = value) } }
                BrinkSettingsAction(stringResource(R.string.brink_ui_download_playlists_automatically_1f4e1b), "${playlistOptions.count { it.first in automation.playlistIds }} selected", Icons.Default.PlaylistPlay,
                    enabled && playlistOptions.isNotEmpty()) { playlists = true }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_limit_per_show_480ff0), automation.perShowLimit, listOf(1, 2, 3, 5, 10), { "$it episodes" }, enabled) { value -> model.updateDownloadAutomation { it.copy(perShowLimit = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_only_on_wi_fi_60e232), stringResource(R.string.brink_ui_manual_downloads_use_the_mobile_data_setting_in_st_c76763), automation.wifiOnly, enabled) { value -> model.updateDownloadAutomation { it.copy(wifiOnly = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_only_while_charging_06587d), stringResource(R.string.brink_ui_applies_to_automatic_downloads_0d13d8), automation.onlyWhenCharging, enabled) { value -> model.updateDownloadAutomation { it.copy(onlyWhenCharging = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_clean_up_played_automatic_downloads_f20b74), stringResource(R.string.brink_ui_after_24_hours_keeps_manual_copies_likes_bookmarks_39fe92), automation.cleanupPlayed, enabled) { value -> model.updateDownloadAutomation { it.copy(cleanupPlayed = value) } }
            } }
            BrinkSettingsCategory.AutoAdd -> item { BrinkAutoQueueSettingsSection(model, state, enabled) }
            BrinkSettingsCategory.Headphones -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_headphone_controls_47293c), stringResource(R.string.brink_ui_previous_and_next_buttons_on_headphones_cars_and_b_5842da)) {
                BrinkSettingsAction(stringResource(R.string.brink_ui_previous_button_45460c), brinkHeadphoneLabel(state.playbackSettings.headphonePrevious), Icons.Default.SkipPrevious, enabled) { playback = true }
                BrinkSettingsAction(stringResource(R.string.brink_ui_next_button_415c1d), brinkHeadphoneLabel(state.playbackSettings.headphoneNext), Icons.Default.SkipNext, enabled) { playback = true }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_bookmark_confirmation_sound_5597fd), stringResource(R.string.brink_ui_play_a_short_tone_when_a_headphone_bookmark_is_sav_43933f), state.playbackSettings.bookmarkConfirmationSound, enabled) { value ->
                    model.updatePlaybackSettings { it.copy(bookmarkConfirmationSound = value) } }
            } }
            BrinkSettingsCategory.ImportExport -> {
                item { BrinkStorageSettingsSection(state, model, enabled, onImportOpml, parts = setOf("import")) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_export_and_backup_7979b1)) {
                    BrinkOpmlExportAction(model, enabled)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_library_backup_3bc589), stringResource(R.string.brink_ui_google_drive_backups_and_portable_recovery_files_58f148), Icons.Default.Backup, enabled, onBackup)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_restore_library_213b17), stringResource(R.string.brink_ui_choose_a_brink_android_backup_895a4e), Icons.Default.Restore, !state.restoring && !state.bulkWorking, onRestore)
                } }
            }
            BrinkSettingsCategory.Privacy -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_privacy_54a57c)) {
                Text(stringResource(R.string.brink_ui_brink_has_no_accounts_ads_analytics_or_tracking_yo_1a400a) +
                    "Google Drive backups happen only when you connect Drive. Publisher feeds and audio are fetched directly from each podcast's servers.",
                    style = MaterialTheme.typography.bodyMedium)
                val context = androidx.compose.ui.platform.LocalContext.current
                BrinkSettingsAction(stringResource(R.string.brink_ui_privacy_policy_ba445c), stringResource(R.string.brink_ui_how_brink_handles_your_information_7727f9), Icons.Default.PrivacyTip) { openBrinkLink(context, "https://www.gowthamoleti.com/brink/privacy") }
            } }
            BrinkSettingsCategory.Advanced -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_advanced_9f088d)) {
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_prioritise_seek_accuracy_9c7b07), stringResource(R.string.brink_ui_slower_but_exact_seeking_in_some_mp3_files_applies_78bb9e), state.playbackSettings.prioritizeSeekAccuracy, enabled) { value -> model.updatePlaybackSettings { it.copy(prioritizeSeekAccuracy = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_cache_whole_episode_while_streaming_83f828), stringResource(R.string.brink_ui_save_the_rest_of_a_streamed_episode_to_temporary_s_2aa44e), state.playbackSettings.cacheWholeEpisode, enabled) { value -> model.updatePlaybackSettings { it.copy(cacheWholeEpisode = value) } }
            } }
            BrinkSettingsCategory.Help -> item { BrinkHelpContent(state, model) }
            BrinkSettingsCategory.About -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_about_4efca0)) {
                val aboutContext = androidx.compose.ui.platform.LocalContext.current
                BrinkSettingsAction(stringResource(R.string.brink_ui_rate_brink_caf818), stringResource(R.string.brink_ui_leave_a_review_on_google_play_7e8ce4), Icons.Default.StarRate, true) {
                    runCatching { aboutContext.startActivity(BrinkReviewPrompt.storeIntent(aboutContext)) }
                }
                BrinkSettingsAction(stringResource(R.string.brink_ui_brink_website_80e4fa), stringResource(R.string.brink_ui_news_and_help_3aa1f2), Icons.Default.Info) { openBrinkLink(aboutContext, "https://www.gowthamoleti.com/brink") }
                BrinkSettingsAction(stringResource(R.string.brink_ui_open_source_licenses_1a1b83), stringResource(R.string.brink_ui_licenses_and_source_acknowledgements_86b787), Icons.Default.Code) { legal = true }
                ListItem(content = { Text(stringResource(R.string.brink_ui_brink_for_android_ea6d21)) }, supportingContent = { Text(stringResource(R.string.brink_ui_native_material_3_expressive_0_1_0_5b60bc)) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            } }
        }
    }
    if (repairDownloads) BrinkDownloadRepairSheet(enabled) { repairDownloads = false }
    if (playback) BrinkPlaybackSettingsSheet(state.playbackSettings, null, null, null, enabled = enabled,
        onApply = model::applyPlaybackSettings, onDismiss = { playback = false })
    if (playlists) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_automatic_playlist_downloads_104f19), { playlists = false }) {
        items(playlistOptions, key = { it.first }) { (id, name) -> Column {
            BrinkSettingsSwitch(name, if (id.startsWith("smart:")) "Smart playlist" else "Playlist", id in automation.playlistIds, enabled) { value ->
                model.updateDownloadAutomation { it.copy(playlistIds = if (value) it.playlistIds + id else it.playlistIds - id,
                    playlistLimits = if (value) it.playlistLimits else it.playlistLimits - id) }
            }
            if (id in automation.playlistIds) BrinkSettingsChoice(stringResource(R.string.brink_ui_download_limit_d9bd35), automation.playlistLimits[id],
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
