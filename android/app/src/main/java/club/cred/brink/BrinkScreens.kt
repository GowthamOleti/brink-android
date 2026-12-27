@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.lazy.itemsIndexed
import android.os.Build
import club.cred.brink.thirdparty.PocketPodcastGrid
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import club.cred.brink.thirdparty.PocketCastsSelectionPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun HomeScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    discover: () -> Unit, openEpisode: (String) -> Unit, snackbar: SnackbarHostState,
    playerEpisodeId: String?, openProfile: (() -> Unit)?, releaseSchedule: BrinkExpectedReleaseState,
    openSchedule: () -> Unit, openContinueListening: () -> Unit,
    interests: Set<String>, openGenre: (Int) -> Unit, displayName: String = "") {
    BrinkInboxHome(state, model, play, show, discover, openEpisode, snackbar, playerEpisodeId, openProfile,
        releaseSchedule, openSchedule, openContinueListening, interests, openGenre, displayName)
}

@Composable
private fun ShowRow(show: Show, onShow: (String) -> Unit, follow: BrinkDiscoverActions? = null, highlight: String? = null,
    unfollow: ((Show) -> Unit)? = null, share: ((Show) -> Unit)? = null) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    var preview by rememberSaveable(show.id) { mutableStateOf(false) }
    ListItem(onClick = { haptic(false); onShow(show.id) },
        onLongClick = { feedback(BrinkHaptic.Selection); preview = true },
        onLongClickLabel = stringResource(R.string.brink_preview_show),
        leadingContent = {
            Cover(show.artwork, size = 56.dp, artworkUrl = show.artworkUrl)
        },
        content = { Text(rememberBrinkSearchHighlight(show.title, highlight), maxLines = 2, overflow = TextOverflow.Ellipsis) },
        supportingContent = { Text(show.publisher, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        trailingContent = follow?.let { actions -> { BrinkDiscoverFollow(show, actions) } })
    if (preview) BrinkAlertDialog(onDismissRequest = { preview = false },
        title = { Text(show.title) },
        text = { Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Cover(show.artwork, size = 88.dp, artworkUrl = show.artworkUrl)
            if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.titleSmall)
            if (show.description.isNotBlank()) Text(show.description, maxLines = 6, overflow = TextOverflow.Ellipsis)
            // iPhone's preview menu: Open, Follow or Unfollow, Share.
            val followed = follow?.followed?.invoke(show) == true
            val canFollow = follow != null && (!followed || unfollow != null)
            val canShare = share != null && show.feedUrl.isNotBlank()
            BrinkConnectedRow(listOf(canFollow, canShare).count { it }) { index, segment ->
                if (index == 0 && canFollow && follow != null) FilledTonalButton(onClick = {
                    feedback(if (followed) BrinkHaptic.Press else BrinkHaptic.Confirm)
                    if (followed) unfollow?.invoke(show) else follow.follow(show)
                }, modifier = segment.modifier, interactionSource = segment.source, shapes = segment.buttonShapes) {
                    Text(stringResource(if (followed) R.string.brink_ui_unfollow_e3a6fe else R.string.brink_ui_follow_641d1e))
                } else if (share != null && canShare) FilledTonalButton(onClick = { preview = false; share(show) },
                    modifier = segment.modifier, interactionSource = segment.source, shapes = segment.buttonShapes) {
                    Icon(BrinkSymbols.Share, null, Modifier.size(18.dp)); Spacer(Modifier.width(BrinkSpacing.space100))
                    Text(stringResource(R.string.brink_ui_share_29887a))
                }
            }
        } },
        confirmButton = { TextButton(onClick = { preview = false; onShow(show.id) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_open_show)) } },
        dismissButton = { TextButton(onClick = { preview = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

private enum class SearchResultsFilter { All, Shows, Episodes }

/** [partial]: the library's shows are ranked, its episodes are still on the way (the search index is building). */
private data class BrinkSearchPresentation(val query: String? = null, val category: String = "", val results: BrinkSearchResults = BrinkSearchResults(),
    val partial: Boolean = false)
/** Typing pause before a local library scan; fast typists never scan intermediate queries. */
private const val SEARCH_DEBOUNCE_MS = 200L
private const val SEARCH_DEBOUNCE_CONSTRAINED_MS = 450L
/** Shows listed above episodes under All, the top result included; the Shows filter lists every one. */
private const val SEARCH_SHOW_PREVIEW = 3

@Composable
internal fun rememberDiscoverActions(state: BrinkState, model: BrinkViewModel, openChartShow: (Show) -> Unit,
    play: (Episode) -> Unit, openRemoteEpisode: ((BrinkRemoteEpisode) -> Unit)? = null): BrinkDiscoverActions {
    val followedFeeds = remember(state.shows, state.followed) {
        state.shows.asSequence().filter { it.id in state.followed && it.feedUrl.isNotBlank() }
            .mapTo(HashSet()) { it.feedUrl.trim().lowercase() }
    }
    val followState = rememberUpdatedState(state)
    return remember(model, followedFeeds, state.followed, openChartShow, openRemoteEpisode, play) {
        BrinkDiscoverActions(open = openChartShow,
            followed = { show -> show.id in followState.value.followed || show.feedUrl.trim().lowercase() in followedFeeds },
            follow = follow@{ show ->
                val current = followState.value
                if (current.restoring || current.bulkWorking) return@follow
                if (current.shows.any { it.id == show.id }) model.follow(show.id)
                else if (show.feedUrl.isNotBlank()) model.addFeed(show.feedUrl)
            },
            unfollow = unfollow@{ show ->
                val current = followState.value
                if (current.restoring || current.bulkWorking) return@unfollow
                BrinkFeedIdentity.find(current.shows, show.feedUrl, current.followed)?.id
                    ?.takeIf { it in current.followed }?.let(model::follow)
            },
            share = { model.shareShow(it) }, openEpisode = openRemoteEpisode,
            playEpisode = { row ->
                if (brinkChartIsCurrent(row, followState.value.current)) model.togglePlayback()
                else model.playRemoteEpisode(row, play)
            },
            isEpisodePlaying = { row ->
                val playback = followState.value
                playback.playing && brinkChartIsCurrent(row, playback.current)
            })
    }
}

@Composable
internal fun SearchScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    inlineProfile: Boolean, docked: Boolean, openCategoryChart: (BrinkChartCategory) -> Unit,
    interests: Set<String>, openChartShow: (Show) -> Unit, openNetwork: (String) -> Unit, openNetworks: () -> Unit,
    openRemoteEpisode: (BrinkRemoteEpisode) -> Unit, openProfile: (() -> Unit)?,
    desktopSearchRequest: Any? = null, onDesktopSearchFocused: (Any) -> Unit = {},
    openEpisode: ((String) -> Unit)? = null) {
    val input = rememberTextFieldState(initialText = state.searchQuery)
    // Keep the same state and query through window resizing and posture changes.
    val searchBar = rememberContainedSearchBarState()
    val searchScope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    var category by rememberSaveable { mutableStateOf("All") }
    var resultsFilter by rememberSaveable { mutableStateOf(SearchResultsFilter.All) }
    var addingFeed by rememberSaveable { mutableStateOf(false) }
    var feedUrl by rememberSaveable { mutableStateOf("") }
    var youtubeExpanded by rememberSaveable { mutableStateOf(false) }
    // A link put into the field by Brink (the RSS dialog, a YouTube directory row) is read at once, not after typing settles.
    var insertedLink by rememberSaveable { mutableStateOf<String?>(null) }
    // iPhone's scope picker: All podcasts, or bookmarks saved on this phone (searched without the network).
    var bookmarkScope by rememberSaveable { mutableStateOf(false) }
    // Suggestions show while typing; a submitted query has its results instead.
    var submittedQuery by rememberSaveable { mutableStateOf<String?>(null) }
    val recents = rememberBrinkSearchRecents()
    val photoSearch = remember { BrinkPhotoSearchState() }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val query = input.text.toString().trim()
    val searchExpanded = searchBar.currentValue == SearchBarValue.Expanded || searchBar.targetValue == SearchBarValue.Expanded
    val showCharts = query.isEmpty()
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    var wasOffline by remember { mutableStateOf(false) }
    val searchable = state.loaded && !state.restoring && !state.loadFailed
    val storefront = state.librarySettings.storefront()
    val likedChartGenres = rememberBrinkLikedChartGenres(state, model, showCharts && searchable)
    val chartCategories = remember(interests, likedChartGenres) { BrinkPodcastCharts.categories(interests, likedChartGenres) }
    var chartRefresh by remember(storefront) { mutableIntStateOf(0) }
    var discoverGenre by rememberSaveable { mutableStateOf<Int?>(null) }
    var choosingCategory by rememberSaveable { mutableStateOf(false) }
    val selectedCategory = remember(discoverGenre) { discoverGenre?.let(BrinkPodcastCharts::category) }
    val shelfCategories = remember(chartCategories) { BrinkPodcastCharts.shelves(chartCategories) }
    val categoryPills = remember(chartCategories) { BrinkPodcastCharts.pills(chartCategories) }
    val chartGenres = remember(shelfCategories, selectedCategory) {
        listOf<Int?>(null) + (shelfCategories.map { it.genre } + listOfNotNull(selectedCategory?.genre)).distinct()
    }
    val charts = rememberBrinkSearchCharts(model, storefront, chartGenres, showCharts && searchable, offline, chartRefresh)
    val followState = rememberUpdatedState(state)
    val discoverActions = rememberDiscoverActions(state, model, openChartShow, play, openRemoteEpisode)
    val searchLink = remember(query) { brinkSearchLink(query) }
    val linkOwnsResults = searchLink?.explicit == true
    val searchingBookmarks = bookmarkScope && state.bookmarks.isNotEmpty()
    LaunchedEffect(query, offline, searchable, searchingBookmarks) {
        // A pasted link is not a directory search term, and the Bookmarks scope never reaches the network.
        if (linkOwnsResults || searchingBookmarks) { model.stopSearch(); return@LaunchedEffect }
        if (offline) {
            if (!wasOffline) model.stopSearch()
            wasOffline = true
        } else if (searchable) {
            val reconnected = wasOffline
            wasOffline = false
            model.searchRemote(query, immediate = reconnected)
        }
    }
    val youtubeChannels = remember(query, category) {
        if (category == "All" && searchLink == null) BrinkYouTubeDirectory.matching(query) else emptyList()
    }
    fun putLink(link: String) {
        insertedLink = link
        input.edit { replace(0, length, link) }
    }
    val requestKey = BrinkSearchPolicy.requestKey(query)
    val remote = state.searchShows.takeIf { state.searchQuery == requestKey }.orEmpty()
    val correction = state.searchCorrection.takeIf { state.searchQuery == requestKey }
    // The last results seed the next visit: leaving Search drops its index, and coming back from a show used to
    // show online results first, then the library's matches seconds later, losing the scroll position.
    val resultsMemory = BrinkPageMemory.key("search")
    // A library scan takes seconds on an entry-level phone; a longer pause there keeps keystrokes from starting
    // scans that the next key only cancels.
    val debounceMs = if (rememberBrinkDeviceProfile().constrained) SEARCH_DEBOUNCE_CONSTRAINED_MS else SEARCH_DEBOUNCE_MS
    val derived by produceState(BrinkPageMemory.get(resultsMemory) ?: BrinkSearchPresentation(), query, category, state.shows, state.catalogVersion, state.restoring, state.followed, remote, correction, model.searchIndexGeneration) {
        if (query.isEmpty()) {
            value = BrinkSearchPresentation()
            return@produceState
        }
        // Each keystroke restarts this producer; waiting first means only the settled query scans the library.
        if (query.isNotBlank() && value.query != query) kotlinx.coroutines.delay(debounceMs)
        try {
            val searchesEpisodes = BrinkSearchPolicy.searchesEpisodes(query)
            var episodeIndex = if (searchesEpisodes) model.searchEpisodeIndex(wait = false) else null
            if (searchesEpisodes && episodeIndex == null) {
                // The first query of a visit: its shows don't wait for the episode index.
                val showsOnly = model.readCatalog { _, check ->
                    BrinkSearchPolicy.results(query, category, state.shows, state.followed, remote,
                        episodeSource = { emptySequence() }, checkActive = check, correction = correction)
                }
                value = BrinkSearchPresentation(query, category, showsOnly, partial = true)
                episodeIndex = model.searchEpisodeIndex()
            }
            val results = model.readCatalog { app, check ->
                BrinkSearchPolicy.results(query, category, state.shows, state.followed, remote,
                    episodeSource = { BrinkCatalogStore.browsePreviews(app, checkCurrent = check) }, checkActive = check,
                    correction = correction, episodeIndex = episodeIndex?.takeIf { it.epoch == BrinkStorage.restoreEpoch() }, readEpisodes = { refs -> BrinkCatalogStore.searchPreviews(app, refs, check) })
            }
            value = BrinkPageMemory.remember(resultsMemory, BrinkSearchPresentation(query, category, results))
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) {
            android.util.Log.w("BrinkSearch", "Library search did not finish: $failure")
            // Keep the last results while the catalog settles; a new query still counts as answered (with no library
            // matches) so the directory's rows, held until then, can show.
            if (value.query != query || value.category != category) value = BrinkSearchPresentation(query, category)
            else if (value.partial) value = value.copy(partial = false)
        }
    }
    val ready = derived.query == query && derived.category == category && !derived.partial
    // Keep the previous results on screen while the next keystroke computes; blanking them
    // tears down and rebuilds every visible row on each key.
    val shows = derived.results.shows
    val episodes = derived.results.episodes
    DisposableEffect(Unit) { onDispose { model.stopSearch(); model.releaseSearchIndex() } }
    LaunchedEffect(searchExpanded) { if (searchExpanded) model.prepareSearchIndex() }
    // Row callbacks read the latest query when invoked, so they stay the same instances across
    // keystrokes and visible result rows can skip recomposition while the user types.
    val currentQuery by rememberUpdatedState(query)
    fun leaveSearch(action: () -> Unit) {
        if (!searchExpanded) action()
        else searchScope.launch {
            searchBar.snapTo(0f)
            action()
        }
    }
    val submitSearch: () -> Unit = {
        // A link is previewed by its card; it is neither a directory search nor a recent search.
        if (brinkSearchLink(currentQuery)?.explicit != true && !searchingBookmarks) {
            model.searchRemote(currentQuery, immediate = true); model.recordSearch(currentQuery)
        }
        submittedQuery = currentQuery
        focus.clearFocus(); keyboard?.hide()
    }
    val currentShows by rememberUpdatedState(shows)
    val openShow: (String) -> Unit = { id ->
        (currentShows.firstOrNull { it.id == id } ?: followState.value.shows.firstOrNull { it.id == id })
            ?.let { recents.record(BrinkSearchRecents.show(it)) }
        model.recordSearch(currentQuery)
        focus.clearFocus()
        model.stopSearch()
        leaveSearch { show(id) }
    }
    // Held until this query's library scan is in: the directory often answers first, and the library's episodes,
    // chips and top result then landed above its rows seconds later, moving the row the listener was about to tap.
    val directoryEpisodes = remember(state.searchEpisodes, state.searchQuery, query, episodes, category, ready) {
        if (ready && state.searchQuery == BrinkSearchPolicy.requestKey(query)) BrinkRemoteEpisodes.visible(state.searchEpisodes, episodes, category) else emptyList()
    }
    val openDirectoryEpisode: (BrinkRemoteEpisode) -> Unit = { row ->
        model.recordSearch(currentQuery)
        focus.clearFocus()
        model.stopSearch()
        leaveSearch { openRemoteEpisode(row) }
    }
    val playResult: (Episode) -> Unit = {
        recents.record(BrinkSearchRecents.episode(it))
        model.recordSearch(currentQuery); focus.clearFocus(); leaveSearch { play(it) }
    }
    val crisis = remember(query, storefront) {
        BrinkCrisisSupport.resource(query, BrinkCrisisSupport.region(storefront, java.util.Locale.getDefault().country))
    }
    val suggestions = rememberBrinkSearchSuggestions(query, enabled = searchable && !searchingBookmarks &&
        submittedQuery != query && searchLink == null, recent = state.searchHistory, shows = state.shows,
        followed = state.followed, liveShows = shows, region = storefront)
    val bookmarkSearch = rememberBrinkBookmarkSearch(model, state.bookmarks, query, enabled = searchingBookmarks && query.isNotEmpty())
    val pickSuggestion: (String) -> Unit = { term ->
        input.edit { replace(0, length, term) }
        submittedQuery = term
        model.searchRemote(term, immediate = true); model.recordSearch(term)
        focus.clearFocus(); keyboard?.hide()
    }
    val openRecent: (BrinkRecentOpen) -> Unit = { item ->
        when {
            item.episode && openEpisode != null -> { recents.record(item); focus.clearFocus(); leaveSearch { openEpisode(item.id) } }
            item.episode -> Unit
            followState.value.shows.any { it.id == item.id } -> openShow(item.id)
            item.feedUrl.isNotBlank() -> { recents.record(item); focus.clearFocus(); leaveSearch {
                openChartShow(Show(item.id, item.title, item.subtitle, "", "", R.drawable.brink_podcast_placeholder, emptyList(),
                    feedUrl = item.feedUrl, artworkUrl = item.artworkUrl))
            } }
        }
    }
    var clearingHistory by remember { mutableStateOf(false) }
    val searchActions: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (input.text.isNotEmpty()) IconButton(shapes = IconButtonDefaults.shapes(), onClick = {
                haptic(false); input.edit { replace(0, length, "") }
            }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_clear_search_3b7ea5)) }
            if (!searchingBookmarks && input.text.isEmpty()) BrinkPhotoSearchButton(photoSearch, enabled = searchable && !offline)
            Box {
                var optionsOpen by remember { mutableStateOf(false) }
                BrinkMoreButton(stringResource(R.string.brink_design_search_options)) {
                    keyboard?.hide(); optionsOpen = true
                }
                BrinkMoreMenu(expanded = optionsOpen, onDismissRequest = { optionsOpen = false }) {
                    if (searchExpanded || !showCharts) {
                        listOf("All", "Technology", "Business", "News").forEach { option ->
                            BrinkMoreItem(text = { Text(if (option == "All") stringResource(R.string.brink_design_all_categories) else brinkUiLabel(option)) },
                                onClick = { feedback(BrinkHaptic.Selection); category = option; optionsOpen = false },
                                trailingIcon = if (category == option) ({ Icon(BrinkSymbols.Check, null) }) else null)
                        }
                        HorizontalDivider()
                    }
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_follow_an_rss_feed_2c49dc)) },
                        leadingIcon = { Icon(BrinkSymbols.AddLink, null) }, onClick = { optionsOpen = false; leaveSearch { addingFeed = true } })
                }
            }
        }
    }
    val unfollowShow: (Show) -> Unit = { picked ->
        val current = followState.value
        current.shows.firstOrNull { it.id in current.followed && (it.id == picked.id ||
            picked.feedUrl.isNotBlank() && it.feedUrl.trim().equals(picked.feedUrl.trim(), ignoreCase = true)) }?.let { model.follow(it.id) }
    }
    val searchFollowActions = remember(discoverActions) {
        BrinkDiscoverActions(open = { openShow(it.id) }, follow = discoverActions.follow, followed = discoverActions.followed)
    }
    val failure = state.searchError.takeIf { state.searchQuery == requestKey }?.let { stringResource(it) }
    val remoteLoading = !offline && (state.searching || state.searchQuery != requestKey)
    val loading = !ready || remoteLoading
    val anyEpisodes = episodes.isNotEmpty() || directoryEpisodes.isNotEmpty()
    // Library episodes are ready within a beat; the directory's shows take seconds and used to land above them,
    // pushing the episode the listener was reading down the page. Their section is held open while they load.
    val showsPending = searchable && remoteLoading && failure == null && !linkOwnsResults && anyEpisodes
    // The Shows preview's held loading space (see BrinkHeldSection); a new query, filter or category starts again.
    val showsHold = remember(query, resultsFilter, category) { BrinkHeldSectionState() }
    showsHold.pending = showsPending
    // The type chips stay while the preview holds its space, so an answer with no shows doesn't drop them from
    // above the episodes either; they go with the held space, once it is off screen.
    val mixedResults = query.isNotEmpty() && (shows.isNotEmpty() || showsPending || showsHold.holding) && anyEpisodes
    val activeFilter = if (mixedResults) resultsFilter else SearchResultsFilter.All
    val hasResults = shows.isNotEmpty() || anyEpisodes || youtubeChannels.isNotEmpty() || linkOwnsResults
    val retry: () -> Unit = { model.searchRemote(query, immediate = true) }
    val results: LazyListScope.() -> Unit = results@{
        if (state.bookmarks.isNotEmpty() && (query.isNotEmpty() || bookmarkScope)) item(key = "search-scope", contentType = "search-scope") {
            BrinkSearchScopePicker(bookmarkScope, choose = { bookmarkScope = it })
        }
        if (query.isEmpty()) {
            if (state.searchHistory.isNotEmpty() || recents.opens.isNotEmpty()) {
                item(key = "recent-heading", contentType = "heading") { Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.brink_ui_recent_searches_228c84), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { leaveSearch { clearingHistory = true } }) { Text(stringResource(R.string.brink_ui_clear_all_29a390)) }
                } }
                brinkRecentOpens(recents.opens, open = openRecent, remove = recents::remove)
                items(state.searchHistory, key = { "recent:$it" }, contentType = { "recent-search" }) { term ->
                    ListItem(onClick = { feedback(BrinkHaptic.Selection); input.edit { replace(0, length, term) } },
                        content = { Text(term, maxLines = 1) }, leadingContent = { Icon(BrinkSymbols.History, null) },
                        trailingContent = { IconButton(shapes = IconButtonDefaults.shapes(), onClick = { model.removeSearch(term) }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_remove_from_recent_searches_389121, term)) } })
                }
            } else if (searchExpanded) item(key = "search-start") {
                EmptyCollection(stringResource(R.string.brink_design_search_placeholder),
                    stringResource(R.string.brink_history_search_empty), icon = BrinkSymbols.Search,
                    style = BrinkEmptyStyle.Search, centerInList = true)
            }
            return@results
        }
        crisis?.let { resource -> item(key = "crisis-support", contentType = "crisis-support") { BrinkCrisisSupportBanner(resource) } }
        if (searchingBookmarks) {
            brinkBookmarkSearchResults(bookmarkSearch, state.bookmarks.size, query, playable = state.loaded && !state.restoring) { bookmark, episode ->
                focus.clearFocus()
                model.play(episode, club.cred.brink.thirdparty.bookmarkPlaybackTimeMs(bookmark.positionMs), source = BrinkAutoPlaySource.None)
            }
            return@results
        }
        // Three above live results, so the first show stays in view while typing; five when they are all there is.
        brinkSearchSuggestions(suggestions.take(if (shows.isNotEmpty() || episodes.isNotEmpty()) 3 else 5), pickSuggestion)
        if (searchLink != null) item(key = "search-link:${searchLink.link}", contentType = "search-link") {
            BrinkSearchLinkCard(searchLink, model, settleDelayMs = if (insertedLink == searchLink.link) 0L else 800L,
                modifier = Modifier.padding(top = BrinkSpacing.space100, bottom = BrinkSpacing.space100),
                onOpen = { id ->
                    // Only while the field still holds this link; the listener may have typed on since.
                    if (brinkSearchLink(currentQuery)?.link == searchLink.link) {
                        focus.clearFocus()
                        model.stopSearch()
                        input.edit { replace(0, length, "") }
                        leaveSearch { show(id) }
                    }
                })
        }
        // The card owns an explicit link's result and any retry, as on iOS.
        if (linkOwnsResults) return@results
        if (mixedResults) item(key = "result-types", contentType = "result-types") {
            BrinkSegmentedChoices(SearchResultsFilter.entries, activeFilter,
                Modifier.padding(horizontal = BrinkSpacing.space200), scrollable = true,
                colorScheme = monochromeColors(dark = LocalBrinkDarkTheme.current),
                label = { brinkUiLabel(it.name) }) { resultsFilter = it }
        }
        if (category != "All") item(key = "clear-category", contentType = "clear-category") {
            Box(Modifier.padding(horizontal = BrinkSpacing.space200)) {
                BrinkFilterPill(selected = true, onClick = { category = "All" }, label = {
                    Text(stringResource(R.string.brink_design_clear_category, brinkUiLabel(category)))
                })
            }
        }
        if (searchable) when {
            offline -> item(key = "search-offline", contentType = "search-status") {
                BrinkOfflineState(stringResource(if (hasResults) R.string.brink_empty_offline_saved_results
                    else R.string.brink_empty_offline_search), hasContent = hasResults, centerInList = true)
            }
            failure != null -> item(key = "search-failure", contentType = "search-status") {
                val title = stringResource(R.string.brink_ui_online_results_unavailable_d85aa9)
                val action = stringResource(R.string.brink_ui_retry_942087)
                if (hasResults) BrinkCollectionStatus(title, failure, BrinkSymbols.CloudOff, BrinkEmptyStyle.Search,
                    BrinkSymbols.Refresh, action, retry)
                else EmptyCollection(title, failure, icon = BrinkSymbols.CloudOff, style = BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(action, BrinkSymbols.Refresh, retry)
                }
            }
        }
        if (loading && !offline && !hasResults && failure == null) item(key = "search-loading", contentType = "skeleton") {
            Column {
                Box(Modifier.padding(horizontal = BrinkSpacing.space200)
                    .padding(top = BrinkSpacing.space200, bottom = BrinkSpacing.space100)) {
                    BrinkSkeletonLine(.36f, 20.dp)
                }
                BrinkRowSkeletons()
            }
        }
        if (correction != null && hasResults) item(key = "search-correction", contentType = "search-correction") {
            BrinkSearchCorrectionBanner(correction, onUse = { feedback(BrinkHaptic.Selection); input.edit { replace(0, length, correction) } })
        }
        val highlight = correction ?: query
        // The first show heads the page when the listener plainly named it, typos and all.
        val topShow = shows.firstOrNull()?.takeIf { activeFilter != SearchResultsFilter.Episodes && ready &&
            listOfNotNull(query, correction).any { typed -> BrinkSearchUnderstanding.leads(typed, BrinkSearchPolicy.normalizedText(it.title)) } }
        val allShows = if (topShow != null) shows.drop(1) else shows
        // Beside episodes, All shows a fixed handful of shows (Shows lists them all), so the section is the same
        // height whether it is loading, holds library matches or holds the directory's answer.
        val preview = activeFilter == SearchResultsFilter.All && anyEpisodes
        val showsTitle = R.string.brink_design_search_more_shows.takeIf { topShow != null || preview && showsPending }
            ?: R.string.brink_design_search_shows
        if (preview) {
            // One item, so it can keep its loading height. While the directory answers it is shaped like the
            // tallest answer: a top result (its card skeleton until one is known), the heading and two rows. A
            // shorter answer (no top result, or no shows at all) keeps that space until it can go unseen: once the
            // section is off screen, or with the motion scheme when the listener scrolls. Typing starts again.
            val topSlot = topShow != null || showsPending
            val listedShows = allShows.take(if (topSlot) SEARCH_SHOW_PREVIEW - 1 else SEARCH_SHOW_PREVIEW)
            val reservedShows = if (showsPending) (SEARCH_SHOW_PREVIEW - 1 - listedShows.size).coerceAtLeast(0) else 0
            val showsHeading = listedShows.isNotEmpty() || reservedShows > 0
            if (topSlot || showsHeading || showsHold.holding) item(key = "search-shows-preview", contentType = "shows-preview") {
                BrinkHeldSection(showsHold) {
                    if (topShow != null) BrinkSearchTopResult(topShow, highlight, searchFollowActions)
                    else if (showsPending) BrinkSearchTopResultSkeleton()
                    if (showsHeading) {
                        val title = stringResource(showsTitle)
                        // The heading always keeps room for its See all button, which arrives with the answer.
                        SectionHeading(title, topSpacing = BrinkSpacing.space200, minHeight = BrinkSectionActionHeight,
                            action = if (allShows.size > listedShows.size) ({ feedback(BrinkHaptic.Selection); resultsFilter = SearchResultsFilter.Shows }) else null)
                    }
                    listedShows.forEach { show -> key(show.id) { ShowRow(show, openShow, follow = searchFollowActions, highlight = highlight, unfollow = unfollowShow, share = model::shareShow) } }
                    // Same footprint as a show row with its follow button, so arrival swaps rows in place.
                    if (reservedShows > 0) BrinkRowSkeletons(count = reservedShows, trailing = true)
                }
            }
        } else {
            if (topShow != null) item(key = "top-result-${topShow.id}", contentType = "top-result") {
                BrinkSearchTopResult(topShow, highlight, searchFollowActions)
            }
            val reservedShows = if (showsPending && topShow == null && activeFilter != SearchResultsFilter.Episodes) {
                (1 - allShows.size).coerceAtLeast(0)
            } else 0
            if ((allShows.isNotEmpty() || reservedShows > 0) && activeFilter != SearchResultsFilter.Episodes) {
                item(key = "search-shows-title", contentType = "heading") {
                    SectionHeading(stringResource(showsTitle), topSpacing = BrinkSpacing.space200)
                }
                items(allShows, key = { row -> "show-${row.id}" }, contentType = { "show-row" }) { show ->
                    Box(Modifier.brinkAnimateItem(this)) {
                        ShowRow(show, openShow, follow = searchFollowActions, highlight = highlight, unfollow = unfollowShow, share = model::shareShow)
                    }
                }
                if (reservedShows > 0) item(key = "search-shows-pending", contentType = "skeleton") {
                    BrinkRowSkeletons(count = reservedShows, trailing = true)
                }
            }
        }
        if (activeFilter != SearchResultsFilter.Shows && episodes.isNotEmpty()) item(key = "search-episodes-title", contentType = "heading") { SectionHeading(stringResource(R.string.brink_ui_episodes_83f972), pluralStringResource(R.plurals.brink_queue_episodes, derived.results.episodeMatches, derived.results.episodeMatches)) }
        if (activeFilter != SearchResultsFilter.Shows) items(episodes, key = { "episode:" + it.id }, contentType = { "episode-row" }) { episode ->
            Column(Modifier.brinkAnimateItem(this)) {
                EpisodeRow(episode, state, { playResult(episode) }, { openShow(episode.showId) },
                    { model.enqueue(episode) }, { model.like(episode.id) }, onPlaylist = { model.requestPlaylist(episode.id) },
                    model = model, compactRow = true, horizontalPadding = BrinkSpacing.space100, openDetails = openEpisode?.let { open ->
                        {
                            model.recordSearch(query)
                            focus.clearFocus()
                            leaveSearch { open(episode.id) }
                        }
                    })
                BrinkSearchNotesExcerpt(episode.title, episode.description, highlight)
            }
        }
        if (activeFilter != SearchResultsFilter.Shows && query.isNotEmpty() && directoryEpisodes.isNotEmpty()) item(key = "search-directory-title", contentType = "heading") { SectionHeading(stringResource(R.string.brink_ui_episodes_from_all_podcasts_415fef), pluralStringResource(R.plurals.brink_queue_episodes, directoryEpisodes.size, directoryEpisodes.size)) }
        if (activeFilter != SearchResultsFilter.Shows && query.isNotEmpty()) items(directoryEpisodes, key = { "directory:" + it.feedUrl + "|" + it.guid.ifBlank { it.audio } }, contentType = { "directory-episode" }) { row ->
            val details = listOfNotNull(
                row.publishedAt.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
                row.durationMs.takeIf { it > 0 }?.let(::brinkDuration)).joinToString(" · ")
            // A plain row like the library's results above it; a pastel card per row sampled every cover while scrolling.
            club.cred.brink.thirdparty.PocketEpisodeRow(title = row.title, header = row.showTitle, status = details,
                artwork = { Cover(R.drawable.brink_podcast_placeholder, size = 56.dp, artworkUrl = row.artworkUrl) },
                trailing = {}, onClick = { feedback(BrinkHaptic.Press); openDirectoryEpisode(row) }, showDivider = false)
        }
        brinkYouTubeDirectory(youtubeChannels, youtubeExpanded, toggleExpanded = { youtubeExpanded = !youtubeExpanded },
            open = { channel -> feedback(BrinkHaptic.Selection); putLink(channel.webUrl) })
        if (searchable && !offline && !loading && !hasResults && failure == null) {
            item(key = "search-empty", contentType = "search-empty") {
                EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619),
                    stringResource(R.string.brink_ui_try_another_show_guest_or_topic_cb57d4), icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { input.edit { replace(0, length, "") } }
                }
            }
        }
    }
    val searchList = rememberLazyListState()
    val toggleDiscoverCategory: (BrinkChartCategory?) -> Unit = { chosen ->
        discoverGenre = brinkToggleDiscoverGenre(discoverGenre, chosen?.genre)
        searchScope.launch { searchList.scrollToItem(0) }
    }
    val expandedResultsList = rememberLazyListState()
    val holdSpec = MaterialTheme.motionScheme.defaultSpatialSpec<Float>()
    LaunchedEffect(showsHold, searchList, expandedResultsList, showsPending) {
        // The answer may have come in while the section was off screen; then its space goes at once.
        showsHold.update(scrolling = false, holdSpec)
        snapshotFlow { searchList.isScrollInProgress || expandedResultsList.isScrollInProgress }
            .collect { scrolling -> if (scrolling) showsHold.update(scrolling = true, holdSpec) }
    }
    val dark = LocalBrinkDarkTheme.current
    val searchScheme = MaterialTheme.colorScheme
    val fieldSurface = if (dark) searchScheme.surfaceContainerHigh else searchScheme.surfaceContainerLow
    val searchFieldColors = SearchBarDefaults.inputFieldColors(
        focusedContainerColor = fieldSurface,
        unfocusedContainerColor = fieldSurface,
        focusedTextColor = searchScheme.onSurface,
        unfocusedTextColor = searchScheme.onSurface,
        cursorColor = searchScheme.primary,
        focusedLeadingIconColor = searchScheme.onSurface,
        unfocusedLeadingIconColor = searchScheme.onSurfaceVariant,
        focusedTrailingIconColor = searchScheme.onSurfaceVariant,
        unfocusedTrailingIconColor = searchScheme.onSurfaceVariant,
        focusedPlaceholderColor = searchScheme.onSurfaceVariant,
        unfocusedPlaceholderColor = searchScheme.onSurfaceVariant,
    )
    val collapsedSearchColors = SearchBarDefaults.colors(
        containerColor = fieldSurface,
        dividerColor = searchScheme.outlineVariant.copy(alpha = if (dark) .28f else .4f),
        inputFieldColors = searchFieldColors,
    )
    val expandedSearchColors = SearchBarDefaults.colors(
        containerColor = searchScheme.background,
        dividerColor = searchScheme.outlineVariant.copy(alpha = if (dark) .28f else .4f),
        inputFieldColors = searchFieldColors,
    )
    val dockedSearchColors = SearchBarDefaults.colors(
        containerColor = searchScheme.surfaceContainerLow,
        dividerColor = searchScheme.outlineVariant.copy(alpha = if (dark) .28f else .4f),
        inputFieldColors = searchFieldColors,
    )
    val searchInputFocus = remember { androidx.compose.ui.focus.FocusRequester() }
    val searchInputKeyboard = LocalSoftwareKeyboardController.current
    val searchInput: @Composable () -> Unit = {
        val inputKeyboard = LocalSoftwareKeyboardController.current
        SearchBarDefaults.InputField(textFieldState = input, searchBarState = searchBar,
            onSearch = { submitSearch(); inputKeyboard?.hide() },
            modifier = Modifier.fillMaxWidth().focusRequester(searchInputFocus),
            colors = searchFieldColors,
            placeholder = { BrinkSearchTicker() },
            leadingIcon = {
                if (searchExpanded) IconButton(onClick = { searchScope.launch { searchBar.animateToCollapsed() } }, shapes = IconButtonDefaults.shapes()) {
                    Icon(BrinkSymbols.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
                } else Icon(BrinkSymbols.Search, null)
            },
            trailingIcon = searchActions)
    }
    LaunchedEffect(desktopSearchRequest) {
        if (desktopSearchRequest != null) {
            searchList.scrollToItem(0)
            searchBar.animateToExpanded()
            runCatching { searchInputFocus.requestFocus() }
            searchInputKeyboard?.show()
            onDesktopSearchFocused(desktopSearchRequest)
        }
    }
    LazyColumn(Modifier.fillMaxSize().imePadding(), state = searchList, contentPadding = brinkPageContentPadding()) {
        item(key = "search-header") {
            // The list owns the status inset. Keep the title and profile together when the
            // field, its two actions and Profile would compete for space at large font scales.
            val profileInBar = openProfile != null && inlineProfile && LocalDensity.current.fontScale < 1.4f
            Column(Modifier.padding(bottom = if (showCharts) BrinkSpacing.space150 else BrinkSpacing.space50)) {
                BrinkPageHeader(
                    title = if (showCharts) brinkUiLabel("Discover") else brinkUiLabel("Search"),
                    modifier = Modifier.padding(horizontal = BrinkSpacing.space200),
                    onProfile = if (profileInBar) null else openProfile,
                )
                AppBarWithSearch(
                    state = searchBar, inputField = searchInput,
                    windowInsets = WindowInsets(0),
                    contentPadding = PaddingValues(horizontal = BrinkSpacing.space100),
                    colors = SearchBarDefaults.appBarWithSearchColors(
                        searchBarColors = collapsedSearchColors, appBarContainerColor = searchScheme.background),
                    actions = if (profileInBar) ({
                        BrinkProfileButton(checkNotNull(openProfile))
                    }) else null,
                )
            }
        }
        if (showCharts) {
            if (searchable) brinkSearchCharts(storefront, state.librarySettings.region, categoryPills, shelfCategories,
                selectedCategory, charts, offline, discoverActions,
                onCategory = toggleDiscoverCategory, onCategoryChart = openCategoryChart,
                onNetwork = openNetwork, onAllNetworks = openNetworks,
                onAllCategories = { choosingCategory = true },
                onRegion = { region -> model.updateLibrarySettings { it.copy(region = region) } },
                retry = { chartRefresh++ })
        } else if (!searchExpanded) results()
    }
    androidx.activity.compose.BackHandler(showCharts && discoverGenre != null && !searchExpanded) { toggleDiscoverCategory(null) }
    if (choosingCategory) BrinkDiscoverCategoriesSheet(discoverGenre, onPick = { category ->
        choosingCategory = false
        if (category.genre != discoverGenre) toggleDiscoverCategory(category)
    }, onDismiss = { choosingCategory = false })
    val expandedResults: @Composable ColumnScope.() -> Unit = {
        val sizing = if (docked) Modifier.heightIn(max = 420.dp) else Modifier.weight(1f)
        LazyColumn(sizing.fillMaxWidth().imePadding().navigationBarsPadding(), state = expandedResultsList,
            contentPadding = PaddingValues(top = BrinkSpacing.space100, bottom = BrinkSpacing.space200),
            content = results)
    }
    if (docked) ExpandedDockedSearchBarWithGap(searchBar, searchInput, colors = dockedSearchColors, content = expandedResults)
    else ExpandedFullScreenContainedSearchBar(searchBar, searchInput, colors = expandedSearchColors, content = expandedResults)
    BrinkPhotoSearch(photoSearch) { found ->
        input.edit { replace(0, length, found) }
        submittedQuery = found
        model.searchRemote(found, immediate = true); model.recordSearch(found)
        searchScope.launch { searchBar.animateToExpanded() }
    }
    if (clearingHistory) BrinkAlertDialog(onDismissRequest = { clearingHistory = false }, title = { Text(stringResource(R.string.brink_ui_clear_recent_searches_7c4fe3)) },
        text = { Text(stringResource(R.string.brink_ui_your_search_history_on_this_phone_will_be_removed_5c840a)) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { clearingHistory = false; model.clearSearchHistory(); recents.clear() }) { Text(stringResource(R.string.brink_ui_clear_83b12c)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { clearingHistory = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (addingFeed) {
        val normalizedFeed = remember(feedUrl) { BrinkFeedUrlPolicy.normalize(feedUrl) }
        // The link goes into Search, whose card previews the show (or asks for its password) before Add.
        val submit = {
            haptic(true)
            normalizedFeed?.let { link ->
                putLink(link)
                searchScope.launch { searchBar.animateToExpanded() }
            }
            addingFeed = false; feedUrl = ""
        }
        val focus = remember { androidx.compose.ui.focus.FocusRequester() }
        LaunchedEffect(Unit) { focus.requestFocus() }
        BrinkAlertDialog(onDismissRequest = { addingFeed = false }, title = { Text(stringResource(R.string.brink_ui_follow_an_rss_feed_2c49dc)) },
        text = { OutlinedTextField(value = feedUrl, onValueChange = { feedUrl = it.take(2048) }, label = { Text(stringResource(R.string.brink_ui_https_ab04e2)) },
            singleLine = true, modifier = Modifier.focusRequester(focus),
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
                imeAction = androidx.compose.ui.text.input.ImeAction.Done, autoCorrectEnabled = false),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (normalizedFeed != null) submit() }), shape = brinkInputShape()) },
        confirmButton = {
            TextButton(shapes = ButtonDefaults.shapes(), enabled = normalizedFeed != null, onClick = submit) {
                Text(stringResource(if (normalizedFeed != null && BrinkYouTubeFeedUrl.isYouTubeLink(normalizedFeed)) R.string.brink_youtube_lookup
                    else R.string.brink_ui_follow_641d1e))
            }
        },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { addingFeed = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

@Composable
internal fun ShowScreen(show: Show, state: BrinkState, model: BrinkViewModel, book: BrinkFoldSplit?, openShow: (String) -> Unit = {},
    onBack: () -> Unit, onToolbarScrolled: (Boolean) -> Unit, onOpenEpisode: (String) -> Unit, play: (Episode) -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The shell has already isolated one usable panel for every non-book fold.
        val split = book ?: BrinkAdaptivePolicy.showSplit(maxWidth.value, maxHeight.value, null, rtl)
        ShowScreenContent(show, state, model, openShow, onBack, onToolbarScrolled, onOpenEpisode, play, split)
    }
}

/**
 * Fades full-bleed artwork (and the toolbar continuing its top colour) into the page at the pane's trailing edge,
 * as its bottom edge already does, so it blends into the episode pane instead of ending in a hard line.
 * [squareTop] limits the fade to the square cover at the top of the header.
 */
private fun Modifier.brinkTrailingBlend(page: Color, rtl: Boolean, squareTop: Boolean = false): Modifier = drawWithContent {
    drawContent()
    val height = if (squareTop) minOf(size.width, size.height) else size.height
    drawRect(brinkTrailingBlendBrush(page, rtl, size.width), size = androidx.compose.ui.geometry.Size(size.width, height))
}

/** Material's small top app bar height, which the floating split-page buttons occupy. */
private val ShowToolbarHeight = 64.dp

/** With [split], the show's artwork and identity hold the leading pane and its episodes scroll in the trailing one. */
@Composable
private fun ShowScreenContent(show: Show, state: BrinkState, model: BrinkViewModel, openShow: (String) -> Unit,
    onBack: () -> Unit, onToolbarScrolled: (Boolean) -> Unit, onOpenEpisode: (String) -> Unit, play: (Episode) -> Unit,
    split: BrinkFoldSplit?) {
    var filterKey by rememberSaveable(show.id) { mutableStateOf(BrinkShowFilter.Episodes.key) }
    val filter = BrinkShowFilter.entries.firstOrNull { it.key == filterKey } ?: BrinkShowFilter.Episodes
    val showResources = androidx.compose.ui.platform.LocalResources.current
    val numberedPodcast = remember(showResources) { { number: Int -> showResources.getString(R.string.brink_show_link_podcast_numbered, number) } }
    // iPhone Hide Played and Archived off: show pages open with archived episodes listed.
    var showArchived by rememberSaveable(show.id) { mutableStateOf(state.librarySettings.showArchived || !state.playbackSettings.hidePlayedArchived) }
    var bookmarks by rememberSaveable(show.id) { mutableStateOf(false) }
    var showDetails by rememberSaveable(show.id) { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val refreshing = show.id in state.loadingShows
    val loadError = state.showLoadErrors[show.id]?.let { stringResource(it) }
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    var refreshOnReconnect by remember(show.id) { mutableStateOf(false) }
    LaunchedEffect(offline, loadError) {
        if (offline && loadError != null) refreshOnReconnect = true
        if (!offline && refreshOnReconnect) {
            refreshOnReconnect = false
            model.refreshShow(show.id)
        }
    }
    val listState = rememberLazyListState()
    val hasShowLinks = show.podroll.isNotEmpty() || show.publisherFeeds.isNotEmpty()
    val firstEpisodeRow = (if (split != null) 2 else 4 + (if (hasShowLinks) 1 else 0)) + (if (loadError != null) 1 else 0)
    // The season chip: iPhone's season filter. Its picker lists seasons from the lightweight browse keys.
    val seasons = rememberBrinkShowSeasons(show.id, state.catalogVersion, model)
    var seasonFilter by rememberSaveable(show.id) { mutableStateOf<Int?>(null) }
    val season = seasonFilter?.takeIf { selected -> seasons.any { it.number == selected } }
    val episodes = rememberBrinkShowEpisodes(show, filter, state, model, listState, firstEpisodeRow, includeArchived = showArchived,
        season = season)
    val index = episodes.index
    val hasEpisodes = (index?.sourceCount ?: 0) > 0
    // iPhone "Search this podcast": typed words match titles and notes across the whole saved catalogue.
    var searching by rememberSaveable(show.id) { mutableStateOf(false) }
    var showQuery by rememberSaveable(show.id) { mutableStateOf("") }
    val showContext = androidx.compose.ui.platform.LocalContext.current
    val legacyOrder = state.showPreferences[show.id]?.sortOrder ?: BrinkShowSortOrder.Newest
    val displaySort by produceState<BrinkShowEpisodeSort?>(null, show.id, legacyOrder, state.showDisplayVersion) {
        value = try { withContext(Dispatchers.IO) { BrinkShowDisplayStore.effective(showContext, show.id, legacyOrder).settings.sort } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    val searchWords = BrinkShowSearch.words(showQuery)
    val searchActive = searching && searchWords.sumOf { it.length } >= BrinkShowSearch.MIN_QUERY
    val searchResults by produceState<List<Episode>?>(null, searchActive, showQuery, show.id, state.catalogVersion, displaySort) {
        if (!searchActive) { value = null; return@produceState }
        kotlinx.coroutines.delay(200)
        value = try {
            model.readCatalog { app, check -> BrinkShowSearch.search(BrinkCatalogStore.browsePreviews(app, show.id, check), showQuery, displaySort) }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
    }
    // The show's episode IDs (no bodies) for the hidden-episodes footer, the Liked pill and the listened toggle.
    val showIds by produceState<List<String>?>(null, show.id, state.catalogVersion) {
        value = try { model.readCatalog { app, _ -> BrinkCatalogStore.episodeIds(app, show.id).toList() } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    val hiddenCounts by produceState(BrinkShowHiddenCounts.None, showIds, state.completed, state.archived) {
        val ids = showIds ?: return@produceState
        value = withContext(Dispatchers.Default) { BrinkShowHiddenCounts.of(ids.asSequence(), state.completed, state.archived) }
    }
    val anyLiked by produceState(false, showIds, state.liked) {
        val ids = showIds ?: return@produceState
        value = state.liked.isNotEmpty() && withContext(Dispatchers.Default) { ids.any { it in state.liked } }
    }
    val allListened by produceState(false, showIds, state.completed) {
        val ids = showIds ?: return@produceState
        value = ids.isNotEmpty() && withContext(Dispatchers.Default) { ids.all { it in state.completed } }
    }
    val publisherUnavailable = refreshing && offline && !hasEpisodes
    val waitingForEpisodes = episodes.visibleCount == 0 && episodes.error == null &&
        (loadError == null || hasEpisodes) && !publisherUnavailable && (episodes.loading || refreshing)
    val density = LocalDensity.current
    val topInset = LocalBrinkPageTopInset.current
    // The page scrolls from the very top: artwork runs under the status bar and the bar's buttons float over it.
    // The bar counts as scrolled once the artwork has left the space beneath it.
    val barBottomPx = with(density) { (topInset + ShowToolbarHeight).roundToPx() }
    val scrolledUnderBar by remember(listState, barBottomPx) { derivedStateOf {
        listState.brinkScrolledPast("show-header", index = 1, barBottomPx = barBottomPx)
    } }
    val updateToolbar by rememberUpdatedState(onToolbarScrolled)
    LaunchedEffect(listState, split == null) {
        snapshotFlow { split == null && scrolledUnderBar }.collect { updateToolbar(it) }
    }
    val selection = rememberBrinkEpisodeSelection("show:${show.id}:${filter.key}")
    val shownIds = if (selection.active) remember(index, episodes.visibleCount) {
        List(minOf(episodes.visibleCount, PocketCastsSelectionPolicy.LIMIT)) { requireNotNull(index).idAt(it) }
    } else emptyList()
    LaunchedEffect(selection, shownIds) { selection.order = shownIds }
    LaunchedEffect(searching) { if (searching) selection.clear() }
    LaunchedEffect(index, selection.active) {
        if (index == null || !selection.active || selection.ids.isEmpty()) return@LaunchedEffect
        val selected = selection.ids.toSet()
        val count = episodes.visibleCount
        val retained = withContext(Dispatchers.Default) {
            (0 until count).asSequence().map { index.idAt(it) }.filter { it in selected }.take(selected.size).toSet()
        }
        selection.prune(retained + (selection.ids - selected))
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
    val bottomInset = LocalBrinkPageBottomInset.current
    val selectionInset = selection.toolbarInset()
    // The bar floats over the top of the list, so by geometry alone its buttons tied with the list (both start at the
    // top edge) and the order screen readers walk changed as rows scrolled beneath it. As its own traversal group
    // placed first, Back, Play and More always come before the page and are sorted on their own.
    val toolbar: @Composable (Boolean) -> Unit = { scrolled ->
        Box(Modifier.semantics { isTraversalGroup = true; traversalIndex = -1f }) {
            BrinkArtworkDetailToolbar(onBack = onBack, topInset = topInset, scrolled = scrolled, transparent = true) {
                BrinkShowPageActions(show, state, model, hasEpisodes, allListened = allListened) { playEpisode(it) }
            }
        }
    }
    val paneScroll = if (split != null) rememberScrollState() else null
    val showExtension = rememberArtworkExtension(split != null, show.artworkUrl)
    val header: @Composable () -> Unit = {
        BrinkShowHeader(show, extension = showExtension, artworkMotion = Modifier.brinkArtworkParallax(listState,
            if (paneScroll == null) topInset + ShowToolbarHeight else 0.dp, separateExtension = true, paneScroll = paneScroll),
            onShowDetails = { feedback(BrinkHaptic.Press); showDetails = true },
            followed = show.id in state.followed) { sideBySide ->
            BrinkShowHeaderActions(show, state, model, alignStart = sideBySide)
        }
    }
    val links: @Composable () -> Unit = {
            Column(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                if (show.publisherFeeds.isNotEmpty()) {
                    val publisherLabels = remember(show.publisherFeeds, state.shows, numberedPodcast) { BrinkShowLinksPolicy.labels(show.publisherFeeds, state.shows, numberedPodcast) }
                    Text(stringResource(R.string.brink_ui_publisher_network_55541f), Modifier.padding(horizontal = BrinkSpacing.space300), style = MaterialTheme.typography.titleSmall)
                    LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.space300), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        items(show.publisherFeeds, key = { it.feedUrl }) { publisher ->
                            BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); model.openFeed(publisher.feedUrl, openShow) },
                                label = { Text(publisherLabels[publisher.feedUrl].orEmpty(), maxLines = 1) },
                                leadingIcon = { Icon(BrinkSymbols.Hub, null, Modifier.size(18.dp)) })
                        }
                    }
                }
                if (show.podroll.isNotEmpty()) {
                    val podrollLabels = remember(show.podroll, state.shows, numberedPodcast) { BrinkShowLinksPolicy.labels(show.podroll, state.shows, numberedPodcast) }
                    Text(stringResource(R.string.brink_ui_recommended_by_this_show_ae1637), Modifier.padding(horizontal = BrinkSpacing.space300), style = MaterialTheme.typography.titleSmall)
                    LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.space300), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        items(show.podroll, key = { it.feedUrl }) { pick ->
                            BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); model.openFeed(pick.feedUrl, openShow) },
                                label = { Text(podrollLabels[pick.feedUrl].orEmpty(), maxLines = 1) },
                                leadingIcon = { Icon(BrinkSymbols.Podcasts, null, Modifier.size(18.dp)) })
                        }
                    }
                }
            }
    }
    Box(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize()) {
        if (split != null) {
            // The pane scrolls on its own when the identity outgrows a short window. Its top keeps the cover's colour
            // strip; the bar's buttons float across both panes (Back top-start, Play and More top-end).
            val pageColor = MaterialTheme.colorScheme.background
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Column(Modifier.width(split.first.dp).fillMaxHeight()) {
                BrinkArtworkDetailToolbar(onBack = onBack, topInset = topInset, blendTrailing = true, buttons = false)
                Column(Modifier.weight(1f).verticalScroll(requireNotNull(paneScroll))
                    .padding(bottom = bottomInset + BrinkSpacing.space300)) {
                    // The cover is square and full-width in this pane, so its height is the pane's width.
                    Box(Modifier.brinkTrailingBlend(pageColor, rtl, squareTop = true)) { header() }
                    if (hasShowLinks) links()
                }
            }
            if (split.gap > 0f) Spacer(Modifier.width(split.gap.dp))
        }
        BrinkShowPullToRefresh(refreshing, enabled = show.feedUrl.isNotBlank() && show.id != "local-files" && !offline &&
            !state.restoring && !selection.active, indicatorTop = topInset + ShowToolbarHeight,
            modifier = Modifier.weight(1f).fillMaxHeight(), refresh = { model.refreshShow(show.id) }) {
        LazyColumn(Modifier.fillMaxSize().brinkVelocityRate()
            .then(if (split == null) Modifier.brinkProgressiveTopBlur(listState, topInset + ShowToolbarHeight) else Modifier),
            state = listState,
            contentPadding = PaddingValues(top = if (split != null) topInset + ShowToolbarHeight + BrinkSpacing.space100 else 0.dp,
                bottom = bottomInset + selectionInset + BrinkSpacing.space300)) {
        if (split == null) {
            item(key = "show-top-extension") { BrinkStretchedTop(topInset + ShowToolbarHeight, showExtension) }
            item(key = "show-header") { header() }
            if (hasShowLinks) item(key = "show-links") { links() }
        }
        item(key = "show-filters") {
            val searchWidth = with(density) { 48.dp.roundToPx() }
            androidx.compose.animation.AnimatedVisibility(
                visible = searching,
                enter = androidx.compose.animation.expandHorizontally(expandFrom = Alignment.Start, initialWidth = { searchWidth }),
                exit = androidx.compose.animation.ExitTransition.None,
                modifier = Modifier.padding(horizontal = BrinkSpacing.space300),
            ) {
                BrinkShowSearchField(showQuery, { showQuery = it }, close = { searching = false; showQuery = "" })
            }
            if (!searching) LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.space300),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                if (hasEpisodes) item(key = "search") {
                    FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); searching = true },
                        shapes = IconButtonDefaults.shapes()) {
                        Icon(BrinkSymbols.Search, stringResource(R.string.brink_p15_search_episodes))
                    }
                }
                // iPhone offers Liked only once something in the show is liked, and All episodes only while played or
                // archived episodes are hidden; Episodes then reads "Current episodes".
                val somethingHidden = hiddenCounts.played + hiddenCounts.archived > 0
                val filters = BrinkShowFilter.entries.filter { (it != BrinkShowFilter.Liked || anyLiked || filter == it) &&
                    (it != BrinkShowFilter.All || somethingHidden || filter == it) }
                item(key = "episode-filters") {
                    BrinkConnectedRow(filters.size, weight = { 0f }) { index, segment ->
                        val option = filters[index]
                        BrinkSelectionChip(filter == option, { filterKey = option.key }, modifier = segment.modifier,
                            shapes = segment.shapes, interactionSource = segment.source, label = {
                                Text(stringResource(if (option == BrinkShowFilter.Episodes && somethingHidden)
                                    R.string.brink_p15_current_episodes else option.label), Modifier.wrapContentWidth(unbounded = true))
                            })
                    }
                }
                if (seasons.size > 1) item(key = "season") { BrinkShowSeasonPill(seasons, season) { seasonFilter = it } }
                if (filter == BrinkShowFilter.Episodes) item { BrinkFilterPill(selected = showArchived, onClick = { showArchived = !showArchived },
                    label = { Text(stringResource(R.string.brink_ui_show_archived_e9de9f)) }, leadingIcon = { Icon(BrinkSymbols.Inventory2, null, Modifier.size(18.dp)) },
                    artwork = true) }
                item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); bookmarks = true },
                    label = { Text(stringResource(R.string.brink_ui_bookmarks_96316f)) }, leadingIcon = { Icon(BrinkSymbols.BookmarkBorder, null, Modifier.size(18.dp)) }) }
            }
        }
        item(key = "show-episode-count") {
            FlowRow(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300),
                horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                val results = searchResults
                if (searching) {
                    if (searchActive && results != null) Text(pluralStringResource(R.plurals.brink_p15_show_search_results, results.size, results.size),
                        style = MaterialTheme.typography.titleMediumEmphasized)
                    else Spacer(Modifier.height(48.dp))
                } else if (waitingForEpisodes) BrinkSkeletonLine(.44f, 14.dp)
                else Text(pluralStringResource(R.plurals.brink_queue_episodes, episodes.total, episodes.total), style = MaterialTheme.typography.titleMediumEmphasized)
                if (!selection.active && !searching) {
                    // One tap to the show's order, as on iPhone; choosing one gives the show its own list settings.
                    var sortMenu by remember { mutableStateOf(false) }
                    val actionColors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurface)
                    BrinkConnectedRow(2, scrollable = true, compression = BrinkSpacing.space0) { index, segment ->
                        if (index == 0) Box(segment.modifier) {
                            TextButton(onClick = { feedback(BrinkHaptic.Press); sortMenu = true }, colors = actionColors,
                                enabled = displaySort != null && !state.restoring, modifier = Modifier.heightIn(min = 48.dp),
                                contentPadding = PaddingValues(horizontal = BrinkSpacing.space100),
                                interactionSource = segment.source, shapes = segment.buttonShapes) {
                                Icon(BrinkSymbols.Sort, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(BrinkSpacing.space50))
                                Text(stringResource(R.string.brink_p15_sort))
                            }
                            BrinkMoreMenu(sortMenu, { sortMenu = false }) {
                                BrinkShowEpisodeSort.entries.forEachIndexed { index, order ->
                                    BrinkMenuChoice(index, BrinkShowEpisodeSort.entries.size, order == displaySort, text = { Text(brinkUiLabel(brinkShowSortLabel(order))) },
                                        onClick = {
                                            sortMenu = false
                                            if (order != displaySort) { feedback(BrinkHaptic.Selection); model.updateShowDisplaySort(show.id, order, false, legacyOrder) }
                                        })
                                }
                            }
                        } else TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() }, colors = actionColors,
                            enabled = !state.bulkWorking && !state.restoring && episodes.visibleCount > 0,
                            contentPadding = PaddingValues(horizontal = BrinkSpacing.space100),
                            modifier = segment.modifier.heightIn(min = 48.dp), interactionSource = segment.source, shapes = segment.buttonShapes) {
                            Text(stringResource(R.string.brink_ui_select_2a7802))
                        }
                    }
                }
            }
        }
        if (loadError != null) item(key = "refresh-error") {
            when {
                offline -> BrinkOfflineState(stringResource(if (hasEpisodes) R.string.brink_empty_offline_show_saved
                    else R.string.brink_empty_offline_show), hasContent = hasEpisodes, centerInList = true)
                hasEpisodes -> BrinkCollectionStatus(stringResource(R.string.brink_empty_show_refresh_failed), loadError,
                    BrinkSymbols.CloudOff, BrinkEmptyStyle.Collection, BrinkSymbols.Refresh,
                    stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) { model.refreshShow(show.id) }
                else -> EmptyCollection(stringResource(R.string.brink_empty_show_load_failed), loadError, icon = BrinkSymbols.CloudOff, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), BrinkSymbols.Refresh) { model.refreshShow(show.id) }
                }
            }
        }
        if (searching) {
            val results = searchResults
            when {
                !searchActive -> item(key = "show-search-hint") {
                    Text(stringResource(R.string.brink_p15_show_search_hint), Modifier.fillMaxWidth().padding(BrinkSpacing.space300),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                results == null -> item(key = "show-search-loading") { BrinkRowSkeletons(episode = true, card = true, rowHeight = 80.dp) }
                results.isEmpty() -> item(key = "show-search-empty") {
                    EmptyCollection(stringResource(R.string.brink_p15_show_search_none), stringResource(R.string.brink_p15_show_search_none_body),
                        icon = BrinkSymbols.Search, centerInList = true)
                }
                else -> {
                    items(results, key = { "episode:" + it.id }, contentType = { "episode" }) { episode ->
                        Box(Modifier.brinkAnimateItem(this)) {
                            BrinkShowEpisodeItem(episode, rowState, model, selection,
                                show.artworkUrl, episodeArtwork,
                                openDetails = onOpenEpisode, play = { playEpisode(it) })
                        }
                    }
                    if (results.size == BrinkShowSearch.LIMIT) item(key = "show-search-capped") {
                        Text(stringResource(R.string.brink_p15_show_search_capped, BrinkShowSearch.LIMIT), Modifier.fillMaxWidth().padding(BrinkSpacing.space300),
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (index != null && !searching) items(episodes.rowCount, key = index::rowKey,
            contentType = { if (index.rowLabel(it) == null) "episode" else "episode-group" }) { row ->
            Box(Modifier.brinkAnimateItem(this)) {
                val label = index.rowLabel(row)
                // The episode query names groups in English ("Season 2"); seasons are numbered here, the rest map by label.
                val season = label?.removePrefix("Season ")?.takeIf { it != label }?.toIntOrNull()
                if (label != null) SectionHeading(if (season != null) stringResource(R.string.brink_episode_season_number, season)
                    else brinkUiLabel(label), horizontal = BrinkSpacing.space300)
                else {
                    val episode = episodes.previewAt(index.episodePosition(row))
                    if (episode == null) {
                        if (episodes.error == null) BrinkSkeletonRow(episode = true, card = true, rowHeight = 80.dp)
                        else Spacer(Modifier.fillMaxWidth().height(88.dp))
                    }
                    else BrinkShowEpisodeItem(episode, rowState, model, selection,
                        show.artworkUrl, episodeArtwork,
                        openDetails = onOpenEpisode,
                        play = { playEpisode(it) })
                }
            }
        }
        if (episodes.error != null && !searching) item(key = "episode-query-error") {
            Column(Modifier.padding(BrinkSpacing.space300)) {
                Text(stringResource(episodes.error), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(shapes = ButtonDefaults.shapes(), onClick = episodes.retry) { Text(stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) }
            }
        }
        if (episodes.hasMore && !searching) item(key = "load-more") {
            TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptic(false); episodes.more() }, enabled = episodes.error == null,
                modifier = Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) { Text(stringResource(R.string.brink_label_load_more_episodes_of, episodes.visibleCount, episodes.total)) }
        }
        // iPhone: under the last Current episode, what the list leaves out and where to find it.
        if (!searching && filter == BrinkShowFilter.Episodes && season == null && episodes.visibleCount > 0 && !episodes.hasMore)
            item(key = "show-hidden-footer") {
                BrinkShowHiddenFooter(hiddenCounts, archivedShown = showArchived,
                    viewCompleted = { feedback(BrinkHaptic.Selection); filterKey = BrinkShowFilter.Completed.key },
                    viewArchived = { feedback(BrinkHaptic.Selection); filterKey = BrinkShowFilter.Archived.key })
            }
        if (searching) Unit
        else if (waitingForEpisodes) item(key = "show-loading") {
            BrinkRowSkeletons(episode = true, card = true, rowHeight = 80.dp)
        } else if (episodes.visibleCount == 0 && episodes.error == null && (loadError == null || hasEpisodes)) item(key = "show-empty") {
            when {
                publisherUnavailable -> BrinkOfflineState(stringResource(R.string.brink_empty_offline_show), centerInList = true)
                // Episodes lists what's left to hear. A fully played show said "No episodes available" and offered a
                // refresh, as if its feed were empty.
                filter == BrinkShowFilter.Episodes && hasEpisodes -> EmptyCollection(stringResource(R.string.brink_library_caught_up),
                    stringResource(if (showArchived) R.string.brink_ui_played_episodes_are_under_completed_a8439e
                        else R.string.brink_ui_played_episodes_are_under_completed_arch_5e49d4),
                    icon = BrinkSymbols.CheckCircle, action = {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_show_completed_200034), BrinkSymbols.CheckCircle) { feedback(BrinkHaptic.Selection); filterKey = BrinkShowFilter.Completed.key }
                    }, centerInList = true)
                else -> {
                    val (title, message, icon) = when (filter) {
                        BrinkShowFilter.Completed -> Triple(R.string.brink_empty_completed, R.string.brink_empty_completed_support, BrinkSymbols.CheckCircle)
                        BrinkShowFilter.Archived -> Triple(R.string.brink_empty_archived, R.string.brink_empty_archived_support, BrinkSymbols.Archive)
                        BrinkShowFilter.Liked -> Triple(R.string.brink_empty_liked, R.string.brink_empty_liked_support, BrinkSymbols.FavoriteBorder)
                        BrinkShowFilter.InProgress -> Triple(R.string.brink_empty_in_progress, R.string.brink_empty_in_progress_support, BrinkSymbols.PauseCircleOutline)
                        BrinkShowFilter.Episodes, BrinkShowFilter.All -> Triple(R.string.brink_empty_show_episodes, 0, BrinkSymbols.Podcasts)
                    }
                    val refresh: (@Composable () -> Unit)? = if (filter == BrinkShowFilter.Episodes && show.feedUrl.isNotBlank() && !offline) ({
                        BrinkEmptyAction(stringResource(R.string.brink_ui_refresh_show_8afdef), BrinkSymbols.Refresh) { model.refreshShow(show.id) }
                    }) else null
                    EmptyCollection(stringResource(title), if (message == 0) "" else stringResource(message), icon = icon, action = refresh, centerInList = true)
                }
            }
        }
    }
        }
        }
        if (split != null) toolbar(false)
        else {
            BrinkProgressiveTopScrim(listState, topInset + ShowToolbarHeight)
            toolbar(scrolledUnderBar)
        }
        Box(Modifier.fillMaxSize().padding(start = if (split == null) BrinkSpacing.space0 else (split.first + split.gap).dp)) {
            BrinkBulkSelectionBar(selection, state, model, shownIds)
        }
    }

    if (showDetails) BrinkShowDetailsSheet(show) { showDetails = false }
    if (bookmarks) BrinkShowBookmarksPage(show, state, model, onOpenEpisode) { bookmarks = false }
}

