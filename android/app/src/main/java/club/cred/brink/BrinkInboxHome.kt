@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.graphics.shapes.Morph
import androidx.compose.ui.res.stringResource

import android.app.DownloadManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.util.lerp as lerpFloat
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private data class InboxWindow(val recent: List<Episode>, val available: List<Episode>)
private data class InboxRows(
    val counts: Map<BrinkInboxScope, Int>, val facets: Map<BrinkInboxFacet, Int>, val groups: List<InboxDayGroup>,
) {
    val size = groups.sumOf { it.episodes.size }
}

/**
 * The Inbox leaves composition while a show page is open, and its release snapshot, carousel, rows and
 * Continue listening rail all restarted from empty on return. The list then laid out with only its
 * header, so the restored scroll position was clamped to the top before the rows arrived. The last
 * results seed the next visit; each is recomputed at once and replaced when it differs. Dropped when the
 * UI is hidden or memory is low.
 */
private object BrinkInboxMemory : android.content.ComponentCallbacks2 {
    private data class RowsKey(val scope: BrinkInboxScope, val facet: BrinkInboxFacet?, val refinement: BrinkInboxRefinement,
        val grouping: BrinkInboxGrouping, val sort: BrinkInboxSort)
    @Volatile private var followed: Set<String>? = null
    @Volatile private var releases: List<Episode>? = null
    @Volatile var hero: List<Episode> = emptyList(); private set
    @Volatile var window: InboxWindow? = null; private set
    @Volatile private var rowsKey: RowsKey? = null
    @Volatile private var rows: InboxRows? = null
    @Volatile var unfinished: List<Episode>? = null; private set
    private val installed = java.util.concurrent.atomic.AtomicBoolean()

    fun install(context: android.content.Context) {
        if (installed.compareAndSet(false, true)) context.applicationContext.registerComponentCallbacks(this)
    }
    /** The last releases, less any show no longer followed. Following or unfollowing a show used to drop the
     * whole snapshot, so the carousel and every row vanished until the recent episodes were read again. */
    fun releasesNear(followed: Set<String>): List<Episode>? {
        val held = releases ?: return null
        return if (this.followed == followed) held else held.filter { it.showId in followed }
    }
    fun rowsFor(scope: BrinkInboxScope, facet: BrinkInboxFacet?, refinement: BrinkInboxRefinement,
        grouping: BrinkInboxGrouping, sort: BrinkInboxSort): InboxRows? = rows.takeIf { rowsKey == RowsKey(scope, facet, refinement, grouping, sort) }
    fun keep(followed: Set<String>, releases: List<Episode>?, hero: List<Episode>, window: InboxWindow?, scope: BrinkInboxScope,
        facet: BrinkInboxFacet?, refinement: BrinkInboxRefinement, grouping: BrinkInboxGrouping, sort: BrinkInboxSort,
        rows: InboxRows?, unfinished: List<Episode>?) {
        if (releases != null) { this.followed = followed; this.releases = releases }
        this.hero = hero
        if (window != null) this.window = window
        if (rows != null) { rowsKey = RowsKey(scope, facet, refinement, grouping, sort); this.rows = rows }
        if (unfinished != null) this.unfinished = unfinished
    }
    private fun clear() {
        followed = null; releases = null; hero = emptyList(); window = null; rowsKey = null; rows = null; unfinished = null
    }
    override fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) clear()
        BrinkPageMemory.onTrimMemory(level)
    }
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) = Unit
    @Deprecated("Deprecated in Java") override fun onLowMemory() { clear(); BrinkPageMemory.clear() }
}

