@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.os.Build
import club.cred.brink.thirdparty.PocketPodcastGrid
import androidx.compose.foundation.background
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import club.cred.brink.thirdparty.PocketCastsSelectionPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp

@Composable
internal fun HomeScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    discover: () -> Unit, openEpisode: (String) -> Unit, snackbar: SnackbarHostState,
    openProfile: (() -> Unit)?, openSchedule: () -> Unit, openContinueListening: () -> Unit) {
    BrinkInboxHome(state, model, play, show, discover, openEpisode, snackbar, openProfile, openSchedule, openContinueListening)
}

@Composable
private fun ShowRow(show: Show, onShow: (String) -> Unit, rank: Int? = null) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    var preview by rememberSaveable(show.id) { mutableStateOf(false) }
    ListItem(onClick = { haptic(false); onShow(show.id) },
        onLongClick = { feedback(BrinkHaptic.Selection); preview = true },
        onLongClickLabel = stringResource(R.string.brink_preview_show),
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                if (rank != null) Text(rank.toString(), Modifier.width(28.dp),
                    style = MaterialTheme.typography.titleMediumEmphasized, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Cover(show.artwork, size = 56.dp, artworkUrl = show.artworkUrl)
            }
        },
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
private fun BrinkFeaturedSearchShow(show: Show, followed: Boolean, onOpen: () -> Unit, onFollow: (() -> Unit)?) {
    val colors = rememberInboxButtonColors(show.artwork, show.artworkUrl)
    val artwork: @Composable () -> Unit = {
        Cover(show.artwork, artworkUrl = show.artworkUrl, size = 104.dp, cornerRadius = 16.dp)
    }
    val identity: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(show.title, style = MaterialTheme.typography.titleLargeEmphasized)
            if (show.publisher.isNotBlank() && !show.publisher.equals(show.title, true)) {
                Text(show.publisher, style = MaterialTheme.typography.bodyMedium)
            }
            if (onFollow != null) FilledTonalButton(onClick = onFollow, shapes = ButtonDefaults.shapes(),
                modifier = Modifier.padding(top = 6.dp), colors = ButtonDefaults.filledTonalButtonColors(
                    containerColor = colors.onPrimaryContainer, contentColor = colors.primaryContainer)) {
                Icon(if (followed) Icons.Default.Check else Icons.Default.Add, null, Modifier.size(18.dp))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Text(if (followed) brinkUiLabel("Following") else stringResource(R.string.brink_ui_follow_641d1e))
            }
        }
    }
    Surface(onClick = onOpen, modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.extraLarge, color = colors.primaryContainer, contentColor = colors.onPrimaryContainer) {
        BoxWithConstraints(Modifier.padding(16.dp)) {
            if (maxWidth < 280.dp || LocalDensity.current.fontScale >= 1.4f) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) { artwork(); identity(Modifier.fillMaxWidth()) }
            } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                artwork()
                identity(Modifier.weight(1f))
            }
        }
    }
}

private enum class SearchResultsFilter { All, Shows, Episodes }

private data class BrinkSearchPresentation(val query: String? = null, val category: String = "", val results: BrinkSearchResults = BrinkSearchResults())
/** Typing pause before a local library scan; fast typists never scan intermediate queries. */
private const val SEARCH_DEBOUNCE_MS = 200L