@Composable
internal fun CollectionScreen(title: String, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit,
    onBack: (() -> Unit)? = null, playFrom: ((Episode, BrinkAutoPlaySource) -> Unit)? = null, opening: Int = 0,
    openInbox: (() -> Unit)? = null, openDownloadSettings: (() -> Unit)? = null,
    openSettings: ((BrinkSettingsCategory) -> Unit)? = null) {
    when (title) {
        "Continue Listening" -> BrinkContinueListeningScreen(state, model, { onBack?.invoke() }, openEpisode, show, play)
        "Downloads" -> BrinkDownloadsScreen(state, model, play, show, openEpisode, onBack, openInbox, openDownloadSettings)
        "History" -> BrinkHistoryScreen(state, model, play, show, openEpisode, onBack)
        "Bookmarks" -> BrinkBookmarksScreen(state, model, openEpisode, show, onClose = onBack, openSettings = openSettings)
        "Up Next" -> BrinkUpNext(state, model, play, show, openEpisode, openInbox = openInbox, onBack = onBack)
        "Playlists" -> PlaylistsScreen(state, model, play, show, onBack, openEpisode, playFrom, opening)
        else -> BrinkSavedEpisodeCollection(title, state, model, play, show, openEpisode, onBack)
    }
}

@Composable
internal fun SettingsScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, initialCategory: String?,
    onBackup: () -> Unit, onImportOpml: () -> Unit = {}, onRestore: () -> Unit = {}, openMix: () -> Unit = {}) {
    var legal by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val twoPane = BrinkAdaptivePolicy.settingsTwoPane(maxWidth.value, maxHeight.value)
        BrinkSubpageTransition(legal, depth = { if (it) 1 else 0 }, label = "Settings licences") { open ->
            if (open) {
                androidx.activity.compose.BackHandler { legal = false }
                BrinkOpenSourceScreen { legal = false }
            } else BrinkSettingsContent(state, model, onBack, initialCategory, onBackup, onImportOpml, onRestore,
                twoPane = twoPane, onLicenses = { legal = true }, openMix = openMix)
        }
    }
}