@Composable
internal fun BrinkInboxHome(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit,
    show: (String) -> Unit, discover: () -> Unit, openEpisode: (String) -> Unit, snackbar: SnackbarHostState,
    playerEpisodeId: String?, openProfile: (() -> Unit)?, openSchedule: () -> Unit, openContinueListening: () -> Unit) {
    val smallLibrary = BrinkLibraryPolicy.hasFewFollowedShows(state.followed)
    val settings = state.librarySettings.inbox
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    val priorities = remember(state.showPreferences) { state.showPreferences.filterValues { it.priority }.keys }
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(60_000); value = System.currentTimeMillis() }
    }
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(context) { BrinkInboxMemory.install(context) }
    var releaseSnapshot by remember(state.followed) { mutableStateOf(BrinkInboxMemory.releasesNear(state.followed)) }
    LaunchedEffect(state.shows, state.catalogVersion, state.restoring, state.followed, today, zone) {
        try {
            val start = today.minusDays(13).atStartOfDay(zone).toInstant().toEpochMilli()
            val recent = model.recentShowPreviews(state.shows, state.followed, start, includeUndated = true)
            val previous = releaseSnapshot
            releaseSnapshot = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                BrinkInboxPolicy.reuseUnchanged(previous,
                    BrinkInboxPolicy.followedEpisodes(recent, state.followed, start) { job.ensureActive() })
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last snapshot while a new catalog version is published. */ }
    }
    val releases = releaseSnapshot.orEmpty()
    val listState = rememberLazyListState()
    var rankedHero by remember { mutableStateOf(BrinkInboxMemory.hero) }
    val heroIds = remember(rankedHero) { rankedHero.map(Episode::id) }
    val infiniteHero = heroIds.size > 1
    val heroPageCount = if (infiniteHero) heroIds.size * HERO_LOOP_CYCLES else heroIds.size
    val heroCenterBase = if (infiniteHero) (HERO_LOOP_CYCLES / 2) * heroIds.size else 0
    val carouselState = rememberPagerState(initialPage = heroCenterBase) { heroPageCount }
    suspend fun awaitHeroIdle() {
        snapshotFlow { !listState.isScrollInProgress && !carouselState.isScrollInProgress }.first { it }
    }

    // Sample listening on Inbox entry and refresh, rather than reranking as playback writes checkpoints.
    val carouselHistory = remember(model, state.loaded, state.restoring, state.lastRefreshAt) { state.history }
    val affinity by produceState<Map<String, Int>?>(null, model, state.loaded, state.restoring, state.catalogVersion,
        state.followed, settings.hiddenShows, carouselHistory, state.liked, today) {
        if (!state.loaded || state.restoring) return@produceState
        try {
            value = if (carouselHistory.isEmpty() || state.followed.isEmpty()) emptyMap() else model.readCatalog { app, check ->
                BrinkInboxPolicy.carouselAffinity(carouselHistory, state.liked, state.followed, settings.hiddenShows, now) { id ->
                    check()
                    BrinkCatalogStore.episodeShowId(app, id)
                }
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { if (value == null) value = emptyMap() }
    }

    // True once the carousel has been ranked from real releases. Until then the rail holds its place with a
    // skeleton: Continue listening used to load first and the carousel then pushed it down when ranking finished.
    var heroRanked by remember { mutableStateOf(BrinkInboxMemory.hero.isNotEmpty()) }
    LaunchedEffect(releaseSnapshot, state.followed, state.catalogVersion, state.restoring,
        state.completed, state.archived, now, settings.hiddenShows, priorities, affinity, settings.showFeaturedEpisodes) {
        if (!settings.showFeaturedEpisodes) return@LaunchedEffect
        val showAffinity = affinity ?: return@LaunchedEffect
        if (releaseSnapshot == null || state.restoring) return@LaunchedEffect
        try {
            val ranked = if (releases.isEmpty()) emptyList() else model.readCatalog { app, check ->
                BrinkInboxPolicy.carousel(releases, state.completed, now, state.archived, settings.hiddenShows, priorities,
                    affinity = showAffinity,
                    olderAlternatives = { represented ->
                        state.shows.asSequence().map(Show::id).filter {
                            it in state.followed && it != "local-files" && it !in represented && it !in settings.hiddenShows
                        }
                            .mapNotNull { showId ->
                                BrinkCatalogStore.latestEligiblePreview(app, showId, now, check) { id ->
                                    BrinkInboxPolicy.carouselEligible(id, state.completed, state.archived)
                                }
                            }
                    }, checkActive = check)
            }
            if (ranked != rankedHero) {
                awaitHeroIdle()
                rankedHero = ranked
            }
            if (releases.isNotEmpty()) heroRanked = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A new catalog snapshot restarts the ranking. */ }
    }
    val hero = if (!settings.showFeaturedEpisodes || releases.isEmpty()) emptyList() else rankedHero
    // Releases not read yet, or read but not yet ranked. An empty release window settles to no carousel.
    val heroLoading = settings.showFeaturedEpisodes && hero.isEmpty() && !heroRanked &&
        state.followed.isNotEmpty() && releaseSnapshot?.isEmpty() != true
    var centeredHeroId by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(heroIds, carouselState, playerEpisodeId) {
        if (heroIds.isEmpty()) return@LaunchedEffect
        awaitHeroIdle()
        val currentReal = if (heroIds.size > 1) Math.floorMod(carouselState.currentPage, heroIds.size) else 0
        val index = BrinkInboxPolicy.carouselSelectionIndex(heroIds, playerEpisodeId, centeredHeroId, currentReal)
            ?: return@LaunchedEffect
        // Set the anchor before scrolling. If the rail is offscreen, scrolling can wait for its first layout.
        centeredHeroId = heroIds[index]
        if (heroIds.size == 1) return@LaunchedEffect
        val targetPage = heroCenterBase + index
        if (Math.floorMod(carouselState.currentPage, heroIds.size) != index || carouselState.currentPage < heroIds.size) {
            carouselState.scrollToPage(targetPage)
        }
        snapshotFlow { Math.floorMod(carouselState.currentPage, heroIds.size) }.collect { item ->
            heroIds.getOrNull(item)?.let { centeredHeroId = it }
        }
    }
    val currentId = state.current?.id
    val unfinishedLoaded = rememberBrinkContinueListening(state, model, BrinkInboxPolicy.CONTINUE_RAIL_LIMIT,
        enabled = settings.showContinueListening, initial = BrinkInboxMemory.unfinished)
    val unfinished = unfinishedLoaded.orEmpty()
    fun updateSettings(update: (BrinkInboxSettings) -> BrinkInboxSettings) {
        model.updateLibrarySettings { it.copy(inbox = update(it.inbox)) }
    }
    var selectedScope by rememberSaveable { mutableStateOf(BrinkInboxScope.All) }
    val scope = selectedScope.takeUnless { it in settings.hiddenScopes } ?: BrinkInboxScope.All
    var facet by rememberSaveable { mutableStateOf<BrinkInboxFacet?>(null) }
    var refinement by rememberSaveable { mutableStateOf(BrinkInboxRefinement.All) }
    var customize by rememberSaveable { mutableStateOf(false) }
    var archiveRequest by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(scope) { if (scope != selectedScope) selectedScope = scope }
    val uiScope = rememberCoroutineScope()
    val haptic = LocalBrinkHaptic.current
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    // Starting from no genres rebuilt the rows without genre chips on every visit, which cleared the
    // selected genre (its chip was no longer offered) and made the chip row blink out and back.
    val genresMemory = BrinkPageMemory.key("inbox:genres")
    val genres by produceState(BrinkPageMemory.get<Map<String, BrinkInboxFacet>>(genresMemory), state.shows, state.followed, settings.contentFilters) {
        value = if (!settings.contentFilters) emptyMap() else BrinkPageMemory.remember(genresMemory, withContext(Dispatchers.Default) {
            state.shows.asSequence().filter { it.id in state.followed }.mapNotNull { show ->
                BrinkInboxFacet.forShow(show)?.let { show.id to it }
            }.toMap()
        })
    }
    val window by produceState(BrinkInboxMemory.window, releaseSnapshot, settings.windowDays, settings.hiddenShows,
        settings.hidePlayed, state.archived, state.completed, state.queue, state.resumes, currentId, today, zone) {
        val snapshot = releaseSnapshot ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val recent = BrinkInboxPolicy.window(snapshot, 14, today, zone)
            val displayed = if (settings.windowDays == 14) recent else BrinkInboxPolicy.window(recent, settings.windowDays, today, zone)
            InboxWindow(recent, BrinkInboxPolicy.available(displayed, settings, state.archived, state.completed,
                state.queueSet, state.resumes, currentId))
        }
    }
    // Filter and sort changes keep the current rows until the new ones are ready. Restarting from null
    // showed a spinner and rebuilt every card (swipe state, buttons, artwork) on each chip tap.
    val rows by produceState(BrinkInboxMemory.rowsFor(scope, facet, refinement, settings.grouping, settings.sort),
            scope, facet, refinement, settings.grouping, settings.sort,
            window, priorities, genres, settings.contentFilters,
            state.completed, state.liked, state.resumes, today, zone, locale) {
            val available = window?.available ?: return@produceState
            val genres = genres ?: if (settings.contentFilters) return@produceState else emptyMap()
            value = withContext(Dispatchers.Default) {
                // Every count is what tapping it would list: the Unplayed/Liked refinement applies to all of them,
                // and a chosen genre or length to the scope counts. They counted every release regardless.
                val refined = BrinkInboxPolicy.refine(available, refinement, null, genres,
                    state.completed, state.liked, state.resumes, settings.sort)
                val scoped = BrinkInboxPolicy.filter(refined, scope.label, priorities, today, zone, locale)
                val offered = if (settings.contentFilters) BrinkInboxPolicy.facets(scoped, genres) else emptyMap()
                val active = facet?.takeIf { it in offered }
                val counts = BrinkInboxScope.entries.associateWith { option ->
                    val matching = if (option == scope) scoped else BrinkInboxPolicy.filter(refined, option.label, priorities, today, zone, locale)
                    if (active == null) matching.size else matching.count { active.matches(it, genres) }
                }
                val filtered = if (active == null) scoped else scoped.filter { active.matches(it, genres) }
                InboxRows(counts, offered, BrinkInboxPolicy.displayGroups(filtered, settings.grouping, today, zone, locale, settings.sort))
            }
    }
    SideEffect {
        BrinkInboxMemory.keep(state.followed, releaseSnapshot, rankedHero, window, scope, facet, refinement,
            settings.grouping, settings.sort, rows, unfinishedLoaded)
    }
    LaunchedEffect(rows?.facets, facet) {
        rows?.let { if (facet !in it.facets) facet = null }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val latestWindow by rememberUpdatedState(window)
    // Seeded with the last seen set, so "new" markers don't pop in after the rows each time the Inbox is shown.
    val seenMemory = BrinkPageMemory.key("inbox:seen")
    var previouslySeen by remember { mutableStateOf(BrinkPageMemory.get<Set<String>>(seenMemory)) }
    LaunchedEffect(lifecycle, model) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val start = android.os.SystemClock.elapsedRealtime()
            previouslySeen = BrinkPageMemory.remember(seenMemory, model.loadInboxSeen())
            try { awaitCancellation() } finally {
                if (android.os.SystemClock.elapsedRealtime() - start >= 30_000) {
                    latestWindow?.let { model.recordInboxVisit(it.available, it.recent) }
                }
            }
        }
    }
    val selection = rememberBrinkEpisodeSelection("inbox:$scope:$facet:$refinement")
    // Not keyed on the followed set: following a show elsewhere cut a long Home list back to 80 rows, and the
    // saved scroll position past them was lost.
    var visibleCount by rememberSaveable(scope, facet, refinement, settings.grouping, settings.sort) { mutableIntStateOf(80) }
    val backdrop = LocalBrinkHomeBackdrop.current
    DisposableEffect(backdrop, listState) {
        backdrop?.attach(listState)
        onDispose { backdrop?.detach(listState) }
    }
    LaunchedEffect(backdrop, hero.isEmpty()) { if (hero.isEmpty()) backdrop?.selectHero(null) }
    val groups = rows?.groups.orEmpty()
    val rowCount = rows?.size ?: 0
    val visibleGroups = remember(groups, visibleCount) {
        buildList {
            var remaining = visibleCount
            for (group in groups) {
                if (remaining <= 0) break
                val count = minOf(group.episodes.size, remaining)
                add(group.copy(episodes = group.episodes.subList(0, count)))
                remaining -= count
            }
        }
    }
    val visibleIds = remember(visibleGroups) { visibleGroups.flatMap { group -> group.episodes.map { it.id } } }
    LaunchedEffect(rows, selection) {
        if (rows != null && selection.active) selection.prune(groups.asSequence().flatMap { it.episodes.asSequence() }.map { it.id }.toSet())
    }
    LaunchedEffect(rowCount, listState) {
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) to listState.layoutInfo.totalItemsCount }
            .collect { (last, total) -> if (visibleCount < rowCount && BrinkEpisodePaging.nearEnd(last, total)) visibleCount = BrinkEpisodePaging.next(visibleCount, rowCount) }
    }
    val releaseDateFormat = if (settings.grouping == BrinkInboxGrouping.Day) null else remember(locale, zone) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone)
    }
    val resources = androidx.compose.ui.platform.LocalResources.current
    fun hideShow(episode: Episode) {
        val hidden = settings.hiddenShows + episode.showId
        if (runCatching { settings.copy(hiddenShows = hidden).validated() }.isFailure) {
            model.message(R.string.brink_msg_unhide_a_show_before_hiding_another_e05ccd)
            return
        }
        updateSettings { it.copy(hiddenShows = it.hiddenShows + episode.showId) }
        uiScope.launch {
            val result = snackbar.showSnackbar(resources.getString(R.string.brink_ui_hidden_from_inbox_d9f30d, episode.showTitle),
                actionLabel = resources.getString(R.string.brink_ui_undo_39fc72), withDismissAction = true)
            if (result == SnackbarResult.ActionPerformed) {
                updateSettings { it.copy(hiddenShows = it.hiddenShows - episode.showId) }
            }
        }
    }
    if (customize) BrinkCustomizeInbox(settings, state.shows, rows?.counts.orEmpty(), ::updateSettings) { customize = false }
    archiveRequest?.let { ids ->
        BrinkAlertDialog(onDismissRequest = { archiveRequest = null },
            title = { Text(stringResource(R.string.brink_label_archive_episodes, ids.size)) },
            confirmButton = { TextButton(onClick = { archiveRequest = null; model.archiveFromInbox(ids) }) { Text(stringResource(R.string.brink_ui_archive_66f480)) } },
            dismissButton = { TextButton(onClick = { archiveRequest = null }) { Text(stringResource(R.string.brink_onboarding_cancel)) } })
    }
    val pullState = rememberPullToRefreshState()
    val feedback = LocalBrinkFeedback.current
    val expressivePull = !rememberBrinkDeviceProfile().constrained
    // One tick as the pull arms a refresh. The indicator also settles at the threshold while a refresh
    // runs; that movement is animated, not dragged, and stays silent.
    LaunchedEffect(pullState) {
        snapshotFlow { pullState.distanceFraction >= 1f && !pullState.isAnimating }.distinctUntilChanged()
            .collect { armed -> if (armed) feedback(BrinkHaptic.Reorder) }
    }
    PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = { model.refreshLibrary(reportInbox = true) },
        modifier = Modifier.fillMaxSize(), indicator = {
            Box(Modifier.align(Alignment.TopCenter).padding(top = LocalBrinkPageTopInset.current)) {
                if (expressivePull) androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.LoadingIndicator(
                    state = pullState, isRefreshing = state.refreshing, modifier = Modifier.align(Alignment.TopCenter))
                else androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                    state = pullState, isRefreshing = state.refreshing, modifier = Modifier.align(Alignment.TopCenter))
            }
        }, state = pullState) {
    val fullBleedHero = hero.isNotEmpty() || heroLoading
    val basePadding = brinkPageContentPadding()
    val listPadding = if (fullBleedHero) PaddingValues(top = 0.dp, bottom = basePadding.calculateBottomPadding()) else basePadding
    val topOverlayActions: @Composable (HazeState?) -> Unit = { heroHaze ->
        var inboxMenu by remember { mutableStateOf(false) }
        Row(
            Modifier.fillMaxWidth().padding(
                top = LocalBrinkPageTopInset.current + BrinkSpacing.space100,
                start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space100,
            ),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box {
                val actions = buildList {
                    add(BrinkIconAction(Icons.Default.MoreHoriz, stringResource(R.string.brink_ui_inbox_options_2cfaa5)) { haptic(false); inboxMenu = true })
                    if (openProfile != null) add(BrinkIconAction(BrinkSymbols.Person, brinkUiLabel("Profile")) { haptic(false); openProfile() })
                }
                BrinkIconActionGroup(actions, frosted = true, blurSource = heroHaze)
                DropdownMenu(inboxMenu, onDismissRequest = { inboxMenu = false }) {
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_label_customize_inbox)) }, leadingIcon = { Icon(Icons.Default.Tune, null) },
                        onClick = { inboxMenu = false; customize = true })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_inbox_expected_releases)) },
                        leadingIcon = { Icon(Icons.Default.Event, null) }, onClick = { inboxMenu = false; openSchedule() })
                }
            }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = listPadding) {
        if (!fullBleedHero) item(key = "home-header", contentType = "home-header") {
            var inboxMenu by remember { mutableStateOf(false) }
            val ink = if (smallLibrary || backdrop == null) MaterialTheme.colorScheme.onBackground
                else if (backdrop.darkStatusIcons) Color.Black else Color.White
            CompositionLocalProvider(LocalContentColor provides ink) {
                BrinkPageHeader(stringResource(R.string.brink_nav_inbox),
                    Modifier.padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space100),
                    onProfile = openProfile,
                    groupActions = listOf(BrinkIconAction(Icons.Default.MoreHoriz, stringResource(R.string.brink_ui_inbox_options_2cfaa5)) { haptic(false); inboxMenu = true }),
                    groupMenu = {
                        DropdownMenu(inboxMenu, onDismissRequest = { inboxMenu = false }) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_label_customize_inbox)) }, leadingIcon = { Icon(Icons.Default.Tune, null) },
                                onClick = { inboxMenu = false; customize = true })
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_inbox_expected_releases)) },
                                leadingIcon = { Icon(Icons.Default.Event, null) }, onClick = { inboxMenu = false; openSchedule() })
                        }
                    })
            }
        }
        if (hero.isNotEmpty()) item(key = "hero", contentType = "hero") {
            val heroHaze = remember { HazeState() }
            val blurEnabled = LocalBrinkBackdropBlur.current.enabled
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.fillMaxWidth().then(if (blurEnabled) Modifier.hazeSource(heroHaze) else Modifier)) {
                    InboxHeroRail(hero, state, model, listState, carouselState, openEpisode, show, play)
                }
                Box(Modifier.fillMaxWidth().align(Alignment.TopCenter)) {
                    topOverlayActions(heroHaze.takeIf { blurEnabled })
                }
            }
        } else if (heroLoading) item(key = "hero-loading", contentType = "hero") {
            Box(Modifier.fillMaxWidth()) {
                InboxHeroSkeleton()
                Box(Modifier.fillMaxWidth().align(Alignment.TopCenter)) { topOverlayActions(null) }
            }
        }
        if (unfinished.isNotEmpty()) {
            item(key = "continue-heading", contentType = "continue-heading") { BrinkContinueListeningHeading(openContinueListening, afterCarousel = hero.isNotEmpty() || heroLoading) }
            item(key = "continue-rail", contentType = "continue-rail") { BrinkContinueListeningRail(unfinished, state, model, openEpisode, show, play) }
        }
        if (state.followed.isNotEmpty()) item(key = "inbox-filters", contentType = "inbox-filters") {
            val hasShelvesAbove = hero.isNotEmpty() || heroLoading || unfinished.isNotEmpty()
            Box(Modifier.padding(top = if (hasShelvesAbove) BrinkSpacing.space400 else 0.dp, bottom = BrinkSpacing.space200)) {
                BrinkInboxFilterBar(settings, scope, refinement, facet, rows?.counts.orEmpty(), rows?.facets.orEmpty(),
                    selectScope = { selectedScope = it; facet = null },
                    refine = { refinement = it }, selectFacet = { facet = if (facet == it) null else it },
                    sort = { order -> updateSettings { it.copy(sort = order) } },
                    selectEpisodes = { selection.start() }, canSelect = rowCount > 0, customize = { customize = true })
            }
        }
        if (selection.active) item(key = "inbox-selection", contentType = "inbox-selection") {
            BrinkBulkSelectionBar(selection, state, model, visibleIds, onInboxArchive = {
                model.archiveFromInbox(it)
                selection.clear()
            })
        }
        when {
            state.followed.isEmpty() -> item(key = "no-follows", contentType = "no-follows") {
                EmptyCollection(stringResource(R.string.brink_ui_your_next_good_listen_starts_here_7c52b1),
                    stringResource(R.string.brink_ui_follow_a_podcast_to_see_its_releases_in_your_inbox_db4cec), Icons.Default.Podcasts,
                    centerInList = unfinished.isEmpty()) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_find_podcasts_6701cc), Icons.Default.Search, discover)
                }
            }
            rows == null -> item(key = "loading-releases", contentType = "loading-releases") {
                BrinkFeedSkeleton(settings.compact)
            }
            rowCount == 0 -> item(key = "empty-filter", contentType = "empty-filter") {
                val refined = facet != null || refinement != BrinkInboxRefinement.All
                val filtered = scope != BrinkInboxScope.All || refined
                when {
                    offline && !filtered -> BrinkOfflineState(stringResource(R.string.brink_empty_offline_inbox), centerInList = true)
                    state.refreshing -> BrinkFeedSkeleton(settings.compact)
                    else -> {
                        val title = when {
                            refined -> R.string.brink_empty_inbox_filters
                            scope == BrinkInboxScope.Today -> R.string.brink_empty_inbox_today
                            scope == BrinkInboxScope.Yesterday -> R.string.brink_empty_inbox_yesterday
                            scope == BrinkInboxScope.ThisWeek -> R.string.brink_empty_inbox_week
                            scope == BrinkInboxScope.Priority -> R.string.brink_empty_inbox_priority
                            else -> R.string.brink_empty_inbox_window
                        }
                        val message = when (title) {
                            R.string.brink_empty_inbox_priority -> stringResource(R.string.brink_empty_inbox_priority_support)
                            R.string.brink_empty_inbox_window -> stringResource(R.string.brink_empty_inbox_window_support)
                            else -> ""
                        }
                        EmptyCollection(stringResource(title), message, if (refined) Icons.Default.FilterList else Icons.Default.Inbox, centerInList = true) {
                            if (filtered) BrinkEmptyAction(stringResource(R.string.brink_empty_clear_filters)) {
                                selectedScope = BrinkInboxScope.All
                                refinement = BrinkInboxRefinement.All
                                facet = null
                            } else BrinkEmptyAction(stringResource(R.string.brink_ui_refresh_shows_05a228), Icons.Default.Refresh) {
                                model.refreshLibrary(reportInbox = true)
                            }
                        }
                    }
                }
            }
            else -> {
                visibleGroups.forEachIndexed { index, group ->
                    if (group.label.isNotEmpty()) item(key = "inbox-group-${group.id}", contentType = "inbox-group") {
                        val fullGroup = groups[index]
                        val olderCount = if (settings.grouping == BrinkInboxGrouping.Day && settings.sort == BrinkInboxSort.Newest)
                            groups.subList(index, groups.size).sumOf { it.episodes.size } else 0
                        BrinkInboxGroupHeading(fullGroup.label, fullGroup.episodes.size, olderCount,
                            first = index == 0, enabled = !selection.active && !state.bulkWorking,
                            archivable = fullGroup.episodes.count { it.id != currentId },
                            literal = settings.grouping == BrinkInboxGrouping.Show,
                            archiveGroup = { model.archiveFromInbox(fullGroup.episodes.map { it.id }.filter { it != currentId }) },
                            archiveOlder = { archiveRequest = groups.subList(index, groups.size).flatMap { it.episodes }.map { it.id } })
                    }
                    // Typed slots: a card scrolling out is reused for the next card, never a heading.
                    items(group.episodes, key = { "inbox-${it.id}" }, contentType = { "inbox-episode" }) { episode ->
                        Box(brinkAnimateItem()) {
                            val date = releaseDateFormat?.let { format ->
                                if (episode.publishedAt > 0) format.format(Instant.ofEpochMilli(episode.publishedAt))
                                else episode.date.takeIf { it.isNotBlank() }
                            }
                            InboxEpisodeCard(episode, state, model, { openEpisode(episode.id) }, { show(episode.showId) }, { play(episode) },
                                compact = settings.compact, releaseDate = date, isNew = previouslySeen?.let { episode.id !in it } == true,
                                selection = selection, hideShow = { hideShow(episode) }, archive = { model.archiveFromInbox(listOf(episode.id)) })
                        }
                    }
                }
                if (visibleCount < rowCount) item(key = "inbox-more", contentType = "inbox-more") {
                    TextButton(onClick = { haptic(false); visibleCount = BrinkEpisodePaging.next(visibleCount, rowCount) }, modifier = Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) {
                        Text(stringResource(R.string.brink_label_load_more_releases_of, visibleCount, rowCount))
                    }
                } else if (!smallLibrary) item(key = "inbox-end", contentType = "inbox-end") {
                    Text(stringResource(R.string.brink_ui_that_s_it_for_now_852ea0), Modifier.fillMaxWidth().padding(BrinkSpacing.space200),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    }
}

@Composable
private fun InboxHeroRail(hero: List<Episode>, state: BrinkState, model: BrinkViewModel, listState: LazyListState,
    carouselState: PagerState, openEpisode: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    val detailsHeight = rememberInboxHeroDetailsHeight()
    // Reserve the status bar + top action row above the artwork so the cover is never covered.
    val topExtension = LocalBrinkPageTopInset.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val heroWidth = maxWidth.coerceAtLeast(1.dp)
        if (hero.size == 1) {
            val episode = hero.single()
            val backdrop = LocalBrinkHomeBackdrop.current
            LaunchedEffect(backdrop, episode.id) { backdrop?.selectHero(episode.id) }
            InboxHero(episode, state, model, Modifier.fillMaxWidth(), heroWidth, topExtension, detailsHeight,
                openEpisode = { openEpisode(episode.id) }, openShow = { show(episode.showId) }, play = { play(episode) },
                pageCount = 1, activePage = 0, listState = listState)
        } else InboxHeroCarousel(hero, state, model, listState, carouselState, heroWidth, topExtension, detailsHeight, openEpisode, show, play)
    }
}