@Composable
internal fun SearchScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    openRemoteEpisode: (BrinkRemoteEpisode) -> Unit, openProfile: (() -> Unit)?,
    desktopSearchRequest: Any? = null, onDesktopSearchFocused: (Any) -> Unit = {}) {
    val input = rememberTextFieldState(initialText = state.searchQuery)
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var category by rememberSaveable { mutableStateOf("All") }
    var resultsFilter by rememberSaveable { mutableStateOf(SearchResultsFilter.All) }
    var searchFocused by remember { mutableStateOf(false) }
    var addingFeed by rememberSaveable { mutableStateOf(false) }
    var feedUrl by rememberSaveable { mutableStateOf("") }
    var addingYouTube by rememberSaveable { mutableStateOf(false) }
    var youtubeExpanded by rememberSaveable { mutableStateOf(false) }
    var youtubeUrl by rememberSaveable { mutableStateOf<String?>(null) }
    var youtubeTitle by rememberSaveable { mutableStateOf<String?>(null) }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val query = input.text.toString().trim()
    val browsing = query.isEmpty() && !searchFocused
    LaunchedEffect(query.isEmpty()) { if (query.isEmpty()) model.loadDiscover() }
    val youtubeChannels = remember(query, category) { if (category == "All") BrinkYouTubeDirectory.matching(query) else emptyList() }
    val youtubeSource = remember(query) { BrinkYouTubeCatalog.source(query) }
    LaunchedEffect(query) { model.searchRemote(query) }
    val remote = state.searchShows.takeIf { state.searchQuery == BrinkSearchPolicy.requestKey(query) }.orEmpty()
    val derived by produceState(BrinkSearchPresentation(), query, category, state.shows, state.catalogVersion, state.restoring, state.followed, remote, state.discoveryShows) {
        // Each keystroke restarts this producer; waiting first means only the settled query scans the library.
        if (query.isNotBlank() && value.query != query) kotlinx.coroutines.delay(SEARCH_DEBOUNCE_MS)
        try {
            val results = model.readCatalog { app, check ->
                BrinkSearchPolicy.results(query, category, state.shows, state.followed, remote, state.discoveryShows,
                    episodeSource = { BrinkCatalogStore.browsePreviews(app, checkCurrent = check) }, checkActive = check)
            }
            value = BrinkSearchPresentation(query, category, results)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last results while the catalog settles. */ }
    }
    val ready = derived.query == query && derived.category == category
    // Keep the previous results on screen while the next keystroke computes; blanking them
    // tears down and rebuilds every visible row on each key. The spinner marks them as stale.
    val shows = derived.results.shows
    val episodes = derived.results.episodes
    DisposableEffect(Unit) { onDispose { model.stopSearch(); BrinkSearchPolicy.clearIndex() } }
    // Row callbacks read the latest query when invoked, so they stay the same instances across
    // keystrokes and visible result rows can skip recomposition while the user types.
    val currentQuery by rememberUpdatedState(query)
    val submitSearch: () -> Unit = { model.searchRemote(currentQuery, immediate = true); model.recordSearch(currentQuery); focus.clearFocus(); keyboard?.hide() }
    val openShow: (String) -> Unit = {
        model.recordSearch(currentQuery)
        focus.clearFocus()
        model.stopSearch()
        show(it)
    }
    val directoryEpisodes = remember(state.searchEpisodes, state.searchQuery, query, episodes, category) {
        if (state.searchQuery == BrinkSearchPolicy.requestKey(query)) BrinkRemoteEpisodes.visible(state.searchEpisodes, episodes, category) else emptyList()
    }
    val openDirectoryEpisode: (BrinkRemoteEpisode) -> Unit = { row ->
        model.recordSearch(currentQuery)
        focus.clearFocus()
        model.stopSearch()
        openRemoteEpisode(row)
    }
    val playResult: (Episode) -> Unit = { model.recordSearch(currentQuery); focus.clearFocus(); play(it) }
    var clearingHistory by remember { mutableStateOf(false) }
    val searchActions: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (input.text.isNotEmpty()) IconButton(onClick = {
                haptic(false); input.edit { replace(0, length, "") }
            }) { Icon(Icons.Default.Close, stringResource(R.string.brink_ui_clear_search_3b7ea5)) }
            Box {
                var optionsOpen by remember { mutableStateOf(false) }
                IconButton(onClick = { haptic(false); keyboard?.hide(); optionsOpen = true }) {
                    Icon(Icons.Default.MoreVert, stringResource(R.string.brink_design_search_options))
                }
                DropdownMenu(expanded = optionsOpen, onDismissRequest = { optionsOpen = false }) {
                    listOf("All", "Technology", "Business", "News").forEach { option ->
                        DropdownMenuItem(text = { Text(if (option == "All") stringResource(R.string.brink_design_all_categories) else brinkUiLabel(option)) },
                            onClick = { feedback(BrinkHaptic.Selection); category = option; optionsOpen = false },
                            trailingIcon = if (category == option) ({ Icon(Icons.Default.Check, null) }) else null)
                    }
                    HorizontalDivider()
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_follow_an_rss_feed_2c49dc)) },
                        leadingIcon = { Icon(Icons.Default.AddLink, null) }, onClick = { optionsOpen = false; addingFeed = true })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_youtube_open_link)) },
                        leadingIcon = { Icon(Icons.Default.PlayCircleOutline, null) }, onClick = { optionsOpen = false; addingYouTube = true })
                }
            }
        }
    }
    val mixedResults = query.isNotEmpty() && shows.isNotEmpty() && (episodes.isNotEmpty() || directoryEpisodes.isNotEmpty())
    val activeFilter = if (mixedResults) resultsFilter else SearchResultsFilter.All
    val results: LazyListScope.() -> Unit = {
        if (mixedResults) item(key = "result-types") {
            LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.large), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                items(SearchResultsFilter.entries) { option ->
                    BrinkSelectionChip(selected = activeFilter == option,
                        onClick = { feedback(BrinkHaptic.Selection); resultsFilter = option },
                        label = { Text(brinkUiLabel(option.name)) })
                }
            }
        }
        if (category != "All") item(key = "clear-category") {
            TextButton(onClick = { feedback(BrinkHaptic.Selection); category = "All" }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.brink_design_clear_category, brinkUiLabel(category)))
            }
        }
        if (query.isEmpty() && !browsing && state.searchHistory.isNotEmpty()) {
            item(key = "recent-heading") { Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.brink_ui_recent_searches_228c84), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                TextButton(onClick = { clearingHistory = true }) { Text(stringResource(R.string.brink_ui_clear_all_29a390)) }
            } }
            items(state.searchHistory, key = { "recent:$it" }) { term ->
                ListItem(onClick = { feedback(BrinkHaptic.Selection); input.edit { replace(0, length, term) } },
                    content = { Text(term, maxLines = 1) }, leadingContent = { Icon(Icons.Default.History, null) },
                    trailingContent = { IconButton(onClick = { model.removeSearch(term) }) { Icon(Icons.Default.Close, "Remove $term from recent searches") } })
            }
        }
        val failure = if (query.isEmpty()) state.discoveryError else state.searchError
        if (failure != null) item {
            ListItem(content = { Text(stringResource(R.string.brink_ui_online_results_unavailable_d85aa9)) }, supportingContent = { Text(failure) },
                trailingContent = { ActionIcon(Icons.Default.Refresh, stringResource(R.string.brink_ui_retry_online_search_9ef373)) {
                    if (query.isEmpty()) model.loadDiscover(force = true) else model.searchRemote(query, immediate = true)
                } })
        }
        if (!ready || (if (query.isEmpty()) state.discovering else state.searching)) item {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { BrinkLoadingIndicator() }
        }
        if (shows.isNotEmpty() && activeFilter != SearchResultsFilter.Episodes) {
            item(key = "search-shows-title") {
                SectionHeading(if (query.isEmpty()) brinkUiLabel("Trending") else stringResource(R.string.brink_design_search_shows),
                    topSpacing = BrinkSpacing.large)
            }
            itemsIndexed(shows, key = { _, row -> "show-${row.id}" }) { index, show ->
                if (index == 0 && show.title.equals(query, ignoreCase = true) && activeFilter == SearchResultsFilter.All) {
                    val known = state.shows.any { it.id == show.id }
                    val followed = show.id in state.followed
                    val follow: (() -> Unit)? = if (!state.restoring && !state.bulkWorking && (known || show.feedUrl.isNotBlank())) {
                        {
                            feedback(BrinkHaptic.Confirm)
                            if (known) model.follow(show.id) else model.addFeed(show.feedUrl)
                        }
                    } else null
                    BrinkFeaturedSearchShow(show, followed, onOpen = { openShow(show.id) }, onFollow = follow)
                } else ShowRow(show, openShow, rank = if (query.isEmpty()) index + 1 else null)
            }
        }
        if (youtubeSource != null) item(key = "youtube-search-link") {
            TextButton(onClick = { keyboard?.hide(); youtubeTitle = null; youtubeUrl = youtubeSource.url }, modifier = Modifier.padding(horizontal = 16.dp)) {
                Text(stringResource(R.string.brink_youtube_open_link))
            }
        }
        if (activeFilter != SearchResultsFilter.Shows && episodes.isNotEmpty()) item { SectionHeading(stringResource(R.string.brink_ui_episodes_83f972), "${derived.results.episodeMatches} results") }
        if (activeFilter != SearchResultsFilter.Shows) items(episodes, key = { it.id }) { episode ->
            EpisodeRow(episode, state, { playResult(episode) }, { openShow(episode.showId) }, { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model)
        }
        if (activeFilter != SearchResultsFilter.Shows && query.isNotEmpty() && directoryEpisodes.isNotEmpty()) item { SectionHeading(stringResource(R.string.brink_ui_episodes_from_all_podcasts_415fef), "${directoryEpisodes.size} results") }
        if (activeFilter != SearchResultsFilter.Shows && query.isNotEmpty()) items(directoryEpisodes, key = { "directory:" + it.feedUrl + "|" + it.guid.ifBlank { it.audio } }) { row ->
            val details = listOfNotNull(row.showTitle.ifBlank { null },
                row.publishedAt.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
                row.durationMs.takeIf { it > 0 }?.let(::brinkDuration)).joinToString(" · ")
            ListItem(onClick = { feedback(BrinkHaptic.Press); openDirectoryEpisode(row) },
                content = { Text(row.title, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                supportingContent = { Text(details, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                leadingContent = { Cover(R.drawable.brink_podcast_placeholder, size = 48.dp, artworkUrl = row.artworkUrl, label = row.showTitle) })
        }
        brinkYouTubeDirectory(youtubeChannels, youtubeExpanded, toggleExpanded = { youtubeExpanded = !youtubeExpanded },
            open = { channel -> keyboard?.hide(); youtubeTitle = channel.name; youtubeUrl = channel.webUrl })
        if (ready && !(if (query.isEmpty()) state.discovering else state.searching) && shows.isEmpty() && episodes.isEmpty() && directoryEpisodes.isEmpty() &&
            youtubeChannels.isEmpty() && youtubeSource == null && failure == null) item { EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), stringResource(R.string.brink_ui_try_another_show_guest_or_topic_cb57d4), Icons.Default.Search) }
    }
    val searchList = rememberLazyListState()
    val searchField = remember { FocusRequester() }
    LaunchedEffect(desktopSearchRequest) {
        if (desktopSearchRequest != null) searchList.scrollToItem(0)
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = searchList, contentPadding = brinkPageContentPadding()) {
        item(key = "search-header") {
            LaunchedEffect(desktopSearchRequest) {
                if (desktopSearchRequest != null) {
                    searchField.requestFocus()
                    onDesktopSearchFocused(desktopSearchRequest)
                }
            }
            Column(Modifier.padding(start = BrinkSpacing.large, end = BrinkSpacing.large, bottom = BrinkSpacing.medium),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                BrinkPageHeader(
                    title = if (browsing) brinkUiLabel("Discover") else brinkUiLabel("Search"),
                    onProfile = openProfile,
                )
                TextField(state = input, modifier = Modifier.fillMaxWidth().focusRequester(searchField).onFocusChanged { searchFocused = it.isFocused }, shape = MaterialTheme.shapes.extraLarge,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainer,
                        focusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                        unfocusedIndicatorColor = androidx.compose.ui.graphics.Color.Transparent,
                    ),
                    placeholder = { Text(stringResource(R.string.brink_design_search_placeholder), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = searchActions,
                    lineLimits = TextFieldLineLimits.SingleLine, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    onKeyboardAction = { submitSearch() })
            }
        }
        results()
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
    onBack: () -> Unit, onToolbarScrolled: (Boolean) -> Unit, onOpenEpisode: (String) -> Unit, play: (Episode) -> Unit) {
    var filter by rememberSaveable(show.id) { mutableStateOf("Episodes") }
    var showArchived by rememberSaveable(show.id) { mutableStateOf(state.librarySettings.showArchived) }
    var bookmarks by rememberSaveable(show.id) { mutableStateOf(false) }
    var showDetails by rememberSaveable(show.id) { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val refreshing = show.id in state.loadingShows
    val loadError = state.showLoadErrors[show.id]
    val listState = rememberLazyListState()
    val hasShowLinks = show.fundingUrl.isNotEmpty() || show.podroll.isNotEmpty() || show.publisherFeeds.isNotEmpty()
    val firstEpisodeRow = 4 + (if (hasShowLinks) 1 else 0) + (if (loadError != null) 1 else 0)
    val episodes = rememberBrinkShowEpisodes(show, filter, state, model, listState, firstEpisodeRow, includeArchived = showArchived)
    val index = episodes.index
    val hasEpisodes = (index?.sourceCount ?: 0) > 0
    val updateToolbar by rememberUpdatedState(onToolbarScrolled)
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex > 0 }.collect { updateToolbar(it) }
    }
    var previousFilter by rememberSaveable(show.id) { mutableStateOf(filter) }
    val selection = rememberBrinkEpisodeSelection("show:${show.id}:$filter")
    val shownIds = if (selection.active) remember(index, episodes.visibleCount) {
        List(minOf(episodes.visibleCount, PocketCastsSelectionPolicy.LIMIT)) { requireNotNull(index).idAt(it) }
    } else emptyList()
    LaunchedEffect(index, selection.active) {
        if (index == null || !selection.active || selection.ids.isEmpty()) return@LaunchedEffect
        val selected = selection.ids.toSet()
        val count = episodes.visibleCount
        val retained = withContext(Dispatchers.Default) {
            (0 until count).asSequence().map { index.idAt(it) }.filter { it in selected }.take(selected.size).toSet()
        }
        selection.prune(retained + (selection.ids - selected))
    }
    LaunchedEffect(filter) {
        if (previousFilter != filter) { listState.scrollToItem(0); previousFilter = filter }
    }
    val requestMore by rememberUpdatedState(episodes.more)
    LaunchedEffect(listState, episodes.visibleCount, episodes.hasMore, episodes.error) {
        if (!episodes.hasMore || episodes.error != null) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            BrinkEpisodePaging.nearEnd(last, layout.totalItemsCount)
        }.collect { nearEnd -> if (nearEnd) requestMore() }
    }
    val rowState = rememberUpdatedState(state)
    val episodeArtwork = BrinkArtworkSurface.Lists in state.librarySettings.episodeArtwork
    val playEpisode by rememberUpdatedState(play)
    val topInset = LocalBrinkPageTopInset.current
    val bottomInset = LocalBrinkPageBottomInset.current
    val density = LocalDensity.current
    var selectionHeight by remember(selection.active, density) { mutableIntStateOf(0) }
    val selectionInset = with(density) { selectionHeight.toDp() }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = listState,
            contentPadding = PaddingValues(bottom = bottomInset + selectionInset + BrinkSpacing.gutter)) {
        item(key = "show-toolbar") {
            BrinkArtworkDetailToolbar(onBack = onBack, topInset = topInset) {
                BrinkShowPageActions(show, state, model, hasEpisodes) { playEpisode(it) }
            }
        }
        item(key = "show-header") {
            BrinkShowHeader(show, onShowDetails = { feedback(BrinkHaptic.Press); showDetails = true }) {
                BrinkShowHeaderActions(show, state, model)
            }
        }
        if (hasShowLinks) item(key = "show-links") {
            Column(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
                if (show.fundingUrl.isNotEmpty()) {
                    BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); openBrinkLink(context, show.fundingUrl) },
                        modifier = Modifier.padding(horizontal = 24.dp), label = { Text(stringResource(R.string.brink_ui_support_be9194)) },
                        leadingIcon = { Icon(Icons.Default.VolunteerActivism, null, Modifier.size(18.dp)) })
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
        item(key = "show-filters") {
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
        item(key = "show-episode-count") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (episodes.loading || refreshing && episodes.visibleCount == 0) "Loading episodes…" else "${episodes.total} episodes", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!selection.active) TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() },
                    enabled = !state.bulkWorking && !state.restoring && episodes.visibleCount > 0) { Text(stringResource(R.string.brink_ui_select_2a7802)) }
            }
        }
        if (loadError != null) item(key = "refresh-error") {
            Surface(Modifier.fillMaxWidth().padding(16.dp), shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                ListItem(content = { Text(if (!hasEpisodes) "Couldn't load episodes" else "Couldn't refresh episodes") },
                    supportingContent = { Text(loadError, maxLines = 3) },
                    trailingContent = { ActionIcon(Icons.Default.Refresh, stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) { model.refreshShow(show.id) } },
                    colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
            }
        }
        if (index != null) items(episodes.rowCount, key = index::rowKey,
            contentType = { if (index.rowLabel(it) == null) "episode" else "episode-group" }) { row ->
            val label = index.rowLabel(row)
            if (label != null) SectionHeading(brinkUiLabel(label), horizontal = BrinkSpacing.gutter)
            else {
                val episode = episodes.previewAt(index.episodePosition(row))
                if (episode == null) Spacer(Modifier.fillMaxWidth().height(88.dp))
                else BrinkShowEpisodeItem(episode, rowState, model, selection,
                    if (episodeArtwork) episode.artworkUrl else show.artworkUrl.ifBlank { episode.artworkUrl },
                    openDetails = onOpenEpisode,
                    play = { playEpisode(it) })
            }
        }
        if (episodes.error != null) item(key = "episode-query-error") {
            Column(Modifier.padding(24.dp)) {
                Text(episodes.error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = episodes.retry) { Text(stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) }
            }
        }
        if (episodes.hasMore) item(key = "load-more") {
            TextButton(onClick = { haptic(false); episodes.more() }, enabled = episodes.error == null,
                modifier = Modifier.fillMaxWidth().padding(16.dp)) { Text("Load more episodes · ${episodes.visibleCount} of ${episodes.total}") }
        }
        if (episodes.visibleCount == 0 && episodes.error == null) item(key = "show-empty") {
            if (refreshing || episodes.loading) Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                BrinkLoadingIndicator()
            } else if (loadError == null || hasEpisodes) Column {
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
        if (selection.active) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset)
                .onSizeChanged { selectionHeight = it.height }) {
                BrinkBulkSelectionBar(selection, state, model, shownIds)
            }
        }
    }

    if (showDetails) BrinkShowDetailsSheet(show) { showDetails = false }
    if (bookmarks) BrinkShowBookmarksSheet(show, state, model) { bookmarks = false }
}