@Composable
private fun BrinkSettingsContent(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, initialCategory: String?,
    onBackup: () -> Unit, onImportOpml: () -> Unit, onRestore: () -> Unit, twoPane: Boolean, onLicenses: () -> Unit, openMix: () -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    var page by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
    val backFromCategory: () -> Unit = { if (initialCategory != null) onBack() else page = null }
    androidx.activity.compose.BackHandler(!twoPane && page != null, onBack = backFromCategory)
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
    var personalizing by rememberSaveable { mutableStateOf(false) }
    var playlists by rememberSaveable { mutableStateOf(false) }
    var repairDownloads by rememberSaveable { mutableStateOf(false) }
    val automation = state.downloadAutomation
    val playlistOptions = remember(state.playlists, state.smartPlaylists) {
        state.playlists.map { "manual:${it.id}" to it.name } + state.smartPlaylists.map { "smart:${it.id}" to it.name }
    }
    val selected = BrinkSettingsCategory.entries.firstOrNull { it.name == page }
    val current = selected ?: BrinkSettingsCategory.Appearance.takeIf { twoPane }
    val rootList = rememberLazyListState()
    val detailList = key(current) { rememberLazyListState() }
    var tool by rememberSaveable { mutableStateOf<BrinkTool?>(null) }
    var settingsQuery by rememberSaveable { mutableStateOf("") }
    // A settings search result: its page opens, scrolls to the row and flashes it once.
    var settingsHighlight by remember { mutableStateOf<BrinkSettingsHighlight?>(null) }
    LaunchedEffect(page) { if (settingsHighlight?.page != page) settingsHighlight = null }
    val clearSettingsQuery: () -> Unit = { settingsQuery = "" }
    val filter = settingsQuery.trim()
    val context = androidx.compose.ui.platform.LocalContext.current
    val bottomNavigationSearch = remember(context) {
        listOf(R.string.brink_bottom_player, R.string.brink_player_strip, R.string.brink_player_classic).map(context::getString)
    }
    // Also needed while the Inbox category slides out after back.
    val hiddenInboxShows = rememberBrinkHiddenInboxShows(state.shows, state.librarySettings.inbox.hiddenShows)
    var inboxShowLimits by rememberSaveable { mutableStateOf(false) }
    val inboxLimitedShows = rememberBrinkInboxShowLimits(state).size
    if (inboxShowLimits) BrinkInboxShowLimitsHost(state, model) { inboxShowLimits = false }
    tool?.let { selectedTool ->
        BrinkToolHost(selectedTool, state, model, { tool = it }, openMix) { category, row ->
            tool = null
            settingsHighlight = row?.let { BrinkSettingsHighlight(resources.getString(it), category.name) }
            page = category.name
        }
    }
    val tools = remember(filter, resources) { BrinkTool.matching(filter, resources::getString) }
    LaunchedEffect(filter) { if (filter.isNotEmpty()) rootList.scrollToItem(0) }
    val matching = remember(filter, resources, bottomNavigationSearch) {
        if (filter.isBlank()) emptyList() else BrinkSettingsSearch.matching(filter,
            text = { resources.getString(it.title) to resources.getString(it.summary) },
            extra = { if (it == BrinkSettingsCategory.Appearance) bottomNavigationSearch.joinToString(" ") else "" })
    }
    val settingMatches = remember(filter, resources) {
        if (filter.isBlank()) emptyList() else BrinkSettingsIndex.matching(filter,
            title = resources::getString, page = { resources.getString(it.title) })
    }
    val categories: LazyListScope.() -> Unit = {
            item(key = "settings-search") {
                Box(Modifier.padding(bottom = BrinkSpacing.space200)) {
                    BrinkPageSearchField(settingsQuery, stringResource(R.string.brink_search_settings)) {
                        settingsQuery = it.take(120)
                    }
                }
            }
            if (tools.isNotEmpty()) {
                if (filter.isNotEmpty()) item("tools-title") { SettingsGroupTitle(R.string.brink_guide_title) }
                itemsIndexed(tools, key = { _, entry -> "tool-"+entry.name }) { index, entry ->
                    Box(Modifier.padding(bottom = if (index == tools.lastIndex) BrinkSpacing.space200 else ListItemDefaults.SegmentedGap)) {
                        BrinkSettingsDestination(stringResource(entry.title), stringResource(entry.summary), entry.icon,
                            if (index % 2 == 0) 0 else 2, ListItemDefaults.segmentedShapes(index, tools.size)) { tool = entry }
                    }
                }
            }
            if (filter.isEmpty() && brinkPlayPaywall != null) item(key = "settings-brink-plus") {
                val openPaywall = LocalBrinkPlusPaywall.current
                val member = BrinkPlusAccess.locksFeatures && rememberBrinkPlusUnlocked()
                Box(Modifier.padding(bottom = BrinkSpacing.space200)) {
                    BrinkSettingsDestination(stringResource(R.string.brink_plus),
                        stringResource(when { BrinkClosedBeta.enabled -> R.string.brink_beta_included; member -> R.string.brink_plus_profile_member; else -> R.string.brink_plus_profile_detail }),
                        BrinkSymbols.GraphicEq, 1, ListItemDefaults.segmentedShapes(0, 1)) { openPaywall(null) }
                }
            }
            if (settingMatches.isNotEmpty()) {
                val accents = brinkNeighbourPastels(settingMatches.map { it.category.ordinal })
                item(key = "settings-results") { SettingsGroupTitle(R.string.brink_p15_ex_search_settings) }
                settingMatches.forEachIndexed { index, entry ->
                    item(key = "setting-${entry.category}-${entry.title}") {
                        val title = stringResource(entry.title)
                        Box(Modifier.padding(bottom = if (index == settingMatches.lastIndex) BrinkSpacing.space300 else ListItemDefaults.SegmentedGap)) {
                            BrinkSettingsDestination(title, stringResource(entry.category.title), entry.category.icon,
                                accents[index], ListItemDefaults.segmentedShapes(index, settingMatches.size)) {
                                settingsHighlight = BrinkSettingsHighlight(title, entry.category.name)
                                page = entry.category.name
                            }
                        }
                    }
                }
            }
            val groups = if (filter.isEmpty()) BrinkSettingsCategory.groups else listOf(matching)
            groups.forEachIndexed { group, entries ->
                if (entries.isEmpty()) return@forEachIndexed
                item(key = "settings-group-$group") {
                    SettingsGroupTitle(if (filter.isEmpty()) BrinkSettingsCategory.headings[group] else R.string.brink_settings_categories)
                }
                val pastels = brinkNeighbourPastels(entries.map { it.ordinal })
                entries.forEachIndexed { index, category ->
                    item(key = "category-${category.name}") {
                        val gap = if (index == entries.lastIndex) BrinkSpacing.space300 else ListItemDefaults.SegmentedGap
                        Box(Modifier.padding(bottom = gap)) {
                            val summary = if (filter.isEmpty()) category.currentSummary(state) else stringResource(category.summary)
                            BrinkSettingsDestination(stringResource(category.title), summary,
                                category.icon, pastels[index], ListItemDefaults.segmentedShapes(index, entries.size),
                                selected = twoPane && category == current) {
                                settingsHighlight = null
                                page = category.name
                            }
                        }
                    }
                }
            }
            if (filter.isNotEmpty() && matching.isEmpty() && settingMatches.isEmpty() && tools.isEmpty()) item(key = "settings-empty") {
                EmptyCollection(stringResource(R.string.brink_empty_settings), stringResource(R.string.brink_empty_search_support),
                    icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5), onClick = clearSettingsQuery)
                }
            }
    }
    // Built for the category being shown, so a page sliding out keeps its own content.
    val details: LazyListScope.(BrinkSettingsCategory?) -> Unit = { shown ->
        // In one pane the category title is the flexible top bar; beside the category list it heads the detail pane.
        if (twoPane) item(key = "settings-detail-toolbar") {
            Box(Modifier.padding(bottom = BrinkSpacing.space100)) {
                Text(shown?.let { stringResource(it.title) }.orEmpty(), Modifier.padding(top = BrinkSpacing.space100),
                    style = MaterialTheme.typography.headlineSmall)
            }
        }
        when (shown) {
            null -> Unit
            BrinkSettingsCategory.HomeSections -> {
                item(key = "launch-page") { BrinkSettingsSection(stringResource(R.string.brink_p15_startup), icon = BrinkSymbols.Dashboard) {
                    val pages = BrinkLibrarySettings.LAUNCH_TABS.mapNotNull(BrinkTab::fromId)
                    val pageLabels = mapOf(BrinkTab.Inbox to stringResource(R.string.brink_p15_page_inbox),
                        BrinkTab.UpNext to stringResource(R.string.brink_ui_up_next_f9730e),
                        BrinkTab.Playlists to stringResource(R.string.brink_ui_playlists_dcd0a4),
                        BrinkTab.Library to stringResource(R.string.brink_p15_page_library),
                        BrinkTab.Search to stringResource(R.string.brink_p15_page_search))
                    BrinkSettingsChoice(stringResource(R.string.brink_p15_open_brink_to),
                        BrinkTab.fromId(state.librarySettings.launchTab) ?: BrinkTab.Inbox, pages, pageLabels::getValue, enabled) { page ->
                        model.updateLibrarySettings { it.copy(launchTab = page.id) }
                    }
                    Text(stringResource(R.string.brink_p15_open_brink_to_help), Modifier.padding(horizontal = BrinkSpacing.space200,
                        vertical = BrinkSpacing.space100), style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                } }
                item(key = "home-sections") {
                    BrinkHomeSectionsSettings(state.librarySettings.inbox) { change ->
                        model.updateLibrarySettings { it.copy(inbox = change(it.inbox)) }
                    }
                }
                item(key = "show-all-sections") {
                    BrinkShowAllSectionsAction(state.librarySettings.inbox, enabled) { change ->
                        model.updateLibrarySettings { it.copy(inbox = change(it.inbox)) }
                    }
                }
                item(key = "recommendations") {
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                        BrinkSettingsAction(stringResource(R.string.brink_settings_update_preferences),
                            stringResource(R.string.brink_onboarding_replay_detail), BrinkSymbols.AutoAwesome, enabled) { personalizing = true }
                    }
                }
            }
            BrinkSettingsCategory.General -> {
                brinkDefaultPlaybackSections(state.playbackSettings, enabled, BrinkSpacing.space300, model::updatePlaybackSettings)
                item(key = "every-podcast") { BrinkEveryPodcastSettings(state, model, enabled) }
            }
            BrinkSettingsCategory.UpNext -> {
                item("commute") { BrinkSettingsSection(stringResource(R.string.brink_guide_listen), icon = BrinkSymbols.Schedule) {
                    BrinkSettingsAction(stringResource(R.string.brink_commute), stringResource(R.string.brink_guide_mix),
                        BrinkSymbols.Schedule, enabled) { tool = BrinkTool.Mix }
                } }
                item("queue-behavior") { BrinkSettingsSection(stringResource(R.string.brink_settings_queue_behavior), icon = BrinkSymbols.UpNext) {
                    BrinkUpNextTapChoice(state.playbackSettings.upNextTapToPlay, enabled) { value ->
                        model.updatePlaybackSettings { it.copy(upNextTapToPlay = value) }
                    }
                    BrinkSettingsSwitch(stringResource(R.string.brink_label_shuffle_up_next), stringResource(R.string.brink_p15_ex_shuffle_help),
                        state.playbackSettings.upNextShuffle, enabled) { model.toggleUpNextShuffle() }
                    BrinkUpNextExtraSettings(state, model, enabled)
                } }
                item("queue-swipes") { BrinkSettingsSection(stringResource(R.string.brink_settings_swipe),
                    stringResource(R.string.brink_p15_swipe_help), icon = BrinkSymbols.Tune) {
                    BrinkSettingsChoice(stringResource(R.string.brink_settings_right_swipe), state.playbackSettings.queueSwipeDefault, BrinkQueueSwipeDefault.entries,
                        { if (it == BrinkQueueSwipeDefault.Next) "Play next" else "Play last" }, enabled) { value -> model.updatePlaybackSettings { it.copy(queueSwipeDefault = value) } }
                    BrinkSettingsChoice(stringResource(R.string.brink_p15_swipe_left_edge), state.playbackSettings.swipeEdgeMarksPlayed, listOf(false, true),
                        { if (it) "Mark played" else "Archive" }, enabled) { value -> model.updatePlaybackSettings { it.copy(swipeEdgeMarksPlayed = value) } }
                } }
                item("queue-cards") {
                    BrinkCompactCardsSetting(state.librarySettings.inbox.compact, enabled) { on ->
                        model.updateLibrarySettings { it.copy(inbox = it.inbox.copy(compact = on)) }
                    }
                }
            }
            BrinkSettingsCategory.Playback -> {
                item { BrinkSettingsSection(stringResource(R.string.brink_playback_start_resume), icon = BrinkSymbols.PlayCircle) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_fliptopause), stringResource(R.string.brink_fliptopause_help),
                        state.playbackSettings.flipToPause, enabled, leading = { BrinkSettingsGlyph(BrinkSymbols.Pause, MaterialShapes.Gem, 2) }) { value -> model.updatePlaybackSettings { it.copy(flipToPause = value) } }
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_playback_autoplay),
                        stringResource(R.string.brink_ui_when_up_next_ends_keep_playing_the_next_unplayed_e_405cee),
                        state.playbackSettings.autoPlayOnEmpty, enabled,
                        leading = { BrinkSettingsGlyph(BrinkSymbols.PlaylistPlay, MaterialShapes.Cookie6Sided, 0) },
                    ) { value -> model.updatePlaybackSettings { it.copy(autoPlayOnEmpty = value) } }
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_ui_follow_shows_you_play_9e9079),
                        stringResource(R.string.brink_ui_automatically_follow_a_podcast_when_you_play_one_o_7c2ef5),
                        state.playbackSettings.autoFollowOnPlay, enabled,
                        leading = { BrinkSettingsGlyph(BrinkSymbols.Add, MaterialShapes.Circle, 1) },
                    ) { value -> model.updatePlaybackSettings { it.copy(autoFollowOnPlay = value) } }
                } }
                item("playback-end") { BrinkSettingsSection(stringResource(R.string.brink_settings_playback_end), icon = BrinkSymbols.DoneAll) {
                    val window = state.playbackSettings.completionWindowSeconds
                    val windowLabels = BrinkCompletionWindow.OPTIONS.associateWith { seconds ->
                        if (seconds == 0) stringResource(R.string.brink_p15_mark_at_the_end)
                        else pluralStringResource(R.plurals.brink_p15_minutes_left, seconds / 60, seconds / 60)
                    }
                    BrinkSettingsChoice(stringResource(R.string.brink_p15_mark_as_played), window, BrinkCompletionWindow.OPTIONS,
                        windowLabels::getValue, enabled, description = if (window == 0) stringResource(R.string.brink_p15_mark_at_end_help)
                            else pluralStringResource(R.plurals.brink_p15_mark_window_help, window / 60, window / 60)) { value ->
                        model.updatePlaybackSettings { it.copy(completionWindowSeconds = value) }
                    }
                } }
                item(key = "rewind-on-resume") { BrinkSettingsSection(stringResource(R.string.brink_p15_rewind_on_resume),
                    stringResource(R.string.brink_p15_rewind_amounts_footer), icon = BrinkSymbols.History) {
                    val playback = state.playbackSettings
                    BrinkSettingsSwitch(stringResource(R.string.brink_p15_rewind_on_resume), stringResource(R.string.brink_p15_rewind_on_resume_help),
                        playback.intelligentResumption, enabled) { value -> model.updatePlaybackSettings { it.copy(intelligentResumption = value) } }
                    val amountLabels = BrinkResumeRewind.OPTIONS.associateWith { seconds ->
                        when {
                            seconds == 0 -> stringResource(R.string.brink_p15_rewind_none)
                            seconds < 60 -> pluralStringResource(R.plurals.brink_p15_rewind_seconds, seconds, seconds)
                            else -> pluralStringResource(R.plurals.brink_p15_rewind_minutes, seconds / 60, seconds / 60)
                        }
                    }
                    val amountsEnabled = enabled && playback.intelligentResumption
                    BrinkSettingsChoice(stringResource(R.string.brink_p15_rewind_right_away), playback.resumeRewindShortSeconds,
                        BrinkResumeRewind.OPTIONS, amountLabels::getValue, amountsEnabled) { value ->
                        model.updatePlaybackSettings { it.copy(resumeRewindShortSeconds = value) } }
                    BrinkSettingsChoice(stringResource(R.string.brink_p15_rewind_after_30_minutes), playback.resumeRewindLongerSeconds,
                        BrinkResumeRewind.OPTIONS, amountLabels::getValue, amountsEnabled) { value ->
                        model.updatePlaybackSettings { it.copy(resumeRewindLongerSeconds = value) } }
                    BrinkSettingsChoice(stringResource(R.string.brink_p15_rewind_more_than_a_day), playback.resumeRewindDaySeconds,
                        BrinkResumeRewind.OPTIONS, amountLabels::getValue, amountsEnabled) { value ->
                        model.updatePlaybackSettings { it.copy(resumeRewindDaySeconds = value) } }
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_bedtime_57f8d3), icon = BrinkSymbols.Schedule) {
                    BrinkBedtimeOptions(state.sleepSettings, enabled, model::updateSleepSettings)
                    BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_bedtime_reminder), stringResource(R.string.brink_p15_au_bedtime_reminder_help),
                        state.playbackSettings.bedtimeReminder, enabled) { value -> model.updatePlaybackSettings { it.copy(bedtimeReminder = value) } }
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_playback_player_display), icon = BrinkSymbols.ViewAgenda) {
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_ui_open_player_when_playback_starts_ca2fcc),
                        stringResource(R.string.brink_p15_open_player_help),
                        state.playbackSettings.autoOpenPlayer, enabled,
                    ) { value -> model.updatePlaybackSettings { it.copy(autoOpenPlayer = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_keep_screen_awake_4a6be3), stringResource(R.string.brink_ui_while_audio_is_playing_and_brink_is_open_10c337), state.playbackSettings.keepScreenAwake, enabled) { value -> model.updatePlaybackSettings { it.copy(keepScreenAwake = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_adjust_remaining_time_025558), stringResource(R.string.brink_ui_account_for_playback_speed_in_the_player_s_time_re_5b4dd0), state.playbackSettings.adjustRemainingTime, enabled) { value -> model.updatePlaybackSettings { it.copy(adjustRemainingTime = value) } }
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_playback_interruptions), icon = BrinkSymbols.VolumeUp) {
                    val interruptionLabels = BrinkPlayOverNotifications.entries.associateWith { stringResource(brinkPlayOverNotificationsLabel(it)) }
                    BrinkSettingsChoice(
                        stringResource(R.string.brink_playback_notifications), state.playbackSettings.playOverNotifications,
                        BrinkPlayOverNotifications.entries, interruptionLabels::getValue, enabled,
                    ) { value -> model.updatePlaybackSettings { it.copy(playOverNotifications = value) } }
                } }
            }
            BrinkSettingsCategory.Bookmarks -> {
                item(key = "bookmark-settings") { BrinkSettingsSection(stringResource(R.string.brink_p15_bookmarks), icon = BrinkSymbols.BookmarkBorder) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_autobookmarks), stringResource(R.string.brink_autobookmarks_help),
                        state.playbackSettings.autoBookmarks, enabled, leading = { BrinkSettingsGlyph(BrinkSymbols.BookmarkBorder, MaterialShapes.Cookie6Sided, 1) }) { value -> model.updatePlaybackSettings { it.copy(autoBookmarks = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_p15_one_tap_bookmark), stringResource(R.string.brink_p15_one_tap_bookmark_help),
                        state.playbackSettings.oneTapBookmark, enabled,
                        leading = { BrinkSettingsGlyph(BrinkSymbols.Add, MaterialShapes.Circle, 2) }) { value -> model.updatePlaybackSettings { it.copy(oneTapBookmark = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_p15_bookmark_chime), stringResource(R.string.brink_p15_bookmark_chime_help),
                        state.playbackSettings.bookmarkConfirmationSound, enabled,
                        leading = { BrinkSettingsGlyph(BrinkSymbols.VolumeUp, MaterialShapes.Gem, 4) }) { value ->
                        model.updatePlaybackSettings { it.copy(bookmarkConfirmationSound = value) } }
                } }
                item("review") {
                    BrinkSettingsDestination(stringResource(R.string.brink_p15_review_title), stringResource(R.string.brink_guide_review),
                        BrinkSymbols.History, 3, ListItemDefaults.segmentedShapes(0, 1), enabled = enabled) { tool = BrinkTool.Review }
                }
            }
            BrinkSettingsCategory.AdSkipping -> {
                item("ad-skipping") { BrinkSettingsSection(stringResource(R.string.brink_settings_ads), icon = BrinkSymbols.SkipNext) {
                    val plusPaywall = LocalBrinkPlusPaywall.current
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_publisher_ad_auto), stringResource(R.string.brink_publisher_ad_auto_help),
                        state.playbackSettings.skipPublisherAds, enabled,
                        leading = { BrinkSettingsGlyph(BrinkSymbols.Description, MaterialShapes.Cookie6Sided, 1) },
                    ) { value -> if (!value || brinkPlusAllows(plusPaywall, BrinkPlusFeature.AdSkipping)) model.updatePlaybackSettings { it.copy(skipPublisherAds = value) } }
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_repeat_ads), stringResource(R.string.brink_repeat_ads_help),
                        state.playbackSettings.skipRepeatedAds, enabled, leading = { BrinkSettingsGlyph(BrinkSymbols.SkipNext, MaterialShapes.Cookie4Sided, 3) },
                    ) { value -> if (!value || brinkPlusAllows(plusPaywall, BrinkPlusFeature.AdSkipping)) model.updatePlaybackSettings { it.copy(skipRepeatedAds = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_p15_au_ad_chime), stringResource(R.string.brink_p15_au_ad_chime_help),
                        state.playbackSettings.adSkipChime, enabled && (state.playbackSettings.skipPublisherAds || state.playbackSettings.skipRepeatedAds),
                        leading = { BrinkSettingsGlyph(BrinkSymbols.VolumeUp, MaterialShapes.Gem, 4) },
                    ) { value -> model.updatePlaybackSettings { it.copy(adSkipChime = value) } }
                } }
            }
            BrinkSettingsCategory.Transcripts -> item { BrinkTranscriptSettingsSection(model, enabled) }
            BrinkSettingsCategory.Notifications -> {
                item(key = "release-alerts") { BrinkReleaseAlertSettingsSection(state, model, enabled) }
                item { BrinkNotificationSettingsSection(state, model, enabled) }
                item(key = "lock-screen-car") { BrinkLockScreenCarSettingsSection(state, model, enabled) }
            }
            BrinkSettingsCategory.Inbox -> {
                item(key = "episode-tap") { BrinkEpisodeTapSettings(enabled) }
                item { BrinkShowDisplaySettingsSection(model, state.showDisplayVersion, enabled) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_episode_lists_ebb746), icon = BrinkSymbols.ViewList) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_show_archived_episodes_3ddea7),
                        stringResource(R.string.brink_ui_include_archived_episodes_in_each_show_s_episodes__6b8d7b),
                        state.librarySettings.showArchived, enabled) { value ->
                        model.updateLibrarySettings { it.copy(showArchived = value) }
                    }
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_episode_row_button_a28a06), state.playbackSettings.episodeRowDefault, BrinkEpisodeRowDefault.entries,
                        { if (it == BrinkEpisodeRowDefault.Play) "Play" else "Download" }, enabled) { value -> model.updatePlaybackSettings { it.copy(episodeRowDefault = value) } }
                } }
                item(key = "episode-links") { BrinkEpisodeLinkSettingsSection(state, model, enabled) }
                val updateInbox: ((BrinkInboxSettings) -> BrinkInboxSettings) -> Unit = { update ->
                    model.updateLibrarySettings { it.copy(inbox = update(it.inbox)) }
                }
                brinkInboxEpisodes(state.librarySettings.inbox, updateInbox, { inboxShowLimits = true }, inboxLimitedShows)
                brinkInboxFilters(state.librarySettings.inbox, hiddenInboxShows, emptyMap(), updateInbox)
            }
            BrinkSettingsCategory.Language -> item {
                BrinkSettingsSection(stringResource(R.string.brink_settings_language), stringResource(R.string.brink_settings_language_summary), icon = BrinkSymbols.Language) {
                    BrinkLanguageSettings(enabled)
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_discover_and_search_region_7c735e),
                        state.librarySettings.region, listOf("") + BrinkRegions.codes, BrinkRegions::label, enabled) { value ->
                        model.updateLibrarySettings { it.copy(region = value) }
                    }
                }
            }
            BrinkSettingsCategory.Appearance -> {
                item(key = "theme") { BrinkAppearanceSettingsSection(state, model, enabled) }
                item(key = "compact-cards") {
                    BrinkCompactCardsSetting(state.librarySettings.inbox.compact, enabled) { on ->
                        model.updateLibrarySettings { it.copy(inbox = it.inbox.copy(compact = on)) }
                    }
                }
                item(key = "bottom-navigation-style") {
                    BrinkBottomPlayerStyleSettings(state.librarySettings.bottomPlayerStyle, enabled) { style ->
                        model.updateLibrarySettings { it.copy(bottomPlayerStyle = style) }
                    }
                }
                item(key = "accessibility") { BrinkAccessibilitySettings(enabled) }
                item(key = "motion-sound") { BrinkMotionSoundSettings(enabled, state.haptics, model::haptics) }
                item { BrinkHomeScreenSettingsCard(state) { model.message(it) } }
            }
            BrinkSettingsCategory.Storage -> {
                item { BrinkStorageSettingsSection(state, model, enabled) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_offline_listening_5f59e9), stringResource(R.string.brink_ui_saved_downloads_stay_on_this_device_streaming_cach_05e929)) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_fix_downloads_81b6c2), stringResource(R.string.brink_ui_find_completed_files_and_restore_offline_links_f67e29), BrinkSymbols.Build, enabled) { repairDownloads = true }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_downloads_on_mobile_data_4fc46f), stringResource(R.string.brink_ui_applies_to_new_manual_downloads_c52c5c), state.meteredDownloads, enabled, model::meteredDownloads)
                } }
            }
            BrinkSettingsCategory.AutoArchive -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_auto_archive_eca6b8), stringResource(R.string.brink_ui_archive_hides_episodes_and_removes_offline_copies__77b5d2), icon = BrinkSymbols.Archive) {
                BrinkSettingsChoice(stringResource(R.string.brink_ui_archive_played_episodes_1f3ea4), state.retentionSettings.played, BrinkArchivePlayed.entries, ::brinkPlayedRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(played = value) } }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_archive_inactive_episodes_0140ff), state.retentionSettings.inactive, BrinkArchiveInactive.entries, ::brinkInactiveRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(inactive = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_archive_unfinished_on_switch_title), stringResource(R.string.brink_archive_unfinished_on_switch_summary), state.retentionSettings.unfinishedOnSwitch, enabled) { value -> model.updateRetentionSettings { it.copy(unfinishedOnSwitch = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_archive_unfinished_24h_title), stringResource(R.string.brink_archive_unfinished_24h_summary), state.retentionSettings.unfinishedAfter24Hours, enabled) { value -> model.updateRetentionSettings { it.copy(unfinishedAfter24Hours = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_include_liked_episodes_b4c1bc), stringResource(R.string.brink_ui_allow_automatic_archive_to_include_episodes_you_li_79c5e1), state.retentionSettings.includeLiked, enabled) { value -> model.updateRetentionSettings { it.copy(includeLiked = value) } }
            } }
            // iPhone layout: what downloads (shows, follow, Up Next, playlists), then network, then automatic cleanup.
            BrinkSettingsCategory.AutoDownload -> item {
                BrinkAutoDownloadSettings(state, model, enabled, playlistOptions.count { it.first in automation.playlistIds },
                    playlistOptions.isNotEmpty()) { playlists = true }
            }
            BrinkSettingsCategory.AutoAdd -> item { BrinkAutoQueueSettingsSection(model, state, enabled) }
            BrinkSettingsCategory.Headphones -> {
                item { BrinkHeadphoneSettings(state.playbackSettings, enabled, model::updatePlaybackSettings, BrinkSpacing.space300) }
                if (android.os.Build.VERSION.SDK_INT >= 37) item { BrinkOutputSettings(enabled) }
            }
            BrinkSettingsCategory.ImportExport -> {
                item { BrinkPodcastImportSection(state, model, enabled, onImportOpml) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_export_and_backup_7979b1), icon = BrinkSymbols.ImportExport) {
                    BrinkOpmlExportAction(model, enabled)
                    BrinkFolderHistoryAction(model, enabled)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_library_backup_3bc589), stringResource(R.string.brink_ui_google_drive_backups_and_portable_recovery_files_58f148), BrinkSymbols.Backup, enabled, onBackup)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_restore_library_213b17), stringResource(R.string.brink_ui_choose_a_brink_android_backup_895a4e), BrinkSymbols.Restore, !state.restoring && !state.bulkWorking, onRestore)
                } }
            }
            // The intro sits above the group as its subtitle; inside the group the rounded corner clipped its first letter.
            BrinkSettingsCategory.Privacy -> {
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_privacy_54a57c),
                    stringResource(R.string.brink_ui_your_library_is_stored_on_this_device_save_a_backu_749956)) {
                    val context = androidx.compose.ui.platform.LocalContext.current
                    BrinkSettingsAction(stringResource(R.string.brink_ui_privacy_policy_ba445c), stringResource(R.string.brink_ui_how_brink_handles_your_information_7727f9), BrinkSymbols.PrivacyTip) { openBrinkLink(context, "https://www.gowthamoleti.com/brink/privacy") }
                    // iPhone "Brink Permissions in Settings": Android's app info page holds notifications, storage and other permissions.
                    BrinkSettingsAction(stringResource(R.string.brink_p15_privacy_permissions), stringResource(R.string.brink_p15_privacy_permissions_detail), BrinkSymbols.Settings) {
                        runCatching { context.startActivity(android.content.Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package", context.packageName, null))) }
                    }
                } }
                // iPhone "How Brink Handles Data", limited to what is true on Android: no analytics SDK, messaging-only Firebase.
                item { BrinkSettingsSection(stringResource(R.string.brink_p15_privacy_how_title)) {
                    ListItem(content = { Text(stringResource(R.string.brink_p15_privacy_no_tracking)) },
                        supportingContent = { Text(stringResource(R.string.brink_p15_privacy_no_tracking_detail)) },
                        leadingContent = { Icon(BrinkSymbols.Lock, null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                    // iPhone's cloud transcription row, as Android does it: a digest-only read, never an audio upload.
                    ListItem(content = { Text(stringResource(R.string.brink_p15_tr_privacy_title)) },
                        supportingContent = { Text(stringResource(R.string.brink_p15_tr_privacy_detail)) },
                        leadingContent = { Icon(BrinkSymbols.Subtitles, null) },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                } }
            }
            BrinkSettingsCategory.Advanced -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_advanced_9f088d)) {
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_prioritise_seek_accuracy_9c7b07), stringResource(R.string.brink_ui_slower_but_exact_seeking_in_some_mp3_files_applies_78bb9e), state.playbackSettings.prioritizeSeekAccuracy, enabled) { value -> model.updatePlaybackSettings { it.copy(prioritizeSeekAccuracy = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_cache_whole_episode_while_streaming_83f828), stringResource(R.string.brink_ui_save_the_rest_of_a_streamed_episode_to_temporary_s_2aa44e), state.playbackSettings.cacheWholeEpisode, enabled) { value -> model.updatePlaybackSettings { it.copy(cacheWholeEpisode = value) } }
            } }
            BrinkSettingsCategory.Help -> {
                item(key = "help-learn") { BrinkHelpLearnSection() }
                item(key = "help-content") { BrinkHelpContent(state, model) }
            }
            BrinkSettingsCategory.About -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_about_4efca0)) {
                val aboutContext = androidx.compose.ui.platform.LocalContext.current
                BrinkSettingsAction(stringResource(R.string.brink_ui_rate_brink_caf818), stringResource(R.string.brink_ui_leave_a_review_on_google_play_7e8ce4), BrinkSymbols.StarRate, true) {
                    runCatching { aboutContext.startActivity(BrinkReviewPrompt.storeIntent(aboutContext)) }
                }
                BrinkSettingsAction(stringResource(R.string.brink_ui_brink_website_80e4fa), stringResource(R.string.brink_ui_news_and_help_3aa1f2), BrinkSymbols.Info) { openBrinkLink(aboutContext, "https://www.gowthamoleti.com/brink") }
                BrinkSettingsAction(stringResource(R.string.brink_ui_open_source_licenses_1a1b83), stringResource(R.string.brink_ui_licenses_and_source_acknowledgements_86b787), BrinkSymbols.Code) { onLicenses() }
                // The label's own version number (0.1.0) went stale; show the installed version after its last " · ".
                val buildLabel = stringResource(R.string.brink_ui_native_material_3_expressive_0_1_0_5b60bc)
                ListItem(content = { Text(stringResource(R.string.brink_ui_brink_for_android_ea6d21)) },
                    supportingContent = { Text(buildLabel.substringBeforeLast(" · ", buildLabel) + " · " + BuildConfig.VERSION_NAME) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            } }
        }
    }
    CompositionLocalProvider(LocalBrinkSettingsAccents provides true, LocalBrinkSettingsHighlight provides settingsHighlight) {
        val settingsTitle = stringResource(R.string.brink_ui_settings_74a883)
        if (twoPane) BrinkPushedPage(settingsTitle, onBack, Modifier.imePadding(), pinTopInset = true, large = true) { panes ->
            val pads = brinkPageContentPadding(horizontal = BrinkSpacing.space200, top = 0.dp)
            Row(panes.fillMaxSize()) {
                LazyColumn(Modifier.width(308.dp).fillMaxHeight(), state = rootList, contentPadding = pads, content = categories)
                VerticalDivider(Modifier.fillMaxHeight())
                BrinkSettingsSeek(detailList, settingsHighlight)
                LazyColumn(Modifier.weight(1f).fillMaxHeight().brinkPageArrival(current, back = false), state = detailList, contentPadding = pads) { details(current) }
            }
        } else BrinkSubpageTransition(current, depth = { if (it == null) 0 else 1 }, label = "Settings category") { shown ->
            BrinkPushedPage(shown?.let { stringResource(it.title) } ?: settingsTitle,
                if (shown == null) onBack else backFromCategory, Modifier.imePadding(), pinTopInset = true, large = shown == null) { list ->
                val pads = brinkPageContentPadding(horizontal = BrinkSpacing.space200, top = 0.dp)
                if (shown == null) LazyColumn(list.fillMaxSize(), state = rootList, contentPadding = pads, content = categories)
                else {
                    val shownList = rememberLazyListState()
                    BrinkSettingsSeek(shownList, settingsHighlight?.takeIf { it.page == shown.name })
                    LazyColumn(list.fillMaxSize(), state = shownList, contentPadding = pads) { details(shown) }
                }
            }
        }
    if (repairDownloads) BrinkDownloadRepairSheet(enabled) { repairDownloads = false }
    }
    if (personalizing) BrinkPersonalizationDialog(model, state) { personalizing = false }
    if (playlists) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_automatic_playlist_downloads_104f19), { playlists = false }, headerIcon = BrinkSymbols.Download) {
        items(playlistOptions, key = { it.first }) { (id, name) -> Column {
            BrinkSettingsSwitch(name, stringResource(if (id.startsWith("smart:")) R.string.brink_playlist_smart else R.string.brink_ui_playlist_cd95b4),
                id in automation.playlistIds, enabled, literal = true) { value ->
                model.updateDownloadAutomation { it.copy(playlistIds = if (value) it.playlistIds + id else it.playlistIds - id,
                    playlistLimits = if (value) it.playlistLimits else it.playlistLimits - id) }
            }
            if (id in automation.playlistIds) BrinkSettingsChoice(stringResource(R.string.brink_ui_download_limit_d9bd35), automation.playlistLimits[id],
                listOf<Int?>(null) + BrinkDownloadAutomationSettings.PLAYLIST_LIMITS, { it?.let { n -> resources.getQuantityString(R.plurals.brink_ui_first_episodes_7dc4c5, n, n) } ?: resources.getString(R.string.brink_ui_all_matching_episodes_37e4da) }, enabled) { value ->
                model.updateDownloadAutomation { it.copy(playlistLimits = if (value == null) it.playlistLimits - id else it.playlistLimits + (id to value)) }
            } }
        }
    }
}