/** Edge-to-edge full-bleed hero skeleton matching the loaded slide height. */
@Composable
private fun InboxHeroSkeleton() {
    val detailsHeight = rememberInboxHeroDetailsHeight()
    val topExtension = LocalBrinkPageTopInset.current
    val shape = RoundedCornerShape(bottomStart = InboxHeroCorner, bottomEnd = InboxHeroCorner)
    BoxWithConstraints(Modifier.fillMaxWidth().brinkLoadingSemantics()) {
        Surface(Modifier.fillMaxWidth(), shape = shape, color = MaterialTheme.colorScheme.surfaceContainerLow) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(Modifier.fillMaxWidth().height(topExtension))
                BrinkSkeletonBlock(Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(0.dp), artwork = true)
                Column(Modifier.fillMaxWidth().height(detailsHeight)
                    .padding(horizontal = BrinkSpacing.space250, vertical = BrinkSpacing.space200),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    BrinkSkeletonLine(.34f, 10.dp)
                    BrinkSkeletonLine(.78f, 20.dp)
                    Spacer(Modifier.weight(1f))
                    Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                        BrinkSkeletonBlock(Modifier.width(148.dp).height(48.dp), ButtonGroupDefaults.connectedLeadingButtonShape)
                        BrinkSkeletonBlock(Modifier.size(48.dp), ButtonGroupDefaults.connectedTrailingButtonShape)
                    }
                }
            }
        }
    }
}

