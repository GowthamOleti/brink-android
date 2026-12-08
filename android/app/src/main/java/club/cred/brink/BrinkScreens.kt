@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import android.os.Build
import club.cred.brink.thirdparty.PocketPodcastGrid
import androidx.compose.foundation.background
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
internal fun HomeScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    discover: () -> Unit, openEpisode: (String) -> Unit, snackbar: SnackbarHostState,
    playerEpisodeId: String?, openProfile: (() -> Unit)?, openSchedule: () -> Unit, openContinueListening: () -> Unit) {
    BrinkInboxHome(state, model, play, show, discover, openEpisode, snackbar, playerEpisodeId, openProfile, openSchedule, openContinueListening)
}

@Composable
private fun ShowRow(show: Show, onShow: (String) -> Unit, follow: BrinkDiscoverActions? = null, highlight: String? = null) {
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
        } },
        confirmButton = { TextButton(onClick = { preview = false; onShow(show.id) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_open_show)) } },
        dismissButton = { TextButton(onClick = { preview = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

private enum class SearchResultsFilter { All, Shows, Episodes }

private data class BrinkSearchPresentation(val query: String? = null, val category: String = "", val results: BrinkSearchResults = BrinkSearchResults())
/** Typing pause before a local library scan; fast typists never scan intermediate queries. */
private const val SEARCH_DEBOUNCE_MS = 200L
/** Shows listed above episodes under All, the top result included; the Shows filter lists every one. */
private const val SEARCH_SHOW_PREVIEW = 3

@Composable
internal fun SearchScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    interests: Set<String>, openChartShow: (Show) -> Unit,
    openRemoteEpisode: (BrinkRemoteEpisode) -> Unit, openProfile: (() -> Unit)?,
    desktopSearchRequest: Any? = null, onDesktopSearchFocused: (Any) -> Unit = {}) {
    val input = rememberTextFieldState(initialText = state.searchQuery)
    val searchBar = rememberSearchBarState()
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
    var discoverGenres by rememberSaveable { mutableStateOf(arrayListOf<Int>()) }
    var choosingCategory by rememberSaveable { mutableStateOf(false) }
    val selectedCategories = remember(discoverGenres) { discoverGenres.mapNotNull(BrinkPodcastCharts::category) }
    val shelfCategories = remember(chartCategories) { BrinkPodcastCharts.shelves(chartCategories) }
    val categoryPills = remember(chartCategories) { BrinkPodcastCharts.pills(chartCategories) }
    val loadedCategories = remember(shelfCategories, selectedCategories) {
        (shelfCategories + selectedCategories).distinctBy(BrinkChartCategory::genre)
    }
    val charts = rememberBrinkSearchCharts(model, storefront, loadedCategories, showCharts && searchable, offline, chartRefresh)
    val followedFeeds = remember(state.shows, state.followed) {
        state.shows.asSequence().filter { it.id in state.followed && it.feedUrl.isNotBlank() }
            .mapTo(HashSet()) { it.feedUrl.trim().lowercase() }
    }
    val followState = rememberUpdatedState(state)
    val discoverActions = remember(model, followedFeeds, state.followed, openChartShow) {
        BrinkDiscoverActions(open = openChartShow,
            followed = { show -> show.id in state.followed || show.feedUrl.trim().lowercase() in followedFeeds },
            follow = follow@{ show ->
                val current = followState.value
                if (current.restoring || current.bulkWorking) return@follow
                if (current.shows.any { it.id == show.id }) model.follow(show.id)
                else if (show.feedUrl.isNotBlank()) model.addFeed(show.feedUrl)
            })
    }
    val searchLink = remember(query) { brinkSearchLink(query) }
    val linkOwnsResults = searchLink?.explicit == true
    LaunchedEffect(query, offline, searchable) {
        // A pasted link is not a directory search term.
        if (linkOwnsResults) { model.stopSearch(); return@LaunchedEffect }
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
    val derived by produceState(BrinkPageMemory.get(resultsMemory) ?: BrinkSearchPresentation(), query, category, state.shows, state.catalogVersion, state.restoring, state.followed, remote, correction) {
        if (query.isEmpty()) {
            value = BrinkSearchPresentation()
            return@produceState
        }
        // Each keystroke restarts this producer; waiting first means only the settled query scans the library.
        if (query.isNotBlank() && value.query != query) kotlinx.coroutines.delay(SEARCH_DEBOUNCE_MS)
        try {
            val results = model.readCatalog { app, check ->
                BrinkSearchPolicy.results(query, category, state.shows, state.followed, remote,
                    episodeSource = { BrinkCatalogStore.browsePreviews(app, checkCurrent = check) }, checkActive = check,
                    correction = correction)
            }
            value = BrinkPageMemory.remember(resultsMemory, BrinkSearchPresentation(query, category, results))
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            // Keep the last results while the catalog settles; a new query still counts as answered (with no library
            // matches) so the directory's rows, held until then, can show.
            if (value.query != query || value.category != category) value = BrinkSearchPresentation(query, category)
        }
    }
    val ready = derived.query == query && derived.category == category
    // Keep the previous results on screen while the next keystroke computes; blanking them
    // tears down and rebuilds every visible row on each key.
    val shows = derived.results.shows
    val episodes = derived.results.episodes
    DisposableEffect(Unit) { onDispose { model.stopSearch(); BrinkSearchPolicy.clearIndex() } }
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
        if (brinkSearchLink(currentQuery)?.explicit != true) { model.searchRemote(currentQuery, immediate = true); model.recordSearch(currentQuery) }
        focus.clearFocus(); keyboard?.hide()
    }
    val openShow: (String) -> Unit = {
        model.recordSearch(currentQuery)
        focus.clearFocus()
        model.stopSearch()
        leaveSearch { show(it) }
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
    val playResult: (Episode) -> Unit = { model.recordSearch(currentQuery); focus.clearFocus(); leaveSearch { play(it) } }
    var clearingHistory by remember { mutableStateOf(false) }
    val searchActions: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (input.text.isNotEmpty()) IconButton(onClick = {
                haptic(false); input.edit { replace(0, length, "") }
            }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_clear_search_3b7ea5)) }
            Box {
                var optionsOpen by remember { mutableStateOf(false) }
                IconButton(onClick = { haptic(false); keyboard?.hide(); optionsOpen = true }) {
                    Icon(BrinkSymbols.MoreVert, stringResource(R.string.brink_design_search_options))
                }
                DropdownMenu(expanded = optionsOpen, onDismissRequest = { optionsOpen = false }) {
                    if (searchExpanded || !showCharts) {
                        listOf("All", "Technology", "Business", "News").forEach { option ->
                            DropdownMenuItem(text = { Text(if (option == "All") stringResource(R.string.brink_design_all_categories) else brinkUiLabel(option)) },
                                onClick = { feedback(BrinkHaptic.Selection); category = option; optionsOpen = false },
                                trailingIcon = if (category == option) ({ Icon(BrinkSymbols.Check, null) }) else null)
                        }
                        HorizontalDivider()
                    }
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_follow_an_rss_feed_2c49dc)) },
                        leadingIcon = { Icon(BrinkSymbols.AddLink, null) }, onClick = { optionsOpen = false; leaveSearch { addingFeed = true } })
                }
            }
        }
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
        if (query.isEmpty()) {
            if (state.searchHistory.isNotEmpty()) {
                item(key = "recent-heading") { Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.brink_ui_recent_searches_228c84), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                    TextButton(onClick = { leaveSearch { clearingHistory = true } }) { Text(stringResource(R.string.brink_ui_clear_all_29a390)) }
                } }
                items(state.searchHistory, key = { "recent:$it" }) { term ->
                    ListItem(onClick = { feedback(BrinkHaptic.Selection); input.edit { replace(0, length, term) } },
                        content = { Text(term, maxLines = 1) }, leadingContent = { Icon(BrinkSymbols.History, null) },
                        trailingContent = { IconButton(onClick = { model.removeSearch(term) }) { Icon(BrinkSymbols.Close, stringResource(R.string.brink_ui_remove_from_recent_searches_389121, term)) } })
                }
            }
            return@results
        }
        if (searchLink != null) item(key = "search-link:${searchLink.link}") {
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
        if (mixedResults) item(key = "result-types") {
            LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                items(SearchResultsFilter.entries) { option ->
                    BrinkFilterPill(selected = activeFilter == option,
                        onClick = { resultsFilter = option },
                        label = { Text(brinkUiLabel(option.name)) })
                }
            }
        }
        if (category != "All") item(key = "clear-category") {
            Box(Modifier.padding(horizontal = BrinkSpacing.space200)) {
                BrinkFilterPill(selected = true, onClick = { category = "All" }, label = {
                    Text(stringResource(R.string.brink_design_clear_category, brinkUiLabel(category)))
                })
            }
        }
        if (searchable) when {
            offline -> item(key = "search-offline") {
                BrinkOfflineState(stringResource(if (hasResults) R.string.brink_empty_offline_saved_results
                    else R.string.brink_empty_offline_search), hasContent = hasResults, centerInList = true)
            }
            failure != null -> item(key = "search-failure") {
                val title = stringResource(R.string.brink_ui_online_results_unavailable_d85aa9)
                val action = stringResource(R.string.brink_ui_retry_942087)
                if (hasResults) BrinkCollectionStatus(title, failure, BrinkSymbols.CloudOff, BrinkEmptyStyle.Search,
                    BrinkSymbols.Refresh, action, retry)
                else EmptyCollection(title, failure, BrinkSymbols.CloudOff, BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(action, BrinkSymbols.Refresh, retry)
                }
            }
        }
        if (loading && !offline && !hasResults && failure == null) item(key = "search-loading") {
            Column {
                Box(Modifier.padding(horizontal = BrinkSpacing.space200)
                    .padding(top = BrinkSpacing.space200, bottom = BrinkSpacing.space100)) {
                    BrinkSkeletonLine(.36f, 20.dp)
                }
                BrinkRowSkeletons()
            }
        }
        if (correction != null && hasResults) item(key = "search-correction") {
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
            if (topSlot || showsHeading || showsHold.holding) item(key = "search-shows-preview") {
                BrinkHeldSection(showsHold) {
                    if (topShow != null) BrinkSearchTopResult(topShow, highlight, searchFollowActions)
                    else if (showsPending) BrinkSearchTopResultSkeleton()
                    if (showsHeading) {
                        val title = stringResource(showsTitle)
                        // The heading always keeps room for its See all button, which arrives with the answer.
                        SectionHeading(title, topSpacing = BrinkSpacing.space200, minHeight = BrinkSectionActionHeight,
                            action = if (allShows.size > listedShows.size) ({ feedback(BrinkHaptic.Selection); resultsFilter = SearchResultsFilter.Shows }) else null)
                    }
                    listedShows.forEach { show -> key(show.id) { ShowRow(show, openShow, follow = searchFollowActions, highlight = highlight) } }
                    // Same footprint as a show row with its follow button, so arrival swaps rows in place.
                    if (reservedShows > 0) BrinkRowSkeletons(count = reservedShows, trailing = true)
                }
            }
        } else {
            if (topShow != null) item(key = "top-result-${topShow.id}") {
                BrinkSearchTopResult(topShow, highlight, searchFollowActions)
            }
            val reservedShows = if (showsPending && topShow == null && activeFilter != SearchResultsFilter.Episodes) {
                (1 - allShows.size).coerceAtLeast(0)
            } else 0
            if ((allShows.isNotEmpty() || reservedShows > 0) && activeFilter != SearchResultsFilter.Episodes) {
                item(key = "search-shows-title") {
                    SectionHeading(stringResource(showsTitle), topSpacing = BrinkSpacing.space200)
                }
                items(allShows, key = { row -> "show-${row.id}" }) { show ->
                    ShowRow(show, openShow, follow = searchFollowActions, highlight = highlight)
                }
                if (reservedShows > 0) item(key = "search-shows-pending") {
                    BrinkRowSkeletons(count = reservedShows, trailing = true)
                }
            }
        }
        if (activeFilter != SearchResultsFilter.Shows && episodes.isNotEmpty()) item(key = "search-episodes-title") { SectionHeading(stringResource(R.string.brink_ui_episodes_83f972), "${derived.results.episodeMatches} results") }
        if (activeFilter != SearchResultsFilter.Shows) items(episodes, key = { it.id }) { episode ->
            EpisodeRow(episode, state, { playResult(episode) }, { openShow(episode.showId) }, { model.enqueue(episode) }, { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model)
        }
        if (activeFilter != SearchResultsFilter.Shows && query.isNotEmpty() && directoryEpisodes.isNotEmpty()) item(key = "search-directory-title") { SectionHeading(stringResource(R.string.brink_ui_episodes_from_all_podcasts_415fef), "${directoryEpisodes.size} results") }
        if (activeFilter != SearchResultsFilter.Shows && query.isNotEmpty()) items(directoryEpisodes, key = { "directory:" + it.feedUrl + "|" + it.guid.ifBlank { it.audio } }) { row ->
            // The card already heads the row with the show name; the details line is date and length only.
            val details = listOfNotNull(
                row.publishedAt.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
                row.durationMs.takeIf { it > 0 }?.let(::brinkDuration)).joinToString(" · ")
            val cover = R.drawable.brink_podcast_placeholder
            val sampled = rememberInboxButtonColors(cover, row.artworkUrl)
            val colors = remember(sampled) { brinkSoftPastelColors(sampled) }
            BrinkFeedEpisodeCard(row.title, row.showTitle, cover, row.artworkUrl,
                onOpen = { feedback(BrinkHaptic.Press); openDirectoryEpisode(row) }, onShow = null,
                modifier = Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50),
                compact = state.librarySettings.inbox.compact, metadata = details.takeIf(String::isNotBlank),
                palette = colors.takeUnless { LocalBrinkDarkTheme.current })
        }
        brinkYouTubeDirectory(youtubeChannels, youtubeExpanded, toggleExpanded = { youtubeExpanded = !youtubeExpanded },
            open = { channel -> feedback(BrinkHaptic.Selection); putLink(channel.webUrl) })
        if (searchable && !offline && !loading && !hasResults && failure == null) {
            item(key = "search-empty") {
                EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619),
                    stringResource(R.string.brink_ui_try_another_show_guest_or_topic_cb57d4), BrinkSymbols.Search, BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { input.edit { replace(0, length, "") } }
                }
            }
        }
    }
    val searchList = rememberLazyListState()
    val toggleDiscoverCategory: (BrinkChartCategory?) -> Unit = { chosen ->
        discoverGenres = brinkToggleDiscoverGenre(discoverGenres, chosen?.genre)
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
    val searchFieldColors = SearchBarDefaults.inputFieldColors(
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
        containerColor = if (dark) searchScheme.surfaceContainerHigh else searchScheme.surfaceContainerLow,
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
            Column(Modifier.padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space100),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                BrinkPageHeader(
                    title = if (showCharts) brinkUiLabel("Discover") else brinkUiLabel("Search"),
                    onProfile = openProfile,
                    titleStyle = if (showCharts) MaterialTheme.typography.displaySmallEmphasized.brinkDiscoverDisplay()
                        else MaterialTheme.typography.headlineLargeEmphasized,
                )
                SearchBar(state = searchBar, inputField = searchInput, colors = collapsedSearchColors, modifier = Modifier.fillMaxWidth())
            }
        }
        if (showCharts) {
            if (searchable) brinkSearchCharts(storefront, state.librarySettings.region, categoryPills, shelfCategories,
                selectedCategories, charts, offline, discoverActions,
                onCategory = toggleDiscoverCategory,
                onAllCategories = { choosingCategory = true },
                onRegion = { region -> model.updateLibrarySettings { it.copy(region = region) } },
                retry = { chartRefresh++ })
        } else if (!searchExpanded) results()
    }
    androidx.activity.compose.BackHandler(showCharts && discoverGenres.isNotEmpty() && !searchExpanded) { toggleDiscoverCategory(null) }
    if (choosingCategory) BrinkDiscoverCategoriesSheet(discoverGenres, toggleDiscoverCategory, onDismiss = { choosingCategory = false })
    val docked = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp >= 600
    val expandedResults: @Composable ColumnScope.() -> Unit = {
        val sizing = if (docked) Modifier.heightIn(max = 420.dp) else Modifier.weight(1f)
        LazyColumn(sizing.fillMaxWidth().imePadding().navigationBarsPadding(), state = expandedResultsList,
            contentPadding = PaddingValues(top = BrinkSpacing.space100, bottom = BrinkSpacing.space200),
            content = results)
    }
    if (docked) ExpandedDockedSearchBar(searchBar, searchInput, colors = dockedSearchColors, content = expandedResults)
    else ExpandedFullScreenSearchBar(searchBar, searchInput, colors = expandedSearchColors, content = expandedResults)
    if (clearingHistory) BrinkAlertDialog(onDismissRequest = { clearingHistory = false }, title = { Text(stringResource(R.string.brink_ui_clear_recent_searches_7c4fe3)) },
        text = { Text(stringResource(R.string.brink_ui_your_search_history_on_this_phone_will_be_removed_5c840a)) },
        confirmButton = { TextButton(onClick = { clearingHistory = false; model.clearSearchHistory() }) { Text(stringResource(R.string.brink_ui_clear_83b12c)) } },
        dismissButton = { TextButton(onClick = { clearingHistory = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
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
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onDone = { if (normalizedFeed != null) submit() })) },
        confirmButton = {
            TextButton(enabled = normalizedFeed != null, onClick = submit) {
                Text(stringResource(if (normalizedFeed != null && BrinkYouTubeFeedUrl.isYouTubeLink(normalizedFeed)) R.string.brink_youtube_lookup
                    else R.string.brink_ui_follow_641d1e))
            }
        },
        dismissButton = { TextButton(onClick = { addingFeed = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

@Composable
internal fun ShowScreen(show: Show, state: BrinkState, model: BrinkViewModel, openShow: (String) -> Unit = {},
    onBack: () -> Unit, onToolbarScrolled: (Boolean) -> Unit, onOpenEpisode: (String) -> Unit, play: (Episode) -> Unit) {
    val fold = brinkWindowFold()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val split = BrinkAdaptivePolicy.showSplit(maxWidth.value, maxHeight.value, fold, rtl)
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
    var showArchived by rememberSaveable(show.id) { mutableStateOf(state.librarySettings.showArchived) }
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
    val episodes = rememberBrinkShowEpisodes(show, filter, state, model, listState, firstEpisodeRow, includeArchived = showArchived)
    val index = episodes.index
    val hasEpisodes = (index?.sourceCount ?: 0) > 0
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
    LaunchedEffect(listState) {
        snapshotFlow { split == null && scrolledUnderBar }.collect { updateToolbar(it) }
    }
    var previousFilter by rememberSaveable(show.id) { mutableStateOf(filterKey) }
    val selection = rememberBrinkEpisodeSelection("show:${show.id}:${filter.key}")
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
        if (previousFilter != filterKey) { listState.scrollToItem(0); previousFilter = filterKey }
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
    var selectionHeight by remember(selection.active, density) { mutableIntStateOf(0) }
    val selectionInset = with(density) { selectionHeight.toDp() }
    // The bar floats over the top of the list, so by geometry alone its buttons tied with the list (both start at the
    // top edge) and the order screen readers walk changed as rows scrolled beneath it. As its own traversal group
    // placed first, Back, Play and More always come before the page and are sorted on their own.
    val toolbar: @Composable (Boolean) -> Unit = { scrolled ->
        Box(Modifier.semantics { isTraversalGroup = true; traversalIndex = -1f }) {
            BrinkArtworkDetailToolbar(onBack = onBack, topInset = topInset, scrolled = scrolled, transparent = true) {
                BrinkShowPageActions(show, state, model, hasEpisodes) { playEpisode(it) }
            }
        }
    }
    val header: @Composable () -> Unit = {
        BrinkShowHeader(show, onShowDetails = { feedback(BrinkHaptic.Press); showDetails = true }) { sideBySide ->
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
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState())
                    .padding(bottom = bottomInset + BrinkSpacing.space300)) {
                    // The cover is square and full-width in this pane, so its height is the pane's width.
                    Box(Modifier.brinkTrailingBlend(pageColor, rtl, squareTop = true)) { header() }
                    if (hasShowLinks) links()
                }
            }
            if (split.gap > 0f) Spacer(Modifier.width(split.gap.dp))
        }
        LazyColumn(Modifier.weight(1f).fillMaxHeight()
            .then(if (split == null) Modifier.brinkProgressiveTopBlur(listState, topInset + ShowToolbarHeight) else Modifier),
            state = listState,
            contentPadding = PaddingValues(top = if (split != null) topInset + ShowToolbarHeight + BrinkSpacing.space100 else 0.dp,
                bottom = bottomInset + selectionInset + BrinkSpacing.space300)) {
        if (split == null) {
            item(key = "show-top-extension") { BrinkArtworkTopExtension(topInset + ShowToolbarHeight) }
            item(key = "show-header") { header() }
            if (hasShowLinks) item(key = "show-links") { links() }
        }
        item(key = "show-filters") {
            LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.space300), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                items(BrinkShowFilter.entries, key = { it.key }) { option ->
                    BrinkFilterPill(selected = filter == option, onClick = { filterKey = option.key }, label = { Text(stringResource(option.label)) }, artwork = true)
                }
                if (filter == BrinkShowFilter.Episodes) item { BrinkFilterPill(selected = showArchived, onClick = { showArchived = !showArchived },
                    label = { Text(stringResource(R.string.brink_ui_show_archived_e9de9f)) }, leadingIcon = { Icon(BrinkSymbols.Inventory2, null, Modifier.size(18.dp)) },
                    artwork = true) }
                item { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); bookmarks = true },
                    label = { Text(stringResource(R.string.brink_ui_bookmarks_96316f)) }, leadingIcon = { Icon(BrinkSymbols.BookmarkBorder, null, Modifier.size(18.dp)) }) }
            }
        }
        item(key = "show-episode-count") {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300), verticalAlignment = Alignment.CenterVertically) {
                if (waitingForEpisodes) Box(Modifier.weight(1f)) { BrinkSkeletonLine(.44f, 14.dp) }
                else Text(pluralStringResource(R.plurals.brink_queue_episodes, episodes.total, episodes.total), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                if (!selection.active) TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() },
                    enabled = !state.bulkWorking && !state.restoring && episodes.visibleCount > 0) { Text(stringResource(R.string.brink_ui_select_2a7802)) }
            }
        }
        if (loadError != null) item(key = "refresh-error") {
            when {
                offline -> BrinkOfflineState(stringResource(if (hasEpisodes) R.string.brink_empty_offline_show_saved
                    else R.string.brink_empty_offline_show), hasContent = hasEpisodes, centerInList = true)
                hasEpisodes -> BrinkCollectionStatus(stringResource(R.string.brink_empty_show_refresh_failed), loadError,
                    BrinkSymbols.CloudOff, BrinkEmptyStyle.Collection, BrinkSymbols.Refresh,
                    stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) { model.refreshShow(show.id) }
                else -> EmptyCollection(stringResource(R.string.brink_empty_show_load_failed), loadError, BrinkSymbols.CloudOff, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), BrinkSymbols.Refresh) { model.refreshShow(show.id) }
                }
            }
        }
        if (index != null) items(episodes.rowCount, key = index::rowKey,
            contentType = { if (index.rowLabel(it) == null) "episode" else "episode-group" }) { row ->
            Box(brinkAnimateItem()) {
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
                        if (episodeArtwork) episode.artworkUrl else show.artworkUrl.ifBlank { episode.artworkUrl },
                        openDetails = onOpenEpisode,
                        play = { playEpisode(it) })
                }
            }
        }
        if (episodes.error != null) item(key = "episode-query-error") {
            Column(Modifier.padding(BrinkSpacing.space300)) {
                Text(stringResource(episodes.error), color = MaterialTheme.colorScheme.onSurfaceVariant)
                TextButton(onClick = episodes.retry) { Text(stringResource(R.string.brink_ui_retry_loading_episodes_dd9982)) }
            }
        }
        if (episodes.hasMore) item(key = "load-more") {
            TextButton(onClick = { haptic(false); episodes.more() }, enabled = episodes.error == null,
                modifier = Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) { Text(stringResource(R.string.brink_label_load_more_episodes_of, episodes.visibleCount, episodes.total)) }
        }
        if (waitingForEpisodes) item(key = "show-loading") {
            BrinkRowSkeletons(episode = true, card = true, rowHeight = 80.dp)
        } else if (episodes.visibleCount == 0 && episodes.error == null && (loadError == null || hasEpisodes)) item(key = "show-empty") {
            when {
                publisherUnavailable -> BrinkOfflineState(stringResource(R.string.brink_empty_offline_show), centerInList = true)
                // Episodes lists what's left to hear. A fully played show said "No episodes available" and offered a
                // refresh, as if its feed were empty.
                filter == BrinkShowFilter.Episodes && hasEpisodes -> EmptyCollection(stringResource(R.string.brink_library_caught_up),
                    stringResource(if (showArchived) R.string.brink_ui_played_episodes_are_under_completed_a8439e
                        else R.string.brink_ui_played_episodes_are_under_completed_arch_5e49d4),
                    BrinkSymbols.CheckCircle, action = {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_show_completed_200034), BrinkSymbols.CheckCircle) { feedback(BrinkHaptic.Selection); filterKey = BrinkShowFilter.Completed.key }
                    }, centerInList = true)
                else -> {
                    val (title, message, icon) = when (filter) {
                        BrinkShowFilter.Completed -> Triple(R.string.brink_empty_completed, R.string.brink_empty_completed_support, BrinkSymbols.CheckCircle)
                        BrinkShowFilter.Archived -> Triple(R.string.brink_empty_archived, R.string.brink_empty_archived_support, BrinkSymbols.Archive)
                        BrinkShowFilter.Liked -> Triple(R.string.brink_empty_liked, R.string.brink_empty_liked_support, BrinkSymbols.FavoriteBorder)
                        BrinkShowFilter.InProgress -> Triple(R.string.brink_empty_in_progress, R.string.brink_empty_in_progress_support, BrinkSymbols.PauseCircleOutline)
                        BrinkShowFilter.Episodes -> Triple(R.string.brink_empty_show_episodes, 0, BrinkSymbols.Podcasts)
                    }
                    val refresh: (@Composable () -> Unit)? = if (filter == BrinkShowFilter.Episodes && show.feedUrl.isNotBlank() && !offline) ({
                        BrinkEmptyAction(stringResource(R.string.brink_ui_refresh_show_8afdef), BrinkSymbols.Refresh) { model.refreshShow(show.id) }
                    }) else null
                    EmptyCollection(stringResource(title), if (message == 0) "" else stringResource(message), icon, action = refresh, centerInList = true)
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
        if (selection.active) {
            Box(Modifier.align(Alignment.BottomCenter).padding(bottom = bottomInset)
                .onSizeChanged { selectionHeight = it.height }) {
                BrinkBulkSelectionBar(selection, state, model, shownIds)
            }
        }
    }

    if (showDetails) BrinkShowDetailsSheet(show) { showDetails = false }
    if (bookmarks) BrinkShowBookmarksPage(show, state, model, onOpenEpisode) { bookmarks = false }
}