@Composable
private fun BrinkSettingsCategory.currentSummary(state: BrinkState): String = when (this) {
    BrinkSettingsCategory.Appearance -> listOf(
        stringResource(R.string.brink_settings_theme_summary, brinkUiLabel(state.librarySettings.theme.label)),
        stringResource(if (state.librarySettings.bottomPlayerStyle == BrinkBottomPlayerStyle.Strip && brinkHasGestureNavigation())
            R.string.brink_player_strip else R.string.brink_player_classic),
        stringResource(R.string.brink_accessibility),
        stringResource(R.string.brink_p15_ex_motion_section),
    ).joinToString(" · ")
    BrinkSettingsCategory.General -> with(state.playbackSettings) {
        listOf(
            stringResource(R.string.brink_ui2_speed_value, brinkPlaybackSpeedLabel(speed)),
            stringResource(R.string.brink_ui_skip_back_2876c1) + " " + stringResource(R.string.brink_playback_seconds, skipBackSeconds),
            stringResource(R.string.brink_ui_skip_forward_328404) + " " + stringResource(R.string.brink_playback_seconds, skipForwardSeconds),
        ).joinToString(" · ")
    }
    BrinkSettingsCategory.About -> "Brink ${BuildConfig.VERSION_NAME} · " + stringResource(R.string.brink_ui_open_source_licenses_1a1b83)
    else -> stringResource(summary)
}