private val InboxHeroCorner = 28.dp
private const val HERO_LOOP_CYCLES = 400

@Composable
private fun rememberInboxHeroDetailsHeight(): Dp {
    val typography = MaterialTheme.typography
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(typography, density, measurer) {
        fun textHeight(style: TextStyle, lines: Int): Int =
            measurer.measure(List(lines) { "Ag" }.joinToString("\n"), style = style, maxLines = lines).size.height

        val show = typography.labelLarge
        val title = typography.titleLargeEmphasized
        with(density) {
            val showHeight = textHeight(show, 1)
            val titleHeight = textHeight(title, 2)
            val buttonRow = 48.dp.roundToPx()
            val gaps = BrinkSpacing.space25.roundToPx() + BrinkSpacing.space150.roundToPx() + BrinkSpacing.space150.roundToPx() + BrinkSpacing.space200.roundToPx()
            (showHeight + titleHeight + buttonRow + gaps).toDp()
        }
    }
}

@Composable
private fun InboxHeroCarousel(hero: List<Episode>, state: BrinkState, model: BrinkViewModel, listState: LazyListState,
    carouselState: PagerState, heroWidth: Dp, topExtension: Dp, detailsHeight: Dp, openEpisode: (String) -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit) {
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    if (decorative) {
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val episodeArtwork = LocalBrinkEpisodeArtwork.current
        LaunchedEffect(hero, state.shows, episodeArtwork, carouselState, listState) {
            snapshotFlow {
                carouselState.currentPage.takeUnless { listState.isScrollInProgress || carouselState.isScrollInProgress }
            }.collectLatest { page ->
                if (page == null || hero.isEmpty()) return@collectLatest
                delay(600)
                val index = Math.floorMod(page, hero.size)
                val neighbors = listOfNotNull(
                    hero.getOrNull((index + 1) % hero.size),
                    hero.getOrNull(Math.floorMod(index - 1, hero.size)),
                ).distinctBy(Episode::id)
                warmBrinkCarouselSwatches(context, neighbors.map { episode ->
                    val showUrl = state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty()
                    BrinkCarouselArtwork(episode.artwork, episodeArtwork(episode, BrinkArtworkSurface.Home).ifBlank { showUrl }, showUrl)
                })
            }
        }
    }
    val backdrop = LocalBrinkHomeBackdrop.current
    val feedback = LocalBrinkFeedback.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(carouselState, hero) {
        var centred = carouselState.currentPage
        snapshotFlow { carouselState.currentPage }.distinctUntilChanged().collect { index ->
            if (index != centred && carouselState.isScrollInProgress) feedback(BrinkHaptic.Selection)
            centred = index
        }
    }
    LaunchedEffect(backdrop, carouselState, hero) {
        if (backdrop == null || hero.isEmpty()) return@LaunchedEffect
        snapshotFlow { carouselState.currentPage.takeUnless { carouselState.isScrollInProgress } }.collect { page ->
            page?.let { hero.getOrNull(Math.floorMod(it, hero.size)) }?.let { backdrop.selectHero(it.id) }
        }
    }
    val shape = RoundedCornerShape(bottomStart = InboxHeroCorner, bottomEnd = InboxHeroCorner)
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalPager(
            state = carouselState,
            pageSize = PageSize.Fill,
            pageSpacing = BrinkSpacing.space100,
            contentPadding = PaddingValues(0.dp),
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxWidth(),
        ) { page ->
            val realIndex = Math.floorMod(page, hero.size)
            val episode = hero[realIndex]
            key(episode.id, page) {
                val offset = { ((carouselState.currentPage - page) + carouselState.currentPageOffsetFraction).coerceIn(-1f, 1f) }
                val focus = { 1f - kotlin.math.abs(offset()) }
                val carouselEffect = Modifier.graphicsLayer {
                    if (!decorative) return@graphicsLayer
                    val absOffset = kotlin.math.abs(offset())
                    val scale = lerpFloat(1f, 0.96f, absOffset)
                    scaleX = scale
                    scaleY = scale
                    this.shape = shape
                    clip = true
                }
                InboxHero(episode, state, model, Modifier.fillMaxWidth().then(carouselEffect), heroWidth, topExtension, detailsHeight,
                    openEpisode = { openEpisode(episode.id) }, openShow = { show(episode.showId) }, play = { play(episode) },
                    front = carouselState.currentPage == page, expansion = focus, pageOffset = offset,
                    bringToFront = { scope.launch { carouselState.animateScrollToPage(page) } },
                    pageCount = hero.size, activePage = Math.floorMod(carouselState.currentPage, hero.size), listState = listState)
            }
        }
        if (hero.size > 1) {
            val motion = MaterialTheme.motionScheme
            val dotColors = MaterialTheme.colorScheme
            val activeDot = Math.floorMod(carouselState.currentPage, hero.size)
            val activeEpisode = hero[activeDot]
            val activeShowUrl = remember(state.shows, activeEpisode.showId) {
                state.shows.firstOrNull { it.id == activeEpisode.showId }?.artworkUrl.orEmpty()
            }
            val activeUrl = activeEpisode.artworkUrl.ifBlank { activeShowUrl }
            val activeFallbackUrl = activeShowUrl.takeUnless { it == activeUrl }.orEmpty()
            val activeEdgeTheme = rememberEdgeArtworkTheme(activeEpisode.artwork, activeUrl, activeFallbackUrl, holdKey = activeEpisode.id)
            val activeTint = rememberEpisodePlayTint(activeEpisode.artwork, activeUrl, dotColors.background) ?: activeEdgeTheme.playColor
            val indicatorShapes = remember { BrinkShapes.HeroIndicators }
            Row(
                Modifier.padding(top = BrinkSpacing.space150).height(18.dp),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                repeat(hero.size) { dot ->
                    val selected = dot == activeDot
                    val targetPolygon = indicatorShapes[dot % indicatorShapes.size]
                    val dotScale by animateFloatAsState(if (selected) 1f else 0.5f, motion.fastSpatialSpec(), label = "Hero dot scale")
                    val morphProgress by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec(), label = "Hero dot morph")
                    val fill by animateColorAsState(
                        if (selected) activeTint else dotColors.onSurfaceVariant.copy(alpha = .38f),
                        motion.fastEffectsSpec(), label = "Hero dot color",
                    )
                    // Fixed 14.dp slot + graphicsLayer scale so spring animations never shift layout height or width.
                    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                        if (decorative) {
                            val morph = remember(targetPolygon) { Morph(MaterialShapes.Circle, targetPolygon) }
                            Box(
                                Modifier.size(14.dp).graphicsLayer {
                                    scaleX = dotScale
                                    scaleY = dotScale
                                    this.shape = BrinkMorphShape(morph, morphProgress)
                                    clip = true
                                }.background(fill),
                            )
                        } else {
                            Box(
                                Modifier.size(if (selected) 14.dp else 7.dp)
                                    .clip(if (selected) targetPolygon.toShape() else CircleShape)
                                    .background(fill),
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * A side card is a target, not a set of controls: a tap brings it to the centre instead of pressing
 * whichever half-revealed button sits under the finger. Only the down and a tap's up are consumed, so
 * the carousel still scrolls from any card. Accessibility actions are unaffected.
 */
private fun Modifier.heroSideCardTap(active: Boolean, onTap: () -> Unit): Modifier =
    if (!active) this else pointerInput(onTap) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial).consume()
            val up = waitForUpOrCancellation(PointerEventPass.Initial) ?: return@awaitEachGesture
            up.consume()
            onTap()
        }
    }

internal object BrinkHeroReveal {
    /** Side-peek cards stay cleanly artwork-only at rest; text fades in once the card expands toward the centre. */
    fun alpha(expansion: Float): Float = ((expansion - .35f) / .45f).coerceIn(0f, 1f)
}

@Composable
private fun InboxHero(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier, heroWidth: Dp, topExtension: Dp, detailsHeight: Dp,
    openEpisode: () -> Unit, openShow: () -> Unit, play: () -> Unit,
    front: Boolean = true, expansion: () -> Float = { 1f }, pageOffset: () -> Float = { 0f },
    bringToFront: () -> Unit = {},
    pageCount: Int = 1, activePage: Int = 0, listState: LazyListState? = null) {
    val showArtworkUrl = remember(state.shows, episode.showId) {
        state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty()
    }
    val url = episode.artworkUrl.ifBlank { showArtworkUrl }
    val fallbackUrl = showArtworkUrl.takeUnless { it == url }.orEmpty()
    // Follow the episode page's exact edge-sampled colour theme: top extension uses top edge, card surface uses bottom edge.
    val edgeTheme = rememberEdgeArtworkTheme(episode.artwork, url, fallbackUrl, holdKey = episode.id)
    val palette = edgeTheme.colors
    val topColor = edgeTheme.top
    val pageColor = palette.background
    val decodeSizePx = if (rememberBrinkDeviceProfile().constrained) {
        with(LocalDensity.current) { heroWidth.roundToPx().coerceIn(1, 640) }
    } else null
    val backdrop = LocalBrinkHomeBackdrop.current
    if (backdrop != null) SideEffect {
        val sampled = cachedBrinkArtworkSwatch(episode.artwork, url)
        backdrop.publishHeroColor(episode.id, sampled?.let(BrinkArtworkTones::carouselBackground) ?: pageColor, ownCover = sampled != null)
    }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val latestBringToFront by rememberUpdatedState(bringToFront)
    val tapToFront = remember { { latestBringToFront() } }
    val openShowLabel = stringResource(R.string.brink_ui_open_416b51, episode.showTitle)
    val shape = RoundedCornerShape(bottomStart = InboxHeroCorner, bottomEnd = InboxHeroCorner)
    var menu by remember(episode.id) { mutableStateOf(false) }
    val active = state.current?.id == episode.id && state.playing
    val queued = episode.id in state.queueSet
    val status = state.downloads[episode.id]?.status
    val canDownload = status == null || status == DownloadManager.STATUS_FAILED
    val local = status == DownloadManager.STATUS_SUCCESSFUL
    val remaining = BrinkQueueListeningTime.remaining(
        BrinkQueueDuration(episode.id, episode.showId, BrinkQueueListeningTime.duration(episode.durationSeconds)),
        state.resumes, state.completed, state.playbackSettings.speed, state.showPreferences,
        state.playbackSettings.adjustRemainingTime,
    )
    val playLabel = when {
        active -> brinkUiLabel("Pause")
        remaining != null && remaining > 0 -> stringResource(R.string.brink_queue_play_time, brinkDuration(remaining))
        else -> brinkUiLabel("Play")
    }
    val lightInk = BrinkArtworkTones.ink(pageColor) == Color.White
    val primaryInk = if (lightInk) Color.White else Color.Black.copy(alpha = .88f)
    val secondaryInk = primaryInk.copy(alpha = .80f)
    val playFill = edgeTheme.playColor
    val playInk = BrinkArtworkTones.ink(playFill)
    val overflowFill = primaryInk.copy(alpha = .14f)
    val edgeFade = remember(pageColor) {
        Brush.verticalGradient(
            0f to Color.Transparent,
            .95f to pageColor.copy(alpha = 0f), .975f to pageColor.copy(alpha = .35f), 1f to pageColor,
        )
    }
    val actionHeight = 48.dp
    val sources = remember { List(2) { MutableInteractionSource() } }
    val playPressed by sources[0].collectIsPressedAsState()
    val playShape = rememberBrinkConnectedPlayPauseShape(active, playPressed, actionHeight)
    val playAction = { feedback(BrinkHaptic.Press); if (active) model.togglePlayback() else play() }
    MaterialTheme(colorScheme = palette) {
        Surface(
            modifier = modifier.fillMaxWidth()
                .semantics {
                    customActions = listOf(CustomAccessibilityAction(openShowLabel) { openShow(); true })
                }
                .heroSideCardTap(!front, tapToFront)
                .combinedClickable(
                    role = Role.Button,
                    onClick = { haptic(false); openEpisode() },
                    onLongClick = { if (front) { haptic(true); menu = true } },
                ),
            shape = shape,
            color = pageColor,
        ) {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                // Top extension matches the artwork's sampled top edge, keeping the full square cover below the top bar.
                Spacer(Modifier.fillMaxWidth().height(topExtension).background(topColor))
                val decorative = rememberBrinkDeviceProfile().decorativeEffects
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(androidx.compose.ui.graphics.RectangleShape)) {
                    Cover(episode.artwork, artworkUrl = url, fallbackArtworkUrl = fallbackUrl, size = heroWidth,
                        modifier = Modifier.fillMaxSize().graphicsLayer {
                            if (!decorative) return@graphicsLayer
                            // Keep 100% of the square artwork uncropped at rest (no static zoom cropping the top),
                            // and scale only as needed while swiping horizontally or scrolling vertically so parallax
                            // never reveals empty edges.
                            val offset = pageOffset()
                            val absOffset = kotlin.math.abs(offset)
                            val scrollY = when {
                                listState == null -> 0f
                                listState.firstVisibleItemIndex == 0 -> listState.firstVisibleItemScrollOffset.toFloat()
                                else -> size.height
                            }
                            val topPx = topExtension.toPx()
                            val shiftX = offset * size.width * 0.08f
                            val shiftY = ((scrollY - topPx).coerceAtLeast(0f) * 0.42f).coerceAtMost(size.height * 0.35f)
                            val scaleForX = if (size.width > 0f) (kotlin.math.abs(shiftX) * 2f) / size.width else 0f
                            scaleX = 1f + scaleForX
                            scaleY = 1f + scaleForX
                            translationX = shiftX
                            translationY = shiftY
                            if (android.os.Build.VERSION.SDK_INT >= 31) {
                                // Soft normal isotropic blur while swiping horizontally or scrolling vertically, razor sharp at rest.
                                val swipeMotion = (1f - kotlin.math.abs(absOffset * 2f - 1f)).coerceIn(0f, 1f)
                                val scrollMotion = if (size.height > 0f) (scrollY / (size.height * 0.55f)).coerceIn(0f, 1f) else 0f
                                val blurPx = maxOf(swipeMotion * 6f * density, scrollMotion * 10f * density)
                                renderEffect = if (blurPx > 0.5f) {
                                    android.graphics.RenderEffect.createBlurEffect(
                                        blurPx, blurPx, android.graphics.Shader.TileMode.CLAMP,
                                    ).asComposeRenderEffect()
                                } else null
                            }
                        },
                        cornerRadius = 0.dp, contentScale = ContentScale.Crop,
                        decodeSizePx = decodeSizePx, imageAlignment = Alignment.Center, sampleColorsFromImage = true)
                    Spacer(Modifier.matchParentSize().background(edgeFade))
                }
                Column(Modifier.fillMaxWidth().height(detailsHeight)
                    .graphicsLayer { alpha = if (front) 1f else BrinkHeroReveal.alpha(expansion()) }
                    .padding(start = BrinkSpacing.space250, end = BrinkSpacing.space250,
                        top = BrinkSpacing.space150, bottom = BrinkSpacing.space200),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    Column(Modifier.fillMaxWidth().weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25, Alignment.CenterVertically)) {
                        Text(episode.showTitle,
                            Modifier.clickable(role = Role.Button) { haptic(false); openShow() },
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = secondaryInk,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        Text(episode.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                            maxLines = 2, overflow = TextOverflow.Ellipsis, color = primaryInk,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                    }
                    ButtonGroup(
                        modifier = Modifier.widthIn(max = 260.dp),
                        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        customItem(buttonGroupContent = {
                            Button(
                                onClick = playAction,
                                enabled = state.connected,
                                shape = playShape,
                                interactionSource = sources[0],
                                colors = ButtonDefaults.buttonColors(containerColor = playFill, contentColor = playInk),
                                contentPadding = PaddingValues(horizontal = BrinkSpacing.space250),
                                modifier = Modifier.weight(1f).height(actionHeight).animateWidth(sources[0], 4.dp),
                            ) {
                                BrinkPlaybackGlyph(active)
                                Spacer(Modifier.width(BrinkSpacing.space100))
                                Text(playLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }, menuContent = { overflow -> DropdownMenuItem(text = { Text(playLabel) }, enabled = state.connected,
                            onClick = { overflow.dismiss(); playAction() }) })
                        customItem(buttonGroupContent = {
                            Box(Modifier.size(actionHeight).animateWidth(sources[1], 4.dp)) {
                                FilledTonalIconButton(
                                    onClick = { feedback(BrinkHaptic.Press); menu = true },
                                    interactionSource = sources[1],
                                    modifier = Modifier.fillMaxSize(),
                                    colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = overflowFill, contentColor = primaryInk),
                                    shapes = IconButtonDefaults.shapes(
                                        shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape,
                                    ),
                                ) {
                                    Icon(Icons.Default.MoreHoriz, stringResource(R.string.brink_ui_options_for_b3ccb2, episode.title))
                                }
                                DropdownMenu(menu, onDismissRequest = { menu = false }) {
                                    DropdownMenuItem(
                                        text = { Text(if (queued) stringResource(R.string.brink_ui_remove_from_up_next_357fcf)
                                            else stringResource(R.string.brink_ui_add_to_queue_34b25c)) },
                                        enabled = state.connected,
                                        leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) },
                                        onClick = { menu = false; if (queued) model.removeQueued(episode.id) else model.enqueue(episode) },
                                    )
                                    if (episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode)) {
                                        DropdownMenuItem(
                                            text = { Text(when {
                                                local -> stringResource(R.string.brink_ui_remove_download_147742)
                                                canDownload -> stringResource(R.string.brink_ui_download_d6eafe)
                                                else -> stringResource(R.string.brink_ui_cancel_download_67bb11)
                                            }) },
                                            leadingIcon = { Icon(Icons.Default.Download, null) },
                                            onClick = { menu = false; if (canDownload) model.download(episode) else model.removeDownload(episode.id) },
                                        )
                                    }
                                    DropdownMenuItem(
                                        text = { Text(openShowLabel) },
                                        leadingIcon = { Icon(Icons.Default.Podcasts, null) },
                                        onClick = { menu = false; openShow() },
                                    )
                                }
                            }
                        }, menuContent = { overflow -> DropdownMenuItem(text = { Text(openShowLabel) },
                            onClick = { overflow.dismiss(); openShow() }) })
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxEpisodeCard(episode: Episode, state: BrinkState, model: BrinkViewModel, open: () -> Unit, show: () -> Unit, play: () -> Unit,
    compact: Boolean, releaseDate: String?, isNew: Boolean, selection: BrinkEpisodeSelection, hideShow: () -> Unit, archive: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val artworkColors = rememberInboxButtonColors(episode.artwork, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home))
    val actionColors = remember(artworkColors) { brinkSoftPastelColors(artworkColors) }
    var menu by remember { mutableStateOf(false) }
    val selecting = selection.active
    val canArchive = !state.bulkWorking && episode.id != state.current?.id && !selecting
    val played = episode.id in state.completed
    // Swipe right queues (full swipe plays next); swipe left tidies (full swipe archives).
    // The Inbox keeps the playing episode's card; queueing it behind itself did nothing.
    val current = episode.id == state.current?.id
    val queueActions = if (current) emptyList() else listOf(
        BrinkSwipeAction("Play next", Icons.Default.PlaylistPlay) { model.enqueue(episode, next = true) },
        BrinkSwipeAction("Play last", Icons.Default.PlaylistAdd) { model.enqueue(episode, next = false) })
    val tidyActions = listOfNotNull(
        BrinkSwipeAction("Archive", Icons.Default.Archive, dismisses = true) { archive() }.takeIf { canArchive },
        BrinkSwipeAction(if (played) "Mark unplayed" else "Mark played",
            if (played) Icons.Default.RemoveDone else Icons.Default.DoneAll) { model.markCompleted(episode.id) })
    Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) {
    BrinkEpisodeSwipe(enabled = !selecting && !state.bulkWorking && !state.restoring && state.connected,
        episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(),
        leading = queueActions, trailing = tidyActions, shape = MaterialTheme.shapes.extraLarge) {
        BrinkFeedEpisodeCard(episode, state, surface = BrinkArtworkSurface.Home,
            compact = compact, metadata = releaseDate, isNew = isNew, artworkColors = actionColors,
            onOpen = { haptic(false); if (selecting) selection.toggle(episode.id) else open() },
            onShow = show.takeUnless { selecting }, onContextMenu = if (selecting) null else ({ menu = true }),
            trailing = {
                if (selecting) Checkbox(episode.id in selection.ids, onCheckedChange = null) else Box {
                    BrinkEpisodeMoreButton(episode.id, stringResource(R.string.brink_ui_options_for_b3ccb2, episode.title),
                        Icons.Default.MoreVert, actionColors.primaryContainer, actionColors.onPrimaryContainer,
                        onClick = { feedback(BrinkHaptic.Press); menu = true })
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (!current) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) }, onClick = { haptic(false); menu = false; model.enqueue(episode, true) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_add_to_playlist_5d0200)) }, onClick = { haptic(false); menu = false; model.requestPlaylist(episode.id) })
                        DropdownMenuItem(text = { Text(stringResource(if (episode.id in state.completed) R.string.brink_ui_mark_unplayed_03a2dc else R.string.brink_ui_mark_played_ec3643)) }, onClick = { haptic(true); menu = false; model.markCompleted(episode.id) })
                        DropdownMenuItem(text = { Text(stringResource(if (episode.id in state.liked) R.string.brink_ui_unlike_e4fc40 else R.string.brink_ui_like_c7e02c)) }, onClick = { haptic(true); menu = false; model.like(episode.id) })
                        if (compact && BrinkPublisherVideo.canDownload(episode)) {
                            val download = state.downloads[episode.id]
                            val needsDownload = download == null || download.status == DownloadManager.STATUS_FAILED
                            val downloaded = download?.status == DownloadManager.STATUS_SUCCESSFUL
                            DropdownMenuItem(text = { Text(when {
                                downloaded -> stringResource(R.string.brink_ui_remove_download_147742)
                                needsDownload -> stringResource(R.string.brink_ui_download_d6eafe)
                                else -> stringResource(R.string.brink_ui_cancel_download_67bb11)
                            }) }, leadingIcon = if (downloaded) ({ Icon(Icons.Default.Check, null) }) else null,
                                enabled = episode.audio.startsWith("https://"), onClick = {
                                    menu = false
                                    if (needsDownload) model.download(episode) else model.removeDownload(episode.id)
                                })
                        }
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) }, onClick = { haptic(false); menu = false; show() })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_label_hide_show_from_inbox)) }, onClick = { menu = false; hideShow() },
                            enabled = !state.restoring)
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_archive_66f480)) }, onClick = { menu = false; archive() }, enabled = canArchive)
                    }
                }
            },
        ) {
            // The caption sits on the card, which keeps the app's dark surface in dark theme; only the buttons take
            // the light pastel action scheme. Its dark muted ink made "Played" near-black on the dark card.
            val captionColor = MaterialTheme.colorScheme.onSurfaceVariant
            if (!selecting) MaterialTheme(colorScheme = actionColors) {
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    BrinkEpisodeButtons(episode, state, model, play, showQueue = !compact,
                        height = if (compact) 48.dp else 56.dp, showDownload = !compact)
                    if (episode.id in state.completed) Text(stringResource(R.string.brink_ui_played_900b1e),
                        style = MaterialTheme.typography.labelSmall, color = captionColor)
                }
            }
        }
    }
    }
}