@Composable
internal fun CollectionScreen(title: String, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit,
    onBack: (() -> Unit)? = null, playFrom: ((Episode, BrinkAutoPlaySource) -> Unit)? = null, opening: Int = 0,
    openInbox: (() -> Unit)? = null, openDownloadSettings: (() -> Unit)? = null) {
    when (title) {
        "Continue Listening" -> BrinkContinueListeningScreen(state, model, { onBack?.invoke() }, openEpisode, show, play)
        "Downloads" -> BrinkDownloadsScreen(state, model, play, show, openEpisode, onBack, openInbox, openDownloadSettings)
        "History" -> BrinkHistoryScreen(state, model, play, show, onBack)
        "Bookmarks" -> BrinkBookmarksScreen(state, model, openEpisode, show, onClose = onBack)
        "Up Next" -> BrinkUpNext(state, model, play, show, openEpisode, openInbox = openInbox, onBack = onBack)
        "Playlists" -> PlaylistsScreen(state, model, play, show, onBack, openEpisode, playFrom, opening)
        else -> BrinkSavedEpisodeCollection(title, state, model, play, show, openEpisode, onBack)
    }
}

@Composable
internal fun SettingsScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, initialCategory: String?,
    onBackup: () -> Unit, onImportOpml: () -> Unit = {}, onRestore: () -> Unit = {}) {
    var legal by rememberSaveable { mutableStateOf(false) }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val twoPane = BrinkAdaptivePolicy.settingsTwoPane(maxWidth.value, maxHeight.value)
        BrinkSubpageTransition(legal, depth = { if (it) 1 else 0 }, label = "Settings licences") { open ->
            if (open) {
                androidx.activity.compose.BackHandler { legal = false }
                BrinkOpenSourceScreen { legal = false }
            } else BrinkSettingsContent(state, model, onBack, initialCategory, onBackup, onImportOpml, onRestore,
                twoPane = twoPane, onLicenses = { legal = true })
        }
    }
}