@Composable
internal fun CollectionScreen(title: String, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit,
    onBack: (() -> Unit)? = null, playFrom: ((Episode, BrinkAutoPlaySource) -> Unit)? = null) {
    when (title) {
        "Continue Listening" -> BrinkContinueListeningScreen(state, model, { onBack?.invoke() }, openEpisode, show, play)
        "Downloads" -> BrinkDownloadsScreen(state, model, play, show, onBack)
        "Bookmarks" -> BrinkBookmarksScreen(state, model, play, show, onBack = onBack)
        "Up Next" -> BrinkUpNext(state, model, play, show, openEpisode, onBack = onBack)
        "Playlists" -> PlaylistsScreen(state, model, play, show, onBack, playFrom)
        else -> BrinkSavedEpisodeCollection(title, state, model, play, show, onBack)
    }
}

@Composable
internal fun SettingsScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, initialCategory: String?,
    onBackup: () -> Unit, onImportOpml: () -> Unit = {}, onRestore: () -> Unit = {}) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        BrinkSettingsContent(state, model, onBack, initialCategory, onBackup, onImportOpml, onRestore,
            twoPane = BrinkAdaptivePolicy.settingsTwoPane(maxWidth.value, maxHeight.value))
    }
}

@Composable
private fun BrinkSettingsContent(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, initialCategory: String?,
    onBackup: () -> Unit, onImportOpml: () -> Unit, onRestore: () -> Unit, twoPane: Boolean) {
    var legal by rememberSaveable { mutableStateOf(false) }
    if (legal) {
        androidx.activity.compose.BackHandler { legal = false }
        BrinkOpenSourceScreen { legal = false }
        return
    }
    var page by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
    val backFromCategory: () -> Unit = { if (initialCategory != null) onBack() else page = null }
    androidx.activity.compose.BackHandler(!twoPane && page != null, onBack = backFromCategory)
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
    var playback by rememberSaveable { mutableStateOf(false) }
    var personalizing by rememberSaveable { mutableStateOf(false) }
    var playlists by rememberSaveable { mutableStateOf(false) }
    var repairDownloads by rememberSaveable { mutableStateOf(false) }
    val automation = state.downloadAutomation
    val feedback = LocalBrinkFeedback.current
    val playlistOptions = remember(state.playlists, state.smartPlaylists) {
        state.playlists.map { "manual:${it.id}" to it.name } + state.smartPlaylists.map { "smart:${it.id}" to it.name }
    }
    val selected = BrinkSettingsCategory.entries.firstOrNull { it.name == page }
    val current = selected ?: BrinkSettingsCategory.Appearance.takeIf { twoPane }
    val rootList = rememberLazyListState()
    val detailList = key(current) { rememberLazyListState() }
    var settingsQuery by rememberSaveable { mutableStateOf("") }
    val filter = settingsQuery.trim()
    val context = androidx.compose.ui.platform.LocalContext.current
    val hiddenInboxShows = if (current == BrinkSettingsCategory.Inbox) {
        rememberBrinkHiddenInboxShows(state.shows, state.librarySettings.inbox.hiddenShows)
    } else emptyList()
    val categories: LazyListScope.() -> Unit = {
        item(key = "settings-toolbar") {
            Box(Modifier.padding(bottom = BrinkSpacing.medium)) {
                BrinkDetailTopBar(stringResource(R.string.brink_ui_settings_74a883), onBack, edgePadding = 0.dp)
            }
        }
            item(key = "settings-search") {
                Box(Modifier.padding(bottom = 16.dp)) {
                    BrinkPageSearchField(settingsQuery, stringResource(R.string.brink_search_settings)) {
                        settingsQuery = it.take(120)
                    }
                }
            }
            val matching = BrinkSettingsCategory.entries.filter { category ->
                brinkUiLabel(context, category.title).contains(filter, ignoreCase = true) ||
                    brinkUiLabel(context, category.summary).contains(filter, ignoreCase = true)
            }
            val groups = if (filter.isEmpty()) BrinkSettingsCategory.groups else listOf(matching)
            val headings = listOf("General", "Playback", "Your Queue", "Downloads & Storage", "Privacy & Advanced", "Help & Support")
            groups.forEachIndexed { group, categories ->
                if (categories.isNotEmpty()) item(key = "settings-group-$group") {
                    Column(Modifier.padding(bottom = if (group == groups.lastIndex) 0.dp else BrinkSpacing.large),
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                        if (filter.isEmpty()) Text(brinkUiLabel(headings[group]), style = MaterialTheme.typography.titleMediumEmphasized,
                            modifier = Modifier.padding(start = 4.dp))
                        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                            categories.forEach { category ->
                                val (container, content) = brinkPastelPair(category.ordinal)
                                ListItem(onClick = { feedback(BrinkHaptic.Press); page = category.name },
                                    selected = twoPane && category == current,
                                    content = { Text(brinkUiLabel(category.title)) },
                                    supportingContent = if (filter.isNotEmpty()) ({ Text(brinkUiLabel(category.summary)) }) else null,
                                    leadingContent = { BrinkShapedIcon(category.icon, MaterialShapes.Circle, container, content, size = 36.dp) },
                                    trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                                    modifier = Modifier.heightIn(min = 60.dp),
                                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer))
                            }
                        }
                    }
                }
            }
            if (matching.isEmpty()) item(key = "settings-empty") {
                Text(stringResource(R.string.brink_ui_no_results_a43619), Modifier.padding(vertical = 20.dp),
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
    }
    val details: LazyListScope.() -> Unit = {
        item(key = "settings-detail-toolbar") {
            Box(Modifier.padding(bottom = BrinkSpacing.large)) {
                val title = current?.let { brinkUiLabel(it.title) }.orEmpty()
                if (twoPane) Text(title, Modifier.padding(top = BrinkSpacing.medium),
                    style = MaterialTheme.typography.headlineSmall)
                else BrinkDetailTopBar(title, backFromCategory, edgePadding = 0.dp)
            }
        }
        when (current) {
            null -> Unit
            BrinkSettingsCategory.HomeSections -> item {
                BrinkSettingsSection(stringResource(R.string.brink_settings_home_sections)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_continue_listening_7d9d58), "",
                        state.librarySettings.inbox.showContinueListening, enabled) { value ->
                        model.updateLibrarySettings { it.copy(inbox = it.inbox.copy(showContinueListening = value)) }
                    }
                }
            }
            BrinkSettingsCategory.General -> {
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_playback_2db1db), stringResource(R.string.brink_ui_applied_to_podcasts_without_custom_settings_a9f945)) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_speed_and_effects_fa1697), "${brinkPlaybackSpeedLabel(state.playbackSettings.speed)} · Trim silence: ${brinkTrimModeLabel(state.playbackSettings.trimMode)}",
                        Icons.Default.Tune, enabled) { playback = true }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_skip_silence_cf24c6), stringResource(R.string.brink_ui_shorten_silent_pauses_while_listening_bf3f6b), state.playbackSettings.skipSilence, enabled, model::skipSilence)
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_voice_boost_331120), stringResource(R.string.brink_ui_make_quieter_voices_easier_to_hear_8b3569), state.playbackSettings.volumeBoost, enabled, model::volumeBoost)
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_episode_lists_ebb746)) {
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_episode_row_button_a28a06), state.playbackSettings.episodeRowDefault, BrinkEpisodeRowDefault.entries,
                        { if (it == BrinkEpisodeRowDefault.Play) "Play" else "Download" }, enabled) { value -> model.updatePlaybackSettings { it.copy(episodeRowDefault = value) } }
                } }
            }
            BrinkSettingsCategory.UpNext -> item {
                BrinkSettingsSection(stringResource(R.string.brink_ui_up_next_f9730e)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_play_up_next_on_tap_8ffd15), stringResource(R.string.brink_ui_turn_off_to_open_episode_details_hold_a_row_to_reo_a963e2),
                        state.playbackSettings.upNextTapToPlay, enabled) { value -> model.updatePlaybackSettings { it.copy(upNextTapToPlay = value) } }
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_up_next_swipe_4ee858), state.playbackSettings.queueSwipeDefault, BrinkQueueSwipeDefault.entries,
                        { if (it == BrinkQueueSwipeDefault.Next) "Play next" else "Play last" }, enabled) { value -> model.updatePlaybackSettings { it.copy(queueSwipeDefault = value) } }
                    BrinkSettingsSwitch("Shuffle Up Next", "", state.playbackSettings.upNextShuffle, enabled) { model.toggleUpNextShuffle() }
                }
            }
            BrinkSettingsCategory.Playback -> {
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_player_64aee8)) {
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
            }
            BrinkSettingsCategory.Notifications -> item { BrinkNotificationSettingsSection(state, model, enabled) }
            BrinkSettingsCategory.Inbox -> {
                item { BrinkShowDisplaySettingsSection(model, state.showDisplayVersion, enabled) }
                brinkInboxSettings(state.librarySettings.inbox, hiddenInboxShows, emptyMap()) { update ->
                    model.updateLibrarySettings { it.copy(inbox = update(it.inbox)) }
                }
            }
            BrinkSettingsCategory.Appearance -> {
                item { BrinkAppearanceSettingsSection(state, model, enabled) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_app_0d04bf)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_haptic_feedback_153d8b), stringResource(R.string.brink_ui_feel_selections_playback_and_saved_moments_d63f74), state.haptics, enabled, model::haptics)
                } }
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
                item {
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                        BrinkSettingsAction(stringResource(R.string.brink_settings_update_preferences),
                            stringResource(R.string.brink_onboarding_replay_detail), Icons.Default.AutoAwesome, enabled) { personalizing = true }
                    }
                }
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
    CompositionLocalProvider(LocalBrinkSettingsAccents provides true) {
        val pads = brinkPageContentPadding(horizontal = BrinkSpacing.large, top = 0.dp)
        if (twoPane) {
            Row(Modifier.fillMaxSize().imePadding()) {
                LazyColumn(Modifier.width(308.dp).fillMaxHeight(), state = rootList, contentPadding = pads, content = categories)
                VerticalDivider(Modifier.fillMaxHeight().padding(top = LocalBrinkPageTopInset.current))
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = detailList, contentPadding = pads, content = details)
            }
        } else if (current == null) {
            LazyColumn(Modifier.fillMaxSize().imePadding(), state = rootList, contentPadding = pads, content = categories)
        } else {
            LazyColumn(Modifier.fillMaxSize().imePadding(), state = detailList, contentPadding = pads, content = details)
        }
    if (repairDownloads) BrinkDownloadRepairSheet(enabled) { repairDownloads = false }
    }
    if (playback) BrinkPlaybackSettingsSheet(state.playbackSettings, null, null, null, enabled = enabled,
        onApply = model::applyPlaybackSettings, onDismiss = { playback = false })
    if (personalizing) BrinkPersonalizationDialog(model, state) { personalizing = false }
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