/** Google-style soft pastels for feed cards: a near-white tinted surface (about tone 95) with
 * lighter tonal controls (about tone 90). The saturated accent stays on play and progress. */
internal fun brinkSoftPastelColors(colors: ColorScheme): ColorScheme {
    val surface = lerp(colors.background, Color.White, .62f)
    val control = BrinkArtworkTones.separated(lerp(colors.primaryContainer, Color.White, .45f), surface, colors.primary)
    val ink = BrinkArtworkTones.ink(surface)
    val controlInk = BrinkArtworkTones.ink(control)
    return colors.copy(background = surface, surface = surface, onBackground = ink, onSurface = ink,
        onSurfaceVariant = ink.copy(alpha = .72f),
        primaryContainer = control, onPrimaryContainer = controlInk,
        secondaryContainer = control, onSecondaryContainer = controlInk,
        tertiaryContainer = control, onTertiaryContainer = controlInk, surfaceVariant = control,
        surfaceDim = surface, surfaceBright = surface, surfaceContainerLowest = surface,
        surfaceContainerLow = surface, surfaceContainer = surface, surfaceContainerHigh = surface,
        surfaceContainerHighest = surface)
}

@Composable
internal fun BrinkFeedEpisodeCard(
    episode: Episode,
    state: BrinkState,
    surface: BrinkArtworkSurface,
    onOpen: () -> Unit,
    onShow: (() -> Unit)?,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    showDescription: Boolean = !compact,
    metadata: String? = null,
    isNew: Boolean = false,
    enabled: Boolean = true,
    artworkColors: ColorScheme? = null,
    pastelArtwork: Boolean = false,
    onContextMenu: (() -> Unit)? = null,
    trailing: @Composable () -> Unit,
    footer: @Composable () -> Unit,
) {
    val showArtwork = if (pastelArtwork) remember(state.shows, episode.showId) {
        state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty()
    } else ""
    val url = brinkEpisodeArtwork(episode, surface).ifBlank { showArtwork }
    val fallback = showArtwork.takeUnless { it == url }.orEmpty()
    val palette = if (pastelArtwork) rememberArtworkCardColors(episode.artwork, url, fallback)
        else artworkColors?.takeUnless { LocalBrinkDarkTheme.current }
    BrinkFeedEpisodeCard(episode.title, episode.showTitle, episode.artwork, url, onOpen, onShow,
        modifier, episode.description, compact, showDescription, metadata, isNew, enabled, palette,
        fallbackArtworkUrl = fallback, onContextMenu = onContextMenu, trailing = trailing,
        progress = { EpisodeListeningProgress(episode, state) }, footer = footer)
}