@Composable
private fun SettingsGroupTitle(@androidx.annotation.StringRes title: Int) {
    Text(stringResource(title), style = MaterialTheme.typography.titleLargeEmphasized,
        modifier = Modifier.padding(start = BrinkSpacing.space100, bottom = BrinkSpacing.space150).semantics { heading() })
}

internal enum class BrinkSettingsCategory(@androidx.annotation.StringRes val title: Int, @androidx.annotation.StringRes val summary: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    General(R.string.brink_settings_category_general, R.string.brink_settings_category_general_summary, BrinkSymbols.Tune),
    Playback(R.string.brink_settings_category_playback, R.string.brink_settings_category_playback_summary, BrinkSymbols.PlayCircleOutline),
    UpNext(R.string.brink_ui_up_next_f9730e, R.string.brink_settings_category_up_next_summary, BrinkSymbols.UpNext),
    HomeSections(R.string.brink_settings_home_startup, R.string.brink_settings_category_home_sections_summary, BrinkSymbols.Dashboard),
    Notifications(R.string.brink_ui_notifications_788011, R.string.brink_settings_category_notifications_summary, BrinkSymbols.Notifications),
    Appearance(R.string.brink_settings_category_appearance, R.string.brink_settings_category_appearance_summary, BrinkSymbols.Palette),
    Inbox(R.string.brink_settings_category_inbox, R.string.brink_settings_category_inbox_summary, BrinkSymbols.Inbox),
    Storage(R.string.brink_settings_category_storage, R.string.brink_settings_category_storage_summary, BrinkSymbols.Storage),
    AutoArchive(R.string.brink_settings_category_auto_archive, R.string.brink_settings_category_auto_archive_summary, BrinkSymbols.Archive),
    AutoDownload(R.string.brink_ui_automatic_downloads_349326, R.string.brink_settings_category_auto_download_summary, BrinkSymbols.Download),
    AutoAdd(R.string.brink_settings_category_auto_add, R.string.brink_settings_category_auto_add_summary, BrinkSymbols.PlaylistAdd),
    Headphones(R.string.brink_ui_headphone_controls_47293c, R.string.brink_settings_category_headphones_summary, BrinkSymbols.Headphones),
    ImportExport(R.string.brink_settings_category_import_export, R.string.brink_settings_category_import_export_summary, BrinkSymbols.ImportExport),
    Privacy(R.string.brink_ui_privacy_54a57c, R.string.brink_settings_category_privacy_summary, BrinkSymbols.PrivacyTip),
    Advanced(R.string.brink_ui_advanced_9f088d, R.string.brink_settings_category_advanced_summary, BrinkSymbols.Science),
    Help(R.string.brink_settings_category_help, R.string.brink_settings_category_help_summary, BrinkSymbols.HelpOutline),
    About(R.string.brink_ui_about_4efca0, R.string.brink_settings_category_about_summary, BrinkSymbols.Info),
    // Append new categories to preserve the pastel assignments of existing pages.
    Transcripts(R.string.brink_p15_tr_category, R.string.brink_p15_tr_category_summary, BrinkSymbols.Subtitles),
    Language(R.string.brink_settings_language, R.string.brink_settings_language_summary, BrinkSymbols.Language),
    Bookmarks(R.string.brink_p15_bookmarks, R.string.brink_guide_bookmarks, BrinkSymbols.BookmarkBorder),
    AdSkipping(R.string.brink_settings_ads, R.string.brink_guide_ads, BrinkSymbols.SkipNext);

    companion object {
        val headings = listOf(R.string.brink_settings_group_general, R.string.brink_ui_playback_2db1db,
            R.string.brink_settings_group_queue, R.string.brink_settings_group_storage,
            R.string.brink_settings_group_privacy, R.string.brink_settings_group_help)
        val groups: List<List<BrinkSettingsCategory>> = listOf(
            listOf(Appearance, HomeSections, Notifications, Language),
            listOf(Playback, General, AdSkipping, Headphones, Transcripts, Bookmarks),
            listOf(Inbox, UpNext, AutoAdd, AutoArchive),
            listOf(AutoDownload, Storage, ImportExport),
            listOf(Privacy, Advanced),
            listOf(Help, About),
        )
    }
}

@androidx.annotation.StringRes
internal fun brinkPlayOverNotificationsLabel(value: BrinkPlayOverNotifications): Int = when (value) {
    BrinkPlayOverNotifications.Never -> R.string.brink_ui_pause_playback_d4bbd2
    BrinkPlayOverNotifications.Duck -> R.string.brink_ui_lower_volume_221d9d
    BrinkPlayOverNotifications.Always -> R.string.brink_ui_keep_playing_at_full_volume_1f3955
}