@Composable
private fun BrinkSettingsContent(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit, initialCategory: String?,
    onBackup: () -> Unit, onImportOpml: () -> Unit, onRestore: () -> Unit, twoPane: Boolean, onLicenses: () -> Unit) {
    val resources = androidx.compose.ui.platform.LocalResources.current
    var page by rememberSaveable(initialCategory) { mutableStateOf(initialCategory) }
    val backFromCategory: () -> Unit = { if (initialCategory != null) onBack() else page = null }
    androidx.activity.compose.BackHandler(!twoPane && page != null, onBack = backFromCategory)
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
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
    val clearSettingsQuery: () -> Unit = { settingsQuery = "" }
    val filter = settingsQuery.trim()
    val context = androidx.compose.ui.platform.LocalContext.current
    val bottomNavigationSearch = remember(context) {
        listOf(R.string.brink_bottom_player, R.string.brink_player_strip, R.string.brink_player_classic).map(context::getString)
    }
    // Also needed while the Inbox category slides out after back.
    val hiddenInboxShows = rememberBrinkHiddenInboxShows(state.shows, state.librarySettings.inbox.hiddenShows)
    val categories: LazyListScope.() -> Unit = {
            item(key = "settings-search") {
                Box(Modifier.padding(bottom = BrinkSpacing.space200)) {
                    BrinkPageSearchField(settingsQuery, stringResource(R.string.brink_search_settings)) {
                        settingsQuery = it.take(120)
                    }
                }
            }
            if (filter.isEmpty() && brinkPlayPaywall != null) item(key = "settings-brink-plus") {
                val openPaywall = LocalBrinkPlusPaywall.current
                val member = BrinkPlusAccess.locksFeatures && rememberBrinkPlusUnlocked()
                val (container, content) = brinkPastelPair(1)
                Box(Modifier.padding(bottom = BrinkSpacing.space200)) {
                    SegmentedListItem(onClick = { feedback(BrinkHaptic.Press); openPaywall(null) },
                        selected = false,
                        shapes = ListItemDefaults.segmentedShapes(0, 1),
                        content = { Text(stringResource(R.string.brink_plus)) },
                        supportingContent = { Text(stringResource(if (member) R.string.brink_plus_profile_member else R.string.brink_plus_profile_detail)) },
                        leadingContent = { BrinkShapedIcon(BrinkSymbols.GraphicEq, MaterialShapes.Cookie9Sided, container, content, size = 36.dp) },
                        trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
                        modifier = Modifier.heightIn(min = 60.dp),
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer))
                }
            }
            val matching = BrinkSettingsCategory.entries.filter { category ->
                resources.getString(category.title).contains(filter, ignoreCase = true) ||
                    resources.getString(category.summary).contains(filter, ignoreCase = true) ||
                    (category == BrinkSettingsCategory.Appearance && bottomNavigationSearch.any { it.contains(filter, ignoreCase = true) })
            }
            val groups = if (filter.isEmpty()) BrinkSettingsCategory.groups else listOf(matching)
            val headings = listOf(R.string.brink_settings_group_general, R.string.brink_ui_playback_2db1db, R.string.brink_settings_group_queue, R.string.brink_settings_group_storage, R.string.brink_settings_group_privacy, R.string.brink_settings_group_help)
            groups.forEachIndexed { group, categories ->
                if (categories.isNotEmpty()) item(key = "settings-group-$group") {
                    Column(Modifier.padding(bottom = if (group == groups.lastIndex) 0.dp else BrinkSpacing.space200),
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        if (filter.isEmpty()) Text(stringResource(headings[group]), style = MaterialTheme.typography.titleMediumEmphasized,
                            modifier = Modifier.padding(start = BrinkSpacing.space50))
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
                            // By ordinal alone, Storage and Import & export (and some search results) shared one pastel side by side.
                            val pastels = remember(categories) { brinkNeighbourPastels(categories.map { it.ordinal }) }
                            categories.forEachIndexed { index, category ->
                                val (container, content) = brinkPastelPair(pastels[index])
                                SegmentedListItem(onClick = { feedback(BrinkHaptic.Press); page = category.name },
                                    selected = twoPane && category == current,
                                    shapes = ListItemDefaults.segmentedShapes(index, categories.size),
                                    content = { Text(stringResource(category.title)) },
                                    supportingContent = if (filter.isNotEmpty()) ({ Text(stringResource(category.summary)) }) else null,
                                    leadingContent = { BrinkShapedIcon(category.icon, MaterialShapes.Circle, container, content, size = 36.dp) },
                                    trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
                                    modifier = Modifier.heightIn(min = 60.dp),
                                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainer))
                            }
                        }
                    }
                }
            }
            if (matching.isEmpty()) item(key = "settings-empty") {
                EmptyCollection(stringResource(R.string.brink_empty_settings), stringResource(R.string.brink_empty_search_support),
                    BrinkSymbols.Search, BrinkEmptyStyle.Search, centerInList = true) {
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
            BrinkSettingsCategory.HomeSections -> item {
                BrinkSettingsSection(stringResource(R.string.brink_settings_home_sections)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_continue_listening_7d9d58), "",
                        state.librarySettings.inbox.showContinueListening, enabled) { value ->
                        model.updateLibrarySettings { it.copy(inbox = it.inbox.copy(showContinueListening = value)) }
                    }
                }
            }
            BrinkSettingsCategory.General -> {
                brinkDefaultPlaybackSections(state.playbackSettings, enabled, BrinkSpacing.space300, model::updatePlaybackSettings)
            }
            BrinkSettingsCategory.UpNext -> item {
                BrinkSettingsSection(stringResource(R.string.brink_ui_up_next_f9730e)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_play_up_next_on_tap_8ffd15), stringResource(R.string.brink_ui_turn_off_to_open_episode_details_hold_a_row_to_reo_a963e2),
                        state.playbackSettings.upNextTapToPlay, enabled) { value -> model.updatePlaybackSettings { it.copy(upNextTapToPlay = value) } }
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_up_next_swipe_4ee858), state.playbackSettings.queueSwipeDefault, BrinkQueueSwipeDefault.entries,
                        { if (it == BrinkQueueSwipeDefault.Next) "Play next" else "Play last" }, enabled) { value -> model.updatePlaybackSettings { it.copy(queueSwipeDefault = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_label_shuffle_up_next), "", state.playbackSettings.upNextShuffle, enabled) { model.toggleUpNextShuffle() }
                }
            }
            BrinkSettingsCategory.Playback -> {
                item { BrinkSettingsSection(stringResource(R.string.brink_playback_start_resume)) {
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_playback_autoplay),
                        stringResource(R.string.brink_ui_when_up_next_ends_keep_playing_the_next_unplayed_e_405cee),
                        state.playbackSettings.autoPlayOnEmpty, enabled,
                    ) { value -> model.updatePlaybackSettings { it.copy(autoPlayOnEmpty = value) } }
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_playback_resume), stringResource(R.string.brink_playback_resume_help),
                        state.playbackSettings.intelligentResumption, enabled,
                    ) { value -> model.updatePlaybackSettings { it.copy(intelligentResumption = value) } }
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_ui_follow_shows_you_play_9e9079),
                        stringResource(R.string.brink_ui_automatically_follow_a_podcast_when_you_play_one_o_7c2ef5),
                        state.playbackSettings.autoFollowOnPlay, enabled,
                    ) { value -> model.updatePlaybackSettings { it.copy(autoFollowOnPlay = value) } }
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_bedtime_57f8d3)) {
                    BrinkBedtimeOptions(state.sleepSettings, enabled, model::updateSleepSettings)
                } }
                item { BrinkSettingsSection(stringResource(R.string.brink_playback_player_display)) {
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_ui_open_player_when_playback_starts_ca2fcc),
                        stringResource(R.string.brink_ui_resume_listening_shortcut_b66613),
                        state.playbackSettings.autoOpenPlayer, enabled,
                    ) { value -> model.updatePlaybackSettings { it.copy(autoOpenPlayer = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_keep_screen_awake_4a6be3), stringResource(R.string.brink_ui_while_audio_is_playing_and_brink_is_open_10c337), state.playbackSettings.keepScreenAwake, enabled) { value -> model.updatePlaybackSettings { it.copy(keepScreenAwake = value) } }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_adjust_remaining_time_025558), stringResource(R.string.brink_ui_account_for_playback_speed_in_the_player_s_time_re_5b4dd0), state.playbackSettings.adjustRemainingTime, enabled) { value -> model.updatePlaybackSettings { it.copy(adjustRemainingTime = value) } }
                } }
                item { val plusPaywall = LocalBrinkPlusPaywall.current; BrinkSettingsSection(stringResource(R.string.brink_playback_interruptions)) {
                    val interruptionLabels = BrinkPlayOverNotifications.entries.associateWith { stringResource(brinkPlayOverNotificationsLabel(it)) }
                    BrinkSettingsChoice(
                        stringResource(R.string.brink_playback_notifications), state.playbackSettings.playOverNotifications,
                        BrinkPlayOverNotifications.entries, interruptionLabels::getValue, enabled,
                    ) { value -> model.updatePlaybackSettings { it.copy(playOverNotifications = value) } }
                    BrinkSettingsSwitch(
                        stringResource(R.string.brink_publisher_ad_auto), stringResource(R.string.brink_publisher_ad_auto_help),
                        state.playbackSettings.skipPublisherAds, enabled,
                    ) { value -> if (!value || brinkPlusAllows(plusPaywall, BrinkPlusFeature.AdSkipping)) model.updatePlaybackSettings { it.copy(skipPublisherAds = value) } }
                } }
            }
            BrinkSettingsCategory.Notifications -> item { BrinkNotificationSettingsSection(state, model, enabled) }
            BrinkSettingsCategory.Inbox -> {
                item { BrinkShowDisplaySettingsSection(model, state.showDisplayVersion, enabled) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_episode_lists_ebb746)) {
                    BrinkSettingsChoice(stringResource(R.string.brink_ui_episode_row_button_a28a06), state.playbackSettings.episodeRowDefault, BrinkEpisodeRowDefault.entries,
                        { if (it == BrinkEpisodeRowDefault.Play) "Play" else "Download" }, enabled) { value -> model.updatePlaybackSettings { it.copy(episodeRowDefault = value) } }
                } }
                brinkInboxSettings(state.librarySettings.inbox, hiddenInboxShows, emptyMap()) { update ->
                    model.updateLibrarySettings { it.copy(inbox = update(it.inbox)) }
                }
            }
            BrinkSettingsCategory.Appearance -> {
                item { BrinkAppearanceSettingsSection(state, model, enabled) }
                item(key = "bottom-navigation-style") {
                    BrinkBottomPlayerStyleSettings(state.librarySettings.bottomPlayerStyle, enabled) { style ->
                        model.updateLibrarySettings { it.copy(bottomPlayerStyle = style) }
                    }
                }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_app_0d04bf)) {
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_haptic_feedback_153d8b), stringResource(R.string.brink_ui_feel_selections_playback_and_saved_moments_d63f74), state.haptics, enabled, model::haptics)
                } }
                item { BrinkHomeScreenSettingsCard(state) { model.message(it) } }
            }
            BrinkSettingsCategory.Storage -> {
                item { BrinkStorageSettingsSection(state, model, enabled, onImportOpml, parts = setOf("storage", "data")) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_offline_listening_5f59e9), stringResource(R.string.brink_ui_saved_downloads_stay_on_this_device_streaming_cach_05e929)) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_fix_downloads_81b6c2), stringResource(R.string.brink_ui_find_completed_files_and_restore_offline_links_f67e29), BrinkSymbols.Build, enabled) { repairDownloads = true }
                    BrinkSettingsSwitch(stringResource(R.string.brink_ui_downloads_on_mobile_data_4fc46f), stringResource(R.string.brink_ui_applies_to_new_manual_downloads_c52c5c), state.meteredDownloads, enabled, model::meteredDownloads)
                } }
            }
            BrinkSettingsCategory.AutoArchive -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_auto_archive_eca6b8), stringResource(R.string.brink_ui_archive_hides_episodes_and_removes_offline_copies__77b5d2)) {
                BrinkSettingsChoice(stringResource(R.string.brink_ui_archive_played_episodes_1f3ea4), state.retentionSettings.played, BrinkArchivePlayed.entries, ::brinkPlayedRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(played = value) } }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_archive_inactive_episodes_0140ff), state.retentionSettings.inactive, BrinkArchiveInactive.entries, ::brinkInactiveRetentionLabel, enabled) { value -> model.updateRetentionSettings { it.copy(inactive = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_include_liked_episodes_b4c1bc), stringResource(R.string.brink_ui_allow_automatic_archive_to_include_episodes_you_li_79c5e1), state.retentionSettings.includeLiked, enabled) { value -> model.updateRetentionSettings { it.copy(includeLiked = value) } }
            } }
            BrinkSettingsCategory.AutoDownload -> item { val paywall = LocalBrinkPlusPaywall.current; BrinkSettingsSection(stringResource(R.string.brink_ui_auto_download_7bfee2)) {
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_automatic_downloads_349326), stringResource(R.string.brink_ui_allow_background_download_rules_27ad66), automation.enabled, enabled) { value -> if (!value || brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads)) model.updateDownloadAutomation { it.copy(enabled = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_download_up_next_ba42ff), stringResource(R.string.brink_ui_save_queued_episodes_for_offline_listening_a4bf1e), automation.autoDownloadUpNext, enabled) { value -> if (!value || brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads)) model.updateDownloadAutomation { it.copy(autoDownloadUpNext = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_download_when_following_89693a), stringResource(R.string.brink_ui_save_the_latest_episode_when_you_follow_a_show_9821b1), automation.autoDownloadOnFollow, enabled) { value -> if (!value || brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads)) model.updateDownloadAutomation { it.copy(autoDownloadOnFollow = value) } }
                BrinkSettingsAction(stringResource(R.string.brink_ui_download_playlists_automatically_1f4e1b), stringResource(R.string.brink_label_selected, playlistOptions.count { it.first in automation.playlistIds }), BrinkSymbols.PlaylistPlay,
                    enabled && playlistOptions.isNotEmpty()) { if (brinkPlusAllows(paywall, BrinkPlusFeature.SmartDownloads)) playlists = true }
                BrinkSettingsChoice(stringResource(R.string.brink_ui_limit_per_show_480ff0), automation.perShowLimit, listOf(1, 2, 3, 5, 10), { resources.getQuantityString(R.plurals.brink_queue_episodes, it, it) }, enabled) { value -> model.updateDownloadAutomation { it.copy(perShowLimit = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_only_on_wi_fi_60e232), stringResource(R.string.brink_ui_manual_downloads_use_the_mobile_data_setting_in_st_c76763), automation.wifiOnly, enabled) { value -> model.updateDownloadAutomation { it.copy(wifiOnly = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_only_while_charging_06587d), stringResource(R.string.brink_ui_applies_to_automatic_downloads_0d13d8), automation.onlyWhenCharging, enabled) { value -> model.updateDownloadAutomation { it.copy(onlyWhenCharging = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_clean_up_played_automatic_downloads_f20b74), stringResource(R.string.brink_ui_after_24_hours_keeps_manual_copies_likes_bookmarks_39fe92), automation.cleanupPlayed, enabled) { value -> model.updateDownloadAutomation { it.copy(cleanupPlayed = value) } }
            } }
            BrinkSettingsCategory.AutoAdd -> item { BrinkAutoQueueSettingsSection(model, state, enabled) }
            BrinkSettingsCategory.Headphones -> item {
                BrinkHeadphoneSettings(state.playbackSettings, enabled, model::updatePlaybackSettings, BrinkSpacing.space300)
            }
            BrinkSettingsCategory.ImportExport -> {
                item { BrinkStorageSettingsSection(state, model, enabled, onImportOpml, parts = setOf("import")) }
                item { BrinkSettingsSection(stringResource(R.string.brink_ui_export_and_backup_7979b1)) {
                    BrinkOpmlExportAction(model, enabled)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_library_backup_3bc589), stringResource(R.string.brink_ui_google_drive_backups_and_portable_recovery_files_58f148), BrinkSymbols.Backup, enabled, onBackup)
                    BrinkSettingsAction(stringResource(R.string.brink_ui_restore_library_213b17), stringResource(R.string.brink_ui_choose_a_brink_android_backup_895a4e), BrinkSymbols.Restore, !state.restoring && !state.bulkWorking, onRestore)
                } }
                item {
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                        BrinkSettingsAction(stringResource(R.string.brink_settings_update_preferences),
                            stringResource(R.string.brink_onboarding_replay_detail), BrinkSymbols.AutoAwesome, enabled) { personalizing = true }
                    }
                }
            }
            // The intro sits above the group as its subtitle; inside the group the rounded corner clipped its first letter.
            BrinkSettingsCategory.Privacy -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_privacy_54a57c),
                stringResource(R.string.brink_ui_your_library_is_stored_on_this_device_save_a_backu_749956)) {
                val context = androidx.compose.ui.platform.LocalContext.current
                BrinkSettingsAction(stringResource(R.string.brink_ui_privacy_policy_ba445c), stringResource(R.string.brink_ui_how_brink_handles_your_information_7727f9), BrinkSymbols.PrivacyTip) { openBrinkLink(context, "https://www.gowthamoleti.com/brink/privacy") }
            } }
            BrinkSettingsCategory.Advanced -> item { BrinkSettingsSection(stringResource(R.string.brink_ui_advanced_9f088d)) {
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_prioritise_seek_accuracy_9c7b07), stringResource(R.string.brink_ui_slower_but_exact_seeking_in_some_mp3_files_applies_78bb9e), state.playbackSettings.prioritizeSeekAccuracy, enabled) { value -> model.updatePlaybackSettings { it.copy(prioritizeSeekAccuracy = value) } }
                BrinkSettingsSwitch(stringResource(R.string.brink_ui_cache_whole_episode_while_streaming_83f828), stringResource(R.string.brink_ui_save_the_rest_of_a_streamed_episode_to_temporary_s_2aa44e), state.playbackSettings.cacheWholeEpisode, enabled) { value -> model.updatePlaybackSettings { it.copy(cacheWholeEpisode = value) } }
            } }
            BrinkSettingsCategory.Help -> item { BrinkHelpContent(state, model) }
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
    CompositionLocalProvider(LocalBrinkSettingsAccents provides true) {
        val settingsTitle = stringResource(R.string.brink_ui_settings_74a883)
        if (twoPane) BrinkPushedPage(settingsTitle, onBack, Modifier.imePadding(), pinTopInset = true) { panes ->
            val pads = brinkPageContentPadding(horizontal = BrinkSpacing.space200, top = 0.dp)
            Row(panes.fillMaxSize()) {
                LazyColumn(Modifier.width(308.dp).fillMaxHeight(), state = rootList, contentPadding = pads, content = categories)
                VerticalDivider(Modifier.fillMaxHeight())
                LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = detailList, contentPadding = pads) { details(current) }
            }
        } else BrinkSubpageTransition(current, depth = { if (it == null) 0 else 1 }, label = "Settings category") { shown ->
            BrinkPushedPage(shown?.let { stringResource(it.title) } ?: settingsTitle,
                if (shown == null) onBack else backFromCategory, Modifier.imePadding(), pinTopInset = true) { list ->
                val pads = brinkPageContentPadding(horizontal = BrinkSpacing.space200, top = 0.dp)
                if (shown == null) LazyColumn(list.fillMaxSize(), state = rootList, contentPadding = pads, content = categories)
                else LazyColumn(list.fillMaxSize(), state = rememberLazyListState(), contentPadding = pads) { details(shown) }
            }
        }
    if (repairDownloads) BrinkDownloadRepairSheet(enabled) { repairDownloads = false }
    }
    if (personalizing) BrinkPersonalizationDialog(model, state) { personalizing = false }
    if (playlists) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_automatic_playlist_downloads_104f19), { playlists = false }) {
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

/** Settings index follows Brink’s iOS task groups for Android-supported controls. */
internal enum class BrinkSettingsCategory(@androidx.annotation.StringRes val title: Int, @androidx.annotation.StringRes val summary: Int,
    val icon: androidx.compose.ui.graphics.vector.ImageVector) {
    General(R.string.brink_settings_category_general, R.string.brink_settings_category_general_summary, BrinkSymbols.Tune),
    Playback(R.string.brink_settings_category_playback, R.string.brink_settings_category_playback_summary, BrinkSymbols.PlayCircleOutline),
    UpNext(R.string.brink_ui_up_next_f9730e, R.string.brink_settings_category_up_next_summary, BrinkSymbols.QueueMusic),
    HomeSections(R.string.brink_settings_home_sections, R.string.brink_settings_category_home_sections_summary, BrinkSymbols.Dashboard),
    Notifications(R.string.brink_ui_notifications_788011, R.string.brink_settings_category_notifications_summary, BrinkSymbols.Notifications),
    Appearance(R.string.brink_settings_category_appearance, R.string.brink_settings_category_appearance_summary, BrinkSymbols.Palette),
    Inbox(R.string.brink_settings_category_inbox, R.string.brink_settings_category_inbox_summary, BrinkSymbols.Inbox),
    Storage(R.string.brink_settings_category_storage, R.string.brink_settings_category_storage_summary, BrinkSymbols.Storage),
    AutoArchive(R.string.brink_settings_category_auto_archive, R.string.brink_settings_category_auto_archive_summary, BrinkSymbols.Archive),
    AutoDownload(R.string.brink_ui_downloads_d5fdc1, R.string.brink_settings_category_auto_download_summary, BrinkSymbols.Download),
    AutoAdd(R.string.brink_settings_category_auto_add, R.string.brink_settings_category_auto_add_summary, BrinkSymbols.PlaylistAdd),
    Headphones(R.string.brink_ui_headphone_controls_47293c, R.string.brink_settings_category_headphones_summary, BrinkSymbols.Headphones),
    ImportExport(R.string.brink_settings_category_import_export, R.string.brink_settings_category_import_export_summary, BrinkSymbols.ImportExport),
    Privacy(R.string.brink_ui_privacy_54a57c, R.string.brink_settings_category_privacy_summary, BrinkSymbols.PrivacyTip),
    Advanced(R.string.brink_ui_advanced_9f088d, R.string.brink_settings_category_advanced_summary, BrinkSymbols.Science),
    Help(R.string.brink_settings_category_help, R.string.brink_settings_category_help_summary, BrinkSymbols.HelpOutline),
    About(R.string.brink_ui_about_4efca0, R.string.brink_settings_category_about_summary, BrinkSymbols.Info);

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

@androidx.annotation.StringRes
internal fun brinkPlayOverNotificationsLabel(value: BrinkPlayOverNotifications): Int = when (value) {
    BrinkPlayOverNotifications.Never -> R.string.brink_ui_pause_playback_d4bbd2
    BrinkPlayOverNotifications.Duck -> R.string.brink_ui_lower_volume_221d9d
    BrinkPlayOverNotifications.Always -> R.string.brink_ui_keep_playing_at_full_volume_1f3955
}