/** Common presentation for episode cards, with the destination supplying its actions and status. */
@Composable
internal fun BrinkFeedEpisodeCard(
    title: String,
    showTitle: String,
    artwork: Int,
    artworkUrl: String,
    onOpen: () -> Unit,
    onShow: (() -> Unit)?,
    modifier: Modifier = Modifier,
    description: String = "",
    compact: Boolean = false,
    showDescription: Boolean = !compact,
    metadata: String? = null,
    isNew: Boolean = false,
    enabled: Boolean = true,
    palette: ColorScheme? = null,
    fallbackArtworkUrl: String = "",
    onLongPress: (() -> Unit)? = null,
    onContextMenu: (() -> Unit)? = onLongPress,
    holdArtwork: Boolean = false,
    trailing: @Composable () -> Unit = {},
    progress: @Composable () -> Unit = {},
    footer: @Composable () -> Unit = {},
) {
    val feedback = LocalBrinkFeedback.current
    val outer = MaterialTheme.colorScheme
    val device = rememberBrinkDeviceProfile()
    val coverSize = if (compact) 48.dp else 64.dp
    val decodeSize = if (holdArtwork || device.constrained) with(LocalDensity.current) {
        coverSize.roundToPx().coerceIn(1, 224)
    } else null
    val tinted = palette
    val target = tinted?.background ?: outer.surfaceContainerLow
    val container = if (device.decorativeEffects) {
        animateColorAsState(target, MaterialTheme.motionScheme.fastEffectsSpec(), label = "Feed card tint").value
    } else target
    val shape = MaterialTheme.shapes.extraLarge
    Card(shape = shape,
        modifier = modifier.fillMaxWidth().clip(shape)
            .brinkContextClick(enabled, onContextMenu)
            .combinedClickable(enabled = enabled, role = Role.Button, onClick = onOpen, onLongClick = onLongPress),
        colors = CardDefaults.cardColors(containerColor = container,
            contentColor = tinted?.onBackground ?: contentColorFor(outer.surfaceContainerLow))) {
      MaterialTheme(colorScheme = tinted ?: outer) {
        val largeType = LocalDensity.current.fontScale >= 1.4f
        Column(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = if (compact) BrinkSpacing.space100 else BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(if (compact) BrinkSpacing.space100 else BrinkSpacing.space200)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                val openShow = onShow.takeIf { enabled }
                Cover(artwork, size = coverSize, cornerRadius = if (compact) 12.dp else 20.dp,
                    artworkUrl = artworkUrl, fallbackArtworkUrl = fallbackArtworkUrl, onClick = openShow,
                    holdPreviousArtwork = holdArtwork, decodeSizePx = decodeSize, sampleColorsFromImage = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    val showLink = if (openShow == null) Modifier else Modifier.clickable { feedback(BrinkHaptic.Press); openShow() }
                    Text(showTitle, showLink, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(title, style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = if (largeType) 3 else 2, overflow = TextOverflow.Ellipsis)
                    if (metadata != null) Text(metadata, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (isNew) Text(stringResource(R.string.brink_label_new), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                }
                // Menus and the trailing control keep the app's own scheme.
                MaterialTheme(colorScheme = outer) { trailing() }
            }
            if (showDescription && description.isNotBlank()) Text(description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (compact) 2 else 3, overflow = TextOverflow.Ellipsis)
            progress()
            footer()
        }
      }
    }
}