/** Settings index follows Brink’s iOS task groups for Android-supported controls. */
internal enum class BrinkSettingsCategory(val title: String, val summary: String, val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    General("Episode Defaults", "Skip buttons, speed, effects and episode row actions", Icons.Default.ViewList),
    Playback("Playback", "Resume, autoplay, the player and screen behaviour", Icons.Default.PlayCircleOutline),
    UpNext("Up Next", "Tap action, shuffle and queue swipe actions", Icons.Default.QueueMusic),
    HomeSections("Home Sections", "Show or hide the Continue Listening shelf", Icons.Default.Dashboard),
    Notifications("Notifications", "Media controls, lock screen and new episodes", Icons.Default.Notifications),
    Appearance("Look and Feel", "Theme, artwork, widgets and shortcuts", Icons.Default.Palette),
    Inbox("Episode Lists", "Release windows, grouping, filters and hidden shows", Icons.Default.Inbox),
    Storage("Storage & Data", "Usage, cleanup, location and mobile data", Icons.Default.Storage),
    AutoArchive("Auto Archive", "Archive played and inactive episodes", Icons.Default.Archive),
    AutoDownload("Downloads", "Up Next, new episodes, playlists and limits", Icons.Default.Download),
    AutoAdd("Auto Add to Up Next", "Add new releases from chosen podcasts", Icons.Default.PlaylistAdd),
    Headphones("Headphone controls", "Previous and next buttons, bookmark sound", Icons.Default.Headphones),
    ImportExport("Import & Export", "OPML, other apps and backups", Icons.Default.ImportExport),
    Privacy("Privacy", "What Brink keeps and where", Icons.Default.PrivacyTip),
    Advanced("Advanced", "Seek accuracy and caching", Icons.Default.Science),
    Help("Help & feedback", "Playback problems and diagnostics", Icons.Default.HelpOutline),
    About("About", "Rate Brink, licenses and version", Icons.Default.Info);

    companion object {
        val groups: List<List<BrinkSettingsCategory>> = listOf(
            listOf(Appearance, HomeSections, Notifications),
            listOf(Playback, General, Headphones),
            listOf(UpNext, AutoAdd, AutoArchive, Inbox),
            listOf(AutoDownload, Storage, ImportExport),
            listOf(Privacy, Advanced),
            listOf(Help, About),
        )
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
