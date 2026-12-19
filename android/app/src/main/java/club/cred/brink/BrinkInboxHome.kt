@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.shape.CircleShape
import androidx.graphics.shapes.Morph
import androidx.compose.ui.res.stringResource

import android.app.DownloadManager
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.carousel.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val INBOX_STALE_AFTER_MS = 6 * 60 * 60 * 1000L

private data class InboxWindow(val recent: List<Episode>, val available: List<Episode>,
    /** Queued rows Auto-add placed; they stay in the Inbox, labelled, until played. */
    val autoQueued: Set<String> = emptySet())
private data class InboxRows(
    val key: InboxRowsKey,
    val counts: Map<BrinkInboxScope, Int>, val facets: Map<BrinkInboxFacet, Int>, val groups: List<InboxDayGroup>,
    val archiveIdsByGroup: List<List<String>>,
    val overflowByAnchor: Map<String, BrinkInboxDailyOverflow>,
) {
    val size = groups.sumOf { it.episodes.size }
    val archiveCountsThroughOlder = archiveIdsByGroup.asReversed()
        .runningFold(0) { total, ids -> total + ids.size }.drop(1).asReversed()
}

private data class InboxRowsKey(
    val scope: BrinkInboxScope, val facet: BrinkInboxFacet?, val refinement: BrinkInboxRefinement,
    val grouping: BrinkInboxGrouping, val sort: BrinkInboxSort, val dailyLimit: BrinkInboxDailyLimit,
    val overrides: Map<String, BrinkInboxDailyLimit>, val expanded: Set<BrinkInboxReleaseDay>,
    val query: String = "",
)

/**
 * The Inbox leaves composition while a show page is open, and its release snapshot, carousel, rows and
 * Continue listening rail all restarted from empty on return. The list then laid out with only its
 * header, so the restored scroll position was clamped to the top before the rows arrived. The last
 * results seed the next visit; each is recomputed at once and replaced when it differs. Dropped when the
 * UI is hidden or memory is low.
 */
private object BrinkInboxMemory : android.content.ComponentCallbacks2 {
    @Volatile private var followed: Set<String>? = null
    @Volatile private var releases: List<Episode>? = null
    @Volatile var hero: List<Episode> = emptyList(); private set
    @Volatile var window: InboxWindow? = null; private set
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
    fun rowsFor(key: InboxRowsKey): InboxRows? = rows?.takeIf { it.key == key }
    fun keep(followed: Set<String>, releases: List<Episode>?, hero: List<Episode>, window: InboxWindow?,
        rows: InboxRows?, unfinished: List<Episode>?) {
        if (releases != null) { this.followed = followed; this.releases = releases }
        this.hero = hero
        if (window != null) this.window = window
        if (rows != null) this.rows = rows
        if (unfinished != null) this.unfinished = unfinished
    }
    private fun clear() {
        followed = null; releases = null; hero = emptyList(); window = null; rows = null; unfinished = null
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
    playerEpisodeId: String?, openProfile: (() -> Unit)?, releaseSchedule: BrinkExpectedReleaseState,
    openSchedule: () -> Unit, openContinueListening: () -> Unit,
    interests: Set<String>, openGenre: (Int) -> Unit) {
    val smallLibrary = BrinkLibraryPolicy.hasFewFollowedShows(state.followed)
    val settings = state.librarySettings.inbox
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    val priorities = remember(state.showPreferences) { state.showPreferences.filterValues { it.priority }.keys }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(System.currentTimeMillis(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) { value = System.currentTimeMillis(); delay(60_000) }
        }
    }
    val checkReleases = !offline && state.followed.isNotEmpty() && BrinkHomeReleaseChecks.enabled(state)
    LaunchedEffect(lifecycle, model, checkReleases) {
        if (checkReleases) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                model.checkHomeReleases()
                delay(60_000)
            }
        }
    }
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(context) { BrinkInboxMemory.install(context) }
    var releaseSnapshot by remember(state.followed) { mutableStateOf(BrinkInboxMemory.releasesNear(state.followed)) }
    LaunchedEffect(state.shows, state.catalogVersion, state.restoring, state.followed, today, zone) {
        if (state.restoring) return@LaunchedEffect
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
    val pendingRelease = releaseSchedule.schedule?.nextPendingToday(releaseSchedule.now)
    var nextRelease by remember { mutableStateOf(pendingRelease) }
    LaunchedEffect(pendingRelease) {
        snapshotFlow { !listState.isScrollInProgress }.first { it }
        nextRelease = pendingRelease
    }
    var centeredHeroId by rememberSaveable { mutableStateOf<String?>(null) }
    var rankedHero by remember { mutableStateOf(BrinkInboxMemory.hero) }
    val heroIds = remember(rankedHero) { rankedHero.map(Episode::id) }
    val infiniteHero = heroIds.size > 1
    val heroPageCount = if (infiniteHero) heroIds.size * HERO_LOOP_CYCLES else heroIds.size
    val carouselState = rememberCarouselState { heroPageCount }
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
    val carouselSource = settings.carouselSource
    val carouselQueue = if (carouselSource == BrinkCarouselSource.UpNext) state.queue else emptyList()
    LaunchedEffect(releaseSnapshot, state.followed, state.catalogVersion, state.restoring,
        state.completed, state.archived, now, settings.hiddenShows, priorities, affinity, settings.carouselVisible,
        carouselSource, settings.carouselLimit, carouselQueue, state.current?.id) {
        if (!settings.carouselVisible) return@LaunchedEffect
        val showAffinity = affinity ?: return@LaunchedEffect
        if (releaseSnapshot == null || state.restoring) return@LaunchedEffect
        val limit = settings.carouselLimit
        // A publisher update can arrive between minute ticks.
        val rankingTime = System.currentTimeMillis()
        try {
            val ranked = if (carouselSource == BrinkCarouselSource.UpNext) {
                // The queue as built: the playing episode first, then Up Next in play order.
                val ids = (listOfNotNull(state.current?.id) + carouselQueue).distinct().take(limit)
                val previews = model.readEpisodePreviews(ids).associateBy(Episode::id)
                ids.mapNotNull(previews::get)
            } else if (carouselSource == BrinkCarouselSource.Starred) {
                // New releases from shows past the listening threshold, plus priority shows, newest first.
                val starred = showAffinity.keys + priorities
                val cutoff = rankingTime - BrinkInboxPolicy.NEW_RELEASE_WINDOW_MS
                releases.asSequence().filter { it.showId in starred && it.showId !in settings.hiddenShows &&
                    it.publishedAt in cutoff..rankingTime && BrinkInboxPolicy.carouselEligible(it.id, state.completed, state.archived) }
                    .take(limit).toList()
            } else if (state.followed.isEmpty()) emptyList() else model.readCatalog { app, check ->
                BrinkInboxPolicy.carousel(releases, state.completed, rankingTime, state.archived, settings.hiddenShows, priorities,
                    affinity = showAffinity, limit = limit,
                    olderAlternatives = { represented ->
                        state.shows.asSequence().map(Show::id).filter {
                            it in state.followed && it != "local-files" && it !in represented && it !in settings.hiddenShows
                        }
                            .mapNotNull { showId ->
                                BrinkCatalogStore.latestEligiblePreview(app, showId, rankingTime, check) { id ->
                                    BrinkInboxPolicy.carouselEligible(id, state.completed, state.archived)
                                }
                            }
                    }, checkActive = check).ifEmpty {
                    // Nothing new in the window: the newest unfinished episode of each followed show, so Home
                    // doesn't collapse for a listener whose shows are quiet (iPhone back-catalogue fallback).
                    state.shows.asSequence().map(Show::id).filter {
                        it in state.followed && it != "local-files" && it !in settings.hiddenShows
                    }.mapNotNull { showId ->
                        BrinkCatalogStore.latestEligiblePreview(app, showId, rankingTime, check) { id ->
                            BrinkInboxPolicy.carouselEligible(id, state.completed, state.archived)
                        }
                    }.sortedByDescending { it.publishedAt }.take(limit).toList()
                }
            }
            if (ranked != rankedHero) {
                awaitHeroIdle()
                centeredHeroId = BrinkInboxPolicy.updatedCarouselAnchor(rankedHero, ranked, centeredHeroId, carouselSource)
                rankedHero = ranked
            }
            heroRanked = true
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A new catalog snapshot restarts the ranking. */ }
    }
    val hero = if (!settings.carouselVisible) emptyList() else rankedHero
    // Releases not read yet, or read but not yet ranked.
    val heroLoading = settings.carouselVisible && hero.isEmpty() && !heroRanked && state.followed.isNotEmpty()
    // A chosen source that has nothing says so, with a move to a source that has something (never a silent switch).
    val heroEmpty = settings.carouselVisible && hero.isEmpty() && heroRanked && state.followed.isNotEmpty() &&
        carouselSource != BrinkCarouselSource.NewEpisodes
    LaunchedEffect(heroIds, carouselState, playerEpisodeId) {
        if (heroIds.isEmpty()) return@LaunchedEffect
        awaitHeroIdle()
        val currentReal = if (heroIds.size > 1) Math.floorMod(carouselState.currentItem, heroIds.size) else 0
        val index = BrinkInboxPolicy.carouselSelectionIndex(heroIds, playerEpisodeId, centeredHeroId, currentReal)
            ?: return@LaunchedEffect
        // Set the anchor before scrolling. If the rail is offscreen, scrolling can wait for its first layout.
        centeredHeroId = heroIds[index]
        if (heroIds.size == 1) return@LaunchedEffect
        if (currentReal != index) {
            carouselState.scrollToItem(index)
        }
        snapshotFlow { Math.floorMod(carouselState.currentItem, heroIds.size) }.collect { item ->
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
    // "Open Inbox here": the visit starts on the chosen pill; an empty one falls back to All once counts arrive.
    var selectedScope by rememberSaveable { mutableStateOf(settings.defaultScope) }
    var defaultScopeChecked by rememberSaveable { mutableStateOf(settings.defaultScope == BrinkInboxScope.All) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var collapsedGroups by remember(settings.grouping) { mutableStateOf(emptySet<String>()) }
    val scope = selectedScope.takeUnless { it in settings.hiddenScopes } ?: BrinkInboxScope.All
    var facet by rememberSaveable { mutableStateOf<BrinkInboxFacet?>(null) }
    var refinement by rememberSaveable { mutableStateOf(BrinkInboxRefinement.All) }
    var expandedDailyBuckets by remember(today, zone, state.restoring) { mutableStateOf(emptySet<BrinkInboxReleaseDay>()) }
    val dailyOverrides = remember(state.showPreferences) {
        buildMap { state.showPreferences.forEach { (id, preferences) ->
            preferences.inboxDailyReleaseLimit?.let { put(id, it) }
        } }
    }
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
        state.archived, state.completed, state.queue, currentId, today, zone) {
        val snapshot = releaseSnapshot ?: return@produceState
        value = withContext(Dispatchers.Default) {
            val autoAdded = if (state.queue.isEmpty()) emptySet() else BrinkAutoQueueOwnership.ids(context)
            val recent = BrinkInboxPolicy.window(snapshot, 14, today, zone)
            val displayed = if (settings.windowDays == 14) recent else BrinkInboxPolicy.window(recent, settings.windowDays, today, zone)
            InboxWindow(recent, BrinkInboxPolicy.available(displayed, settings, state.archived, state.completed,
                state.queueSet, currentId, autoAdded), autoAdded.filterTo(HashSet()) { it in state.queueSet })
        }
    }
    // Filter and sort changes keep the current rows until the new ones are ready. Restarting from null
    // showed a spinner and rebuilt every card (swipe state, buttons, artwork) on each chip tap.
    val rowsKey = InboxRowsKey(scope, facet, refinement, settings.grouping, settings.sort,
        settings.dailyReleaseLimit, dailyOverrides, expandedDailyBuckets, searchQuery.trim())
    val rows by produceState(BrinkInboxMemory.rowsFor(rowsKey), rowsKey,
            window, priorities, genres, settings.contentFilters,
            state.archived, state.completed, state.liked, state.resumes, currentId, today, zone, locale) {
            val available = window?.available ?: return@produceState
            val genres = genres ?: if (settings.contentFilters) return@produceState else emptyMap()
            value = withContext(Dispatchers.Default) {
                val task = currentCoroutineContext()
                val refined = BrinkInboxPolicy.search(BrinkInboxPolicy.refine(available, refinement, null, genres,
                    state.completed, state.liked, state.resumes, BrinkInboxSort.Newest), rowsKey.query)
                val scoped = BrinkInboxPolicy.filter(refined, scope.label, priorities, today, zone, locale)
                val offered = if (settings.contentFilters) BrinkInboxPolicy.facets(scoped, genres) else emptyMap()
                val active = facet?.takeIf { it in offered }
                // Scope counts and visible rows share one cap. Refining first keeps a matching release reachable
                // even if every newer release in its show/day bucket is filtered out.
                val matching = if (active == null) refined else refined.filter { active.matches(it, genres) }
                val capped = BrinkInboxDailyReleases.cap(matching, settings.dailyReleaseLimit, dailyOverrides,
                    expandedDailyBuckets, zone) { task.ensureActive() }
                fun rowsForScope(option: BrinkInboxScope): List<Episode> {
                    val source = if (option == BrinkInboxScope.Priority) matching else capped.episodes
                    return BrinkInboxPolicy.filter(source, option.label, priorities, today, zone, locale)
                }
                val selected = rowsForScope(scope)
                val counts = BrinkInboxScope.entries.associateWith { if (it == scope) selected.size else rowsForScope(it).size }
                val sorted = BrinkInboxPolicy.sort(selected, settings.sort)
                val orderedGroups = BrinkInboxPolicy.displayGroups(sorted, settings.grouping, today, zone, locale, settings.sort, genres)
                val layout = if (scope == BrinkInboxScope.Priority) BrinkInboxDailyReleases.Layout(orderedGroups, emptyMap())
                    else capped.layout(orderedGroups, zone) { task.ensureActive() }
                val groups = layout.groups
                val archiveIds = groups.map { group ->
                    group.episodes.mapNotNull { it.id.takeIf { id ->
                        id !in state.completed && id !in state.archived && BrinkInboxPolicy.canArchiveWithGroup(id, currentId, state.resumes)
                    } }
                }
                InboxRows(rowsKey, counts, offered, groups, archiveIds, layout.overflowByAnchor)
            }
    }
    SideEffect {
        BrinkInboxMemory.keep(state.followed, releaseSnapshot, rankedHero, window, rows, unfinishedLoaded)
    }
    LaunchedEffect(rows?.facets, facet) {
        rows?.let { if (facet !in it.facets) facet = null }
    }
    LaunchedEffect(rows?.counts) {
        val counts = rows?.counts ?: return@LaunchedEffect
        if (defaultScopeChecked) return@LaunchedEffect
        defaultScopeChecked = true
        if (selectedScope == settings.defaultScope && (counts[selectedScope] ?: 0) == 0) selectedScope = BrinkInboxScope.All
    }
    val recordVisit by rememberUpdatedState(newValue = {
        window?.takeIf { it.available.isNotEmpty() }?.let { visit ->
            val expanded = expandedDailyBuckets
            model.recordInboxVisit(visit.recent) {
                BrinkInboxDailyReleases.cap(visit.available, settings.dailyReleaseLimit, dailyOverrides,
                    expanded, zone).episodes
            }
        }
    })
    // Seeded with the last seen set, so "new" markers don't pop in after the rows each time the Inbox is shown.
    val seenMemory = BrinkPageMemory.key("inbox:seen")
    var previouslySeen by remember { mutableStateOf(BrinkPageMemory.get<Set<String>>(seenMemory)) }
    LaunchedEffect(lifecycle, model) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            val start = android.os.SystemClock.elapsedRealtime()
            previouslySeen = BrinkPageMemory.remember(seenMemory, model.loadInboxSeen())
            try { awaitCancellation() } finally {
                if (android.os.SystemClock.elapsedRealtime() - start >= 30_000) {
                    recordVisit()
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
    val displayedRows = rows
    val groups = displayedRows?.groups.orEmpty()
    val rowCount = displayedRows?.size ?: 0
    val visibleGroups = remember(groups, visibleCount, collapsedGroups) {
        buildList {
            var remaining = visibleCount
            for (group in groups) {
                if (remaining <= 0) break
                // A folded heading stays; its rows are skipped and don't use the paging budget.
                if (group.id in collapsedGroups && group.label.isNotEmpty()) { add(group.copy(episodes = emptyList())); continue }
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
    var showLimits by rememberSaveable { mutableStateOf(false) }
    val limitedShows = rememberBrinkInboxShowLimits(state).size
    if (customize) BrinkCustomizeInbox(settings, state.shows, rows?.counts.orEmpty(), ::updateSettings,
        showLimits = { showLimits = true }, limitedShows = limitedShows) { customize = false }
    if (showLimits) BrinkInboxShowLimitsHost(state, model) { showLimits = false }
    archiveRequest?.let { ids ->
        val eligible = remember(ids, state.completed, state.archived, currentId, state.resumes) {
            ids.filter { it !in state.completed && it !in state.archived && BrinkInboxPolicy.canArchiveWithGroup(it, currentId, state.resumes) }
        }
        if (eligible.isEmpty()) LaunchedEffect(ids) { archiveRequest = null }
        else BrinkAlertDialog(onDismissRequest = { archiveRequest = null },
            title = { Text(stringResource(R.string.brink_label_archive_episodes, eligible.size)) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
                archiveRequest = null
                model.archiveFromInbox(eligible, protectStarted = true)
            }) { Text(stringResource(R.string.brink_ui_archive_66f480)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { archiveRequest = null }) { Text(stringResource(R.string.brink_onboarding_cancel)) } })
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
    val listPadding = brinkPageContentPadding(additionalBottom = selection.toolbarInset())
    val homeGenres = remember(interests) { BrinkPodcastCharts.homeGenres(interests) }
    val hasShelves = hero.isNotEmpty() || heroLoading || unfinished.isNotEmpty() || homeGenres.isNotEmpty()
    val inboxHeader: @Composable () -> Unit = {
        val tint = brinkChromeControlColor(MaterialTheme.colorScheme)
        Row(Modifier.fillMaxWidth().padding(
            start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space100,
        ), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
            BrinkPageHeader(stringResource(R.string.brink_nav_inbox), Modifier.weight(1f))
            BrinkIconActionGroup(buildList {
                add(BrinkIconAction(Icons.Default.Tune, stringResource(R.string.brink_label_customize_inbox)) {
                    haptic(false); customize = true
                })
                if (openProfile != null) add(BrinkIconAction(BrinkSymbols.Person, brinkUiLabel("Profile")) {
                    haptic(false); openProfile()
                })
            }, containerColor = tint)
        }
    }
    LazyColumn(Modifier.fillMaxSize().brinkVelocityRate(), state = listState, contentPadding = listPadding) {
        item(key = "home-header", contentType = "home-header") {
            val ink = if (smallLibrary || backdrop == null) MaterialTheme.colorScheme.onBackground
                else if (backdrop.darkHeaderInk) Color.Black else Color.White
            CompositionLocalProvider(LocalContentColor provides ink) { inboxHeader() }
        }
        if (hero.isNotEmpty()) item(key = "hero", contentType = "hero") {
            InboxHeroRail(hero, state, model, listState, carouselState, openEpisode, show, play)
        } else if (heroEmpty) item(key = "hero-empty", contentType = "hero-empty") {
            BrinkCarouselSourceEmpty(carouselSource,
                Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space200)) {
                updateSettings { it.copy(carouselSource = BrinkCarouselSource.NewEpisodes) }
            }
        } else if (heroLoading) item(key = "hero-loading", contentType = "hero") {
            InboxHeroSkeleton()
        }
        if (unfinished.isNotEmpty()) {
            item(key = "continue-heading", contentType = "continue-heading") { BrinkContinueListeningHeading(openContinueListening, afterCarousel = hero.isNotEmpty() || heroLoading) }
            item(key = "continue-rail", contentType = "continue-rail") { BrinkContinueListeningRail(unfinished, state, model, openEpisode, show, play) }
        }
        if (homeGenres.isNotEmpty()) item(key = "shows-for-you", contentType = "shows-for-you") {
            BrinkShowsForYou(homeGenres, state, model, openGenre,
                afterShelf = hero.isNotEmpty() || heroLoading || unfinished.isNotEmpty())
        }
        if (state.followed.isNotEmpty()) item(key = "inbox-filters", contentType = "inbox-filters") {
            Column(Modifier.padding(top = if (hasShelves) BrinkSpacing.space500 else 0.dp, bottom = BrinkSpacing.space300)) {
                Text(
                    stringResource(R.string.brink_inbox_your_episodes),
                    Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space100)
                        .semantics { heading() },
                    style = MaterialTheme.typography.brinkEditorialChapter,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                BrinkInboxFilterBar(settings, scope, refinement, facet, rows?.counts.orEmpty(), rows?.facets.orEmpty(),
                    searchQuery = searchQuery, search = { query ->
                        if (query.isNotEmpty() && searchQuery.isEmpty()) selection.clear()
                        if (query.isNotEmpty()) collapsedGroups = emptySet()
                        searchQuery = query
                    },
                    showFirst = { option -> updateSettings { it.copy(firstScope = option.takeUnless { it == BrinkInboxScope.All }) } },
                    hideScope = { option -> updateSettings { it.withScopeVisible(option, false) } },
                    openHere = { option -> updateSettings { it.copy(defaultScope = option) } },
                    selectScope = { selectedScope = it; facet = null },
                    refine = { refinement = it }, selectFacet = { facet = if (facet == it) null else it },
                    sort = { order -> updateSettings { it.copy(sort = order) } },
                    selectEpisodes = { selection.start() }, canSelect = rowCount > 0, customize = { customize = true }, openSchedule = openSchedule)
            }
        }
        // iPhone shows this only on the unfiltered Inbox; a filter or search already explains a short list.
        val staleSince = state.releasesRefreshedAt.takeIf { at ->
            at > 0 && state.followed.isNotEmpty() && !selection.active && searchQuery.isEmpty() && scope == BrinkInboxScope.All &&
                System.currentTimeMillis() - at > INBOX_STALE_AFTER_MS
        }
        if (staleSince != null) item(key = "inbox-stale", contentType = "inbox-stale") {
            BrinkInboxStaleNotice(staleSince, state.refreshing, refresh = { model.refreshLibrary(reportInbox = true) },
                Modifier.brinkAnimateItem(this).padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space200))
        }
        if (!selection.active && settings.nextReleaseVisible) nextRelease?.let { release ->
            item(key = "next-release", contentType = "next-release") {
                BrinkNextReleaseCard(release, releaseSchedule.now, openSchedule,
                    Modifier.brinkAnimateItem(this).padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space300))
            }
        }
        when {
            state.followed.isEmpty() -> item(key = "no-follows", contentType = "no-follows") {
                EmptyCollection(stringResource(R.string.brink_ui_your_next_good_listen_starts_here_7c52b1),
                    stringResource(R.string.brink_ui_follow_a_podcast_to_see_its_releases_in_your_inbox_db4cec), icon = Icons.Default.Podcasts,
                    centerInList = unfinished.isEmpty()) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_find_podcasts_6701cc), Icons.Default.Search, discover)
                }
            }
            rows == null -> item(key = "loading-releases", contentType = "loading-releases") {
                BrinkFeedSkeleton(settings.compact)
            }
            rowCount == 0 -> item(key = "empty-filter", contentType = "empty-filter") {
                val searching = rowsKey.query.isNotEmpty()
                val refined = facet != null || refinement != BrinkInboxRefinement.All
                val filtered = scope != BrinkInboxScope.All || refined
                // Releases came in during the window, and every one was finished, archived or queued.
                val caughtUp = !filtered && !searching && window?.recent?.let { recent ->
                    BrinkInboxPolicy.window(recent, settings.windowDays, today, zone).any { it.showId !in settings.hiddenShows }
                } == true
                when {
                    searching -> EmptyCollection(stringResource(R.string.brink_p15_inbox_no_matches),
                        stringResource(R.string.brink_p15_inbox_no_matches_body), icon = Icons.Default.Search, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { searchQuery = "" }
                    }
                    caughtUp -> EmptyCollection(stringResource(R.string.brink_p15_inbox_caught_up),
                        stringResource(R.string.brink_p15_inbox_caught_up_body), icon = Icons.Default.Inbox, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_p15_inbox_check_new), Icons.Default.Refresh) {
                            model.refreshLibrary(reportInbox = true)
                        }
                    }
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
                        EmptyCollection(stringResource(title), message, icon = if (refined) Icons.Default.FilterList else Icons.Default.Inbox, centerInList = true) {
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
                        val archiveIds = displayedRows?.archiveIdsByGroup.orEmpty()
                        val archivable = archiveIds[index]
                        val olderCount = if (settings.grouping == BrinkInboxGrouping.Day && settings.sort == BrinkInboxSort.Newest)
                            displayedRows?.archiveCountsThroughOlder?.get(index) ?: 0 else 0
                        BrinkInboxGroupHeading(fullGroup.id, fullGroup.label, fullGroup.episodes.size, olderCount,
                            modifier = Modifier.brinkAnimateItem(this),
                            collapsed = fullGroup.id in collapsedGroups,
                            toggle = { collapsedGroups = if (fullGroup.id in collapsedGroups) collapsedGroups - fullGroup.id else collapsedGroups + fullGroup.id },
                            first = index == 0, enabled = !selection.active && !state.bulkWorking,
                            archivable = archivable.size,
                            literal = settings.grouping == BrinkInboxGrouping.Show,
                            archiveGroup = { model.archiveFromInbox(archivable, protectStarted = true) },
                            archiveOlder = { archiveRequest = archiveIds.subList(index, archiveIds.size).flatten() })
                    }
                    var start = 0
                    fun episodeItems(end: Int) {
                        if (start == end) return
                        items(group.episodes.subList(start, end), key = { "inbox-${it.id}" }, contentType = { "inbox-episode" }) { episode ->
                            Box(Modifier.brinkAnimateItem(this)) {
                                InboxEpisodeCard(episode, state, model, { openEpisode(episode.id) }, { show(episode.showId) }, { play(episode) },
                                    compact = settings.compact, isNew = previouslySeen?.let { episode.id !in it } == true,
                                    selection = selection, hideShow = { hideShow(episode) }, archive = { model.archiveFromInbox(listOf(episode.id)) },
                                    autoQueued = window?.autoQueued?.contains(episode.id) == true)
                            }
                        }
                        start = end
                    }
                    val overflowByAnchor = displayedRows?.overflowByAnchor.orEmpty()
                    if (overflowByAnchor.isNotEmpty()) group.episodes.forEachIndexed { position, episode ->
                        val overflow = overflowByAnchor[episode.id] ?: return@forEachIndexed
                        episodeItems(position + 1)
                        val day = overflow.day
                        item(key = "daily-overflow:${day.date}:${day.showId}", contentType = "daily-overflow") {
                            BrinkInboxDailyOverflowRow(overflow, releaseDateFormat?.format(day.date), !selection.active, Modifier.brinkAnimateItem(this)) {
                                expandedDailyBuckets = if (day in expandedDailyBuckets) expandedDailyBuckets - day else expandedDailyBuckets + day
                            }
                        }
                    }
                    episodeItems(group.episodes.size)
                }
                if (visibleCount < rowCount) item(key = "inbox-more", contentType = "inbox-more") {
                    TextButton(shapes = ButtonDefaults.shapes(), onClick = { haptic(false); visibleCount = BrinkEpisodePaging.next(visibleCount, rowCount) }, modifier = Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) {
                        Text(stringResource(R.string.brink_label_load_more_releases_of, visibleCount, rowCount))
                    }
                } else if (!smallLibrary) item(key = "inbox-end", contentType = "inbox-end") {
                    Text(stringResource(R.string.brink_ui_that_s_it_for_now_852ea0), Modifier.fillMaxWidth().padding(BrinkSpacing.space200),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    BrinkBulkSelectionBar(selection, state, model, visibleIds, onInboxArchive = {
        model.archiveFromInbox(it)
        selection.clear()
    })
    }
}

private val HeroInset = BrinkSpacing.space200
private val HeroGap = BrinkSpacing.space100

internal fun brinkHomePosterGeometry(width: Float, accessibility: Boolean, single: Boolean = false): BrinkChartPosterGeometry {
    val trailing = if (single) HeroInset else HeroGap + BrinkSpacing.space500
    val side = (width - HeroInset.value - trailing.value).coerceIn(1f, if (accessibility) 480f else 400f)
    return BrinkChartPosterGeometry(side, rankSpace = 0f, overlap = minOf(24f, side * .09f))
}

@Composable
private fun InboxHeroRail(hero: List<Episode>, state: BrinkState, model: BrinkViewModel, listState: LazyListState,
    carouselState: CarouselState, openEpisode: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val geometry = brinkHomePosterGeometry(maxWidth.value, LocalDensity.current.fontScale >= 1.6f, single = hero.size == 1)
        if (hero.size == 1) {
            val episode = hero.single()
            val backdrop = LocalBrinkHomeBackdrop.current
            LaunchedEffect(backdrop, episode.id) { backdrop?.selectHero(episode.id) }
            Box(Modifier.padding(start = HeroInset)) {
                InboxHero(episode, state, model, Modifier, geometry, 0,
                    state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty(),
                    { openEpisode(episode.id) }, { show(episode.showId) }, { play(episode) })
            }
        } else InboxHeroCarousel(hero, state, model, listState, carouselState, geometry, openEpisode, show, play)
    }
}

@Composable
private fun InboxHeroSkeleton() {
    BoxWithConstraints(Modifier.fillMaxWidth().brinkLoadingSemantics()) {
        val geometry = brinkHomePosterGeometry(maxWidth.value, LocalDensity.current.fontScale >= 1.6f)
        val side = geometry.width.dp
        Row(Modifier.padding(start = HeroInset), horizontalArrangement = Arrangement.spacedBy(HeroGap)) {
            repeat(2) {
                BrinkSkeletonBlock(Modifier.width(side).height(brinkPosterHeight(side, geometry.overlap.dp)), MaterialTheme.shapes.extraLarge)
            }
        }
    }
}

private const val HERO_LOOP_CYCLES = 400

// Keep the final pair together without changing the episode title used elsewhere.
internal fun brinkCarouselTitle(title: String): String {
    val text = title.trim()
    val lastSpace = text.indexOfLast { it.isWhitespace() }
    if (lastSpace < 0) return text
    val leading = text.substring(0, lastSpace).trimEnd()
    if (leading.none { it.isWhitespace() }) return text
    return leading + '\u00A0' + text.substring(lastSpace + 1)
}

@Composable
private fun InboxHeroCarousel(hero: List<Episode>, state: BrinkState, model: BrinkViewModel, listState: LazyListState,
    carouselState: CarouselState, geometry: BrinkChartPosterGeometry, openEpisode: (String) -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit) {
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val showArtworkById = remember(state.shows) {
        HashMap<String, String>(state.shows.size).apply {
            for (s in state.shows) if (s.artworkUrl.isNotEmpty()) put(s.id, s.artworkUrl)
        }
    }
    if (decorative) {
        val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
        val episodeArtwork = LocalBrinkEpisodeArtwork.current
        LaunchedEffect(hero, showArtworkById, episodeArtwork, carouselState, listState) {
            snapshotFlow {
                carouselState.currentItem.takeUnless { listState.isScrollInProgress || carouselState.isScrollInProgress }
            }.collectLatest { page ->
                if (page == null || hero.isEmpty()) return@collectLatest
                delay(600)
                val index = Math.floorMod(page, hero.size)
                val neighbors = listOfNotNull(
                    hero.getOrNull((index + 1) % hero.size),
                    hero.getOrNull(Math.floorMod(index - 1, hero.size)),
                ).distinctBy(Episode::id)
                warmBrinkCarouselSwatches(context, neighbors.map { episode ->
                    val showUrl = showArtworkById[episode.showId].orEmpty()
                    BrinkCarouselArtwork(episode.artwork, episodeArtwork(episode, BrinkArtworkSurface.Home).ifBlank { showUrl }, showUrl)
                })
            }
        }
    }
    val backdrop = LocalBrinkHomeBackdrop.current
    val feedback = LocalBrinkFeedback.current
    LaunchedEffect(carouselState, hero) {
        var centred = carouselState.currentItem
        snapshotFlow { carouselState.currentItem }.distinctUntilChanged().collect { index ->
            if (index != centred && carouselState.isScrollInProgress) feedback(BrinkHaptic.Selection)
            centred = index
        }
    }
    LaunchedEffect(backdrop, carouselState, hero) {
        if (backdrop == null || hero.isEmpty()) return@LaunchedEffect
        snapshotFlow { carouselState.currentItem.takeUnless { carouselState.isScrollInProgress } }.collect { page ->
            page?.let { hero.getOrNull(Math.floorMod(it, hero.size)) }?.let { backdrop.selectHero(it.id) }
        }
    }
    val motion = MaterialTheme.motionScheme
    // Each snap position includes its own leading space. The viewport stays edge-to-edge
    // so an outgoing poster can move through that space during a swipe.
    val itemWidth = geometry.width.dp + HeroInset
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        HorizontalUncontainedCarousel(
            state = carouselState,
            itemWidth = itemWidth,
            itemSpacing = HeroGap,
            flingBehavior = CarouselDefaults.singleAdvanceFlingBehavior(carouselState),
            modifier = Modifier.widthIn(max = itemWidth * hero.size + HeroGap * (hero.size - 1))
                .fillMaxWidth(),
        ) { page ->
            val episode = hero[Math.floorMod(page, hero.size)]
            key(episode.id, page) {
                InboxHero(episode, state, model, Modifier.maskClip(MaterialTheme.shapes.extraLarge).padding(start = HeroInset),
                    geometry, Math.floorMod(page, hero.size),
                    showArtworkUrl = showArtworkById[episode.showId].orEmpty(),
                    openEpisode = { openEpisode(episode.id) }, openShow = { show(episode.showId) }, play = { play(episode) })
            }
        }
        if (hero.size > 1) {
            val dotColors = MaterialTheme.colorScheme
            val activeDot = Math.floorMod(carouselState.currentItem, hero.size)
            val activeEpisode = hero[activeDot]
            val activeShowUrl = showArtworkById[activeEpisode.showId].orEmpty()
            val activeUrl = brinkEpisodeArtwork(activeEpisode, BrinkArtworkSurface.Home).ifBlank { activeShowUrl }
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
                    val targetFill = if (selected) activeTint else dotColors.onSurfaceVariant.copy(alpha = .38f)
                    // Fixed 14.dp slot + graphicsLayer scale so spring animations never shift layout height or width.
                    Box(Modifier.size(14.dp), contentAlignment = Alignment.Center) {
                        if (decorative) {
                            val progress by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec(), label = "Hero dot")
                            val fill by animateColorAsState(targetFill, motion.fastEffectsSpec(), label = "Hero dot color")
                            val morph = remember(targetPolygon) { Morph(MaterialShapes.Circle, targetPolygon) }
                            Box(
                                Modifier.size(14.dp).graphicsLayer {
                                    scaleX = .5f + progress * .5f
                                    scaleY = scaleX
                                    this.shape = BrinkMorphShape(morph, progress.coerceIn(0f, 1f))
                                    clip = true
                                }.background(fill),
                            )
                        } else {
                            Box(
                                Modifier.size(if (selected) 14.dp else 7.dp)
                                    .clip(if (selected) targetPolygon.toShape() else CircleShape)
                                    .background(targetFill),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxHero(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier, geometry: BrinkChartPosterGeometry,
    position: Int, showArtworkUrl: String,
    openEpisode: () -> Unit, openShow: () -> Unit, play: () -> Unit,
) {
    val url = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home).ifBlank { showArtworkUrl }
    val fallbackUrl = showArtworkUrl.takeUnless { it == url }.orEmpty()
    val swatch = rememberCoverSwatch(episode.artwork, url, fallbackUrl)
    val dominant = swatch?.let(BrinkArtworkTones::dominantBackground)
    val surface = dominant ?: MaterialTheme.colorScheme.surfaceContainer
    val playFill = swatch?.let { BrinkArtworkTones.miniPlayerFill(surface, BrinkArtworkTones.dominantBackground(it), it.accent) }
        ?: BrinkArtworkTones.ink(surface)
    val playShape = run {
        val shapes = BrinkShapes.HeroIndicators
        shapes[position % shapes.size].toShape()
    }
    val backdrop = LocalBrinkHomeBackdrop.current
    if (backdrop != null) SideEffect {
        backdrop.publishHeroColor(episode.id, swatch?.let(BrinkArtworkTones::carouselBackground) ?: surface, ownCover = swatch != null)
    }
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val openShowLabel = stringResource(R.string.brink_ui_open_416b51, episode.showTitle)
    var menu by remember(episode.id) { mutableStateOf(false) }
    val active = state.current?.id == episode.id && state.playing
    val queued = episode.id in state.queueSet
    val status = state.downloads[episode.id]?.status
    val canDownload = status == null || status == DownloadManager.STATUS_FAILED
    val local = status == DownloadManager.STATUS_SUCCESSFUL
    BrinkEpisodePoster(
        title = remember(episode.title) { brinkCarouselTitle(episode.title) },
        showTitle = episode.showTitle, description = remember(episode.description) { episode.description.take(512) },
        publishedAt = episode.publishedAt, durationMs = episode.durationSeconds * 1000L,
        artwork = episode.artwork, artworkUrl = url, fallbackUrl = fallbackUrl, geometry = geometry,
        dominant = dominant, playing = active, open = openEpisode, playEnabled = state.connected,
        extension = rememberCarouselExtension(episode.artwork, url, fallbackUrl), playFill = playFill, playShape = playShape,
        play = { feedback(BrinkHaptic.Press); if (active) model.togglePlayback() else play() },
        modifier = modifier.semantics {
            customActions = listOf(CustomAccessibilityAction(openShowLabel) { openShow(); true })
        },
        openShow = { haptic(false); openShow() },
        onLongClick = { haptic(true); menu = true },
    ) {
        Box {
            BrinkEpisodePopup(menu, episode, url, fallbackUrl, close = { menu = false }) {
                buildList {
                    add(BrinkMenuEntry(
                        stringResource(if (queued) R.string.brink_ui_remove_from_up_next_357fcf
                            else R.string.brink_ui_add_to_queue_34b25c),
                        enabled = state.connected,
                        icon = if (queued) BrinkSymbols.RemoveCircleOutline else BrinkSymbols.PlaylistAdd,
                    ) { menu = false; if (queued) model.removeQueued(episode.id) else model.enqueue(episode) })
                    if (episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode)) {
                        add(BrinkMenuEntry(stringResource(when {
                            local -> R.string.brink_ui_remove_download_147742
                            canDownload -> R.string.brink_ui_download_d6eafe
                            else -> R.string.brink_ui_cancel_download_67bb11
                        }), icon = when {
                            local -> BrinkSymbols.Check
                            canDownload -> BrinkSymbols.Download
                            else -> BrinkSymbols.Close
                        }) { menu = false; if (canDownload) model.download(episode) else model.removeDownload(episode.id) })
                    }
                    add(brinkPlaylistMenuEntry(episode.id, state, model) { menu = false })
                    add(BrinkMenuEntry(openShowLabel, icon = BrinkSymbols.Podcasts) { menu = false; openShow() })
                }
            }
        }
    }
}

@Composable
private fun InboxEpisodeCard(episode: Episode, state: BrinkState, model: BrinkViewModel, open: () -> Unit, show: () -> Unit, play: () -> Unit,
    compact: Boolean, isNew: Boolean, selection: BrinkEpisodeSelection, hideShow: () -> Unit, archive: () -> Unit, autoQueued: Boolean = false) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    var menu by remember { mutableStateOf(false) }
    val selecting = selection.active
    val canArchive = !state.bulkWorking && episode.id != state.current?.id && !selecting
    val played = episode.id in state.completed
    // Swipe right queues (full swipe plays next); swipe left tidies (full swipe archives).
    // The Inbox keeps the playing episode's card; queueing it behind itself did nothing.
    val current = episode.id == state.current?.id
    // The outermost action is the one a full swipe runs; Settings › Up Next and Swipe actions choose it.
    val playNext = BrinkSwipeAction("Play next", BrinkSymbols.PlaylistPlay) { model.enqueue(episode, next = true) }
    val playLast = BrinkSwipeAction("Play last", BrinkSymbols.PlaylistAdd) { model.enqueue(episode, next = false) }
    val queueActions = when {
        current -> emptyList()
        state.playbackSettings.queueSwipeDefault == BrinkQueueSwipeDefault.Last -> listOf(playLast, playNext)
        else -> listOf(playNext, playLast)
    }
    val archiveAction = BrinkSwipeAction("Archive", Icons.Default.Archive, dismisses = true) { archive() }.takeIf { canArchive }
    val markAction = BrinkSwipeAction(if (played) "Mark unplayed" else "Mark played",
        if (played) Icons.Default.RemoveDone else Icons.Default.DoneAll) { model.markCompleted(episode.id) }
    val tidyActions = if (state.playbackSettings.swipeEdgeMarksPlayed) listOfNotNull(markAction, archiveAction)
        else listOfNotNull(archiveAction, markAction)
    // Settings › General › Tap an episode title, when "Also use in Inbox, Search and shows" is on.
    val titleTap = rememberBrinkEpisodeTap(episode, BrinkEpisodeTapSurface.Other, state.downloads[episode.id]?.status, model, play)
    val origin = rememberEpisodeOrigin()
    Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50).then(origin.modifier)) {
    BrinkEpisodeSwipe(enabled = !selecting && !state.bulkWorking && !state.restoring && state.connected,
        episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(),
        leading = queueActions, trailing = tidyActions, shape = MaterialTheme.shapes.extraLarge) {
        BrinkFeedEpisodeCard(episode, state, surface = BrinkArtworkSurface.Home,
            compact = compact, isNew = isNew,
            metadata = listOfNotNull(
                if (rememberNeverSkip(episode, state, model)) stringResource(R.string.brink_never_skip) else null,
                if (possibleRerun(episode, BrinkEpisodeRowUi.from(episode, state, true), model)) stringResource(R.string.brink_possible_rerun) else null,
            ).joinToString(" · ").ifEmpty { null },
            queueDragEnabled = !selecting,
            onOpen = { haptic(false); if (selecting) selection.toggle(episode.id) else if (titleTap != null) titleTap() else origin.open(open) },
            onShow = show.takeUnless { selecting }, onContextMenu = if (selecting) null else ({ menu = true }),
            trailing = {
                if (selecting) Checkbox(episode.id in selection.ids, onCheckedChange = null)
                else if (compact) {
                    val playing = state.current?.id == episode.id && state.playing
                    val tint = rememberEpisodePlayTint(episode.artwork, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home), MaterialTheme.colorScheme.surface)
                    BrinkCompactEpisodeAction(episode, playing, state.connected, tint,
                        onClick = { feedback(BrinkHaptic.Press); if (playing) model.togglePlayback() else play() },
                        onOptions = { feedback(BrinkHaptic.Press); menu = true })
                }
            },
        ) { actionColors ->
            val captionColor = MaterialTheme.colorScheme.onSurfaceVariant
            if (!selecting) MaterialTheme(colorScheme = actionColors) {
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    if (!compact) BrinkEpisodeButtons(episode, state, model, play,
                        onMore = { feedback(BrinkHaptic.Press); menu = true })
                    if (episode.id in state.completed) Text(stringResource(R.string.brink_ui_played_900b1e),
                        style = MaterialTheme.typography.labelSmall, color = captionColor)
                    else if (autoQueued && episode.id in state.queueSet) Text(stringResource(R.string.brink_p15_auto_added_up_next),
                        style = MaterialTheme.typography.labelSmall, color = captionColor, maxLines = 1)
                }
            }
        }
    }
    if (menu && !selecting) {
        Box(Modifier.align(if (compact) Alignment.CenterEnd else Alignment.BottomEnd)) {
            BrinkEpisodePopup(menu, episode, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home), close = { menu = false }) {
                buildList {
                    if (!current) add(BrinkMenuEntry(stringResource(R.string.brink_ui_play_next_994ffa), icon = BrinkSymbols.PlaylistPlay) {
                        haptic(false); menu = false; model.enqueue(episode, true)
                    })
                    add(brinkPlaylistMenuEntry(episode.id, state, model) { menu = false })
                    val completed = episode.id in state.completed
                    add(BrinkMenuEntry(stringResource(if (completed) R.string.brink_ui_mark_unplayed_03a2dc else R.string.brink_ui_mark_played_ec3643),
                        icon = if (completed) BrinkSymbols.RemoveDone else BrinkSymbols.DoneAll) {
                        haptic(true); menu = false; model.markCompleted(episode.id)
                    })
                    val liked = episode.id in state.liked
                    add(BrinkMenuEntry(stringResource(if (liked) R.string.brink_ui_unlike_e4fc40 else R.string.brink_ui_like_c7e02c),
                        icon = if (liked) BrinkSymbols.Favorite else BrinkSymbols.FavoriteBorder) {
                        haptic(true); menu = false; model.like(episode.id)
                    })
                    brinkEpisodeDownloadMenuEntry(episode, state, model) { menu = false }?.let { add(it) }
                    add(BrinkMenuEntry(stringResource(R.string.brink_ui_go_to_show_7a36ae), icon = BrinkSymbols.Podcasts) {
                        haptic(false); menu = false; show()
                    })
                    add(BrinkMenuEntry(stringResource(R.string.brink_label_hide_show_from_inbox),
                        enabled = !state.restoring, icon = BrinkSymbols.HideImage) { menu = false; hideShow() })
                    add(BrinkMenuEntry(stringResource(R.string.brink_ui_archive_66f480),
                        enabled = canArchive, icon = BrinkSymbols.Archive) { menu = false; archive() })
                }
            }
        }
    }
    }
}

@Composable
internal fun brinkEpisodeDownloadMenuEntry(episode: Episode, state: BrinkState, model: BrinkViewModel,
    close: () -> Unit): BrinkMenuEntry? {
    if (!BrinkPublisherVideo.canDownload(episode)) return null
    val download = state.downloads[episode.id]
    val needsDownload = download == null || download.status == DownloadManager.STATUS_FAILED
    val downloaded = download?.status == DownloadManager.STATUS_SUCCESSFUL
    val kept = downloaded && (state.current?.id == episode.id || episode.id in state.queueSet)
    val editable = state.loaded && !state.loadFailed && !state.restoring && !state.bulkWorking
    return BrinkMenuEntry(stringResource(when {
        kept -> R.string.brink_ui2_downloaded_kept_in_queue
        download?.status == DownloadManager.STATUS_FAILED -> R.string.brink_ui_retry_download_255673
        downloaded -> R.string.brink_ui_remove_download_147742
        needsDownload -> R.string.brink_ui_download_d6eafe
        else -> R.string.brink_ui_cancel_download_67bb11
    }), enabled = editable && !kept && episode.audio.startsWith("https://"), icon = when {
        downloaded -> BrinkSymbols.Check
        needsDownload -> BrinkSymbols.Download
        else -> BrinkSymbols.Close
    }) {
        close()
        if (needsDownload) model.download(episode) else model.removeDownload(episode.id)
    }
}

// Local days can be shorter or longer than 24 hours.
private fun feedDateVisibleFrom(publishedAt: Long, zone: ZoneId): Long =
    Instant.ofEpochMilli(publishedAt).atZone(zone).toLocalDate()
        .plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()

internal fun brinkFeedDate(publishedAt: Long, now: Long, fallback: String, format: DateTimeFormatter): String? = when {
    publishedAt <= 0 -> fallback.takeIf { it.isNotBlank() }
    now >= feedDateVisibleFrom(publishedAt, format.zone) -> format.format(Instant.ofEpochMilli(publishedAt))
    else -> null
}

@Composable
private fun rememberFeedDate(publishedAt: Long, fallback: String): String? {
    val time = LocalBrinkReleaseTime.current
    val format = remember(time) { DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(time.locale).withZone(time.zone) }
    var now by remember(publishedAt, format) { mutableLongStateOf(System.currentTimeMillis()) }
    val date = remember(publishedAt, now, fallback, format) { brinkFeedDate(publishedAt, now, fallback, format) }
    if (publishedAt > 0 && date == null) {
        LaunchedEffect(publishedAt, format, now) {
            delay(feedDateVisibleFrom(publishedAt, format.zone) - System.currentTimeMillis())
            now = System.currentTimeMillis()
        }
    }
    return date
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
    useShowFallback: Boolean = false,
    queueDragEnabled: Boolean = true,
    onContextMenu: (() -> Unit)? = null,
    trailing: @Composable () -> Unit = {},
    footer: @Composable (ColorScheme) -> Unit,
) {
    val showArtwork = if (useShowFallback) remember(state.shows, episode.showId) {
        state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty()
    } else ""
    val url = brinkEpisodeArtwork(episode, surface).ifBlank { showArtwork }
    val fallback = showArtwork.takeUnless { it == url }.orEmpty()
    val palette = rememberEpisodeCardColors(episode.artwork, url, fallback)
    val canDrag = queueDragEnabled && enabled && surface != BrinkArtworkSurface.UpNext &&
        episode.id !in state.archived && canDragToQueue(episode)
    val cardModifier = if (canDrag) modifier.dragToQueue(episode) else modifier
    BrinkFeedEpisodeCard(episode.title, episode.showTitle, episode.artwork, url, onOpen, onShow,
        cardModifier, episode.description, compact, showDescription, metadata, isNew, enabled, palette,
        publishedAt = episode.publishedAt, fallbackArtworkUrl = fallback, onContextMenu = onContextMenu, trailing = trailing,
        fallbackDate = episode.date,
        progress = { EpisodeListeningProgress(episode, state) }, footer = { footer(palette) })
}

@Composable
internal fun rememberUploadTime(publishedAt: Long): String? {
    if (publishedAt <= 0) return null
    val format = LocalBrinkReleaseTime.current
    return remember(publishedAt, format) { format.format(Instant.ofEpochMilli(publishedAt)) }
}

internal fun withUploadTime(time: String?, text: String?): String? = when {
    time == null -> text
    text.isNullOrBlank() -> time
    else -> "$time · $text"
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
    publishedAt: Long,
    fallbackArtworkUrl: String = "",
    onLongPress: (() -> Unit)? = null,
    onContextMenu: (() -> Unit)? = onLongPress,
    holdArtwork: Boolean = false,
    fallbackDate: String = "",
    trailing: @Composable () -> Unit = {},
    progress: @Composable () -> Unit = {},
    footer: @Composable () -> Unit = {},
) {
    val feedback = LocalBrinkFeedback.current
    val outer = MaterialTheme.colorScheme
    val device = rememberBrinkDeviceProfile()
    val uploadTime = rememberUploadTime(publishedAt)
    val date = rememberFeedDate(publishedAt, fallbackDate)
    val details = withUploadTime(uploadTime, withUploadTime(date, metadata))
    val body = description.takeIf { showDescription && it.isNotBlank() }
    val coverSize = if (compact) 56.dp else 88.dp
    val decodeSize = if (holdArtwork || device.constrained) with(LocalDensity.current) {
        coverSize.roundToPx().coerceIn(1, 224)
    } else null
    val tinted = palette
    val target = tinted?.background ?: outer.surfaceContainerLow
    val containerState = if (device.decorativeEffects) {
        animateColorAsState(target, MaterialTheme.motionScheme.fastEffectsSpec(), label = "Feed card tint")
    } else null
    val shape = MaterialTheme.shapes.extraLarge
    val newIndicator = if (isNew) {
        val label = stringResource(R.string.brink_label_new)
        val ink = tinted?.onBackground ?: outer.onSurface
        Modifier.semantics { stateDescription = label }.drawWithContent {
            drawContent()
            drawCircle(ink, 4.dp.toPx(), Offset(size.width - BrinkSpacing.space200.toPx(), BrinkSpacing.space150.toPx()))
        }
    } else Modifier
    Card(shape = shape,
        modifier = modifier.fillMaxWidth().clip(shape)
            .then(if (containerState != null) Modifier.drawBehind { drawRect(containerState.value) } else Modifier)
            .then(newIndicator)
            .brinkContextClick(enabled, onContextMenu)
            .combinedClickable(enabled = enabled, role = Role.Button, onClick = onOpen, onLongClick = onLongPress),
        colors = CardDefaults.cardColors(containerColor = if (containerState != null) Color.Transparent else target,
            contentColor = tinted?.onBackground ?: contentColorFor(outer.surfaceContainerLow))) {
      MaterialTheme(colorScheme = tinted ?: outer) {
        val largeType = LocalDensity.current.fontScale >= 1.4f
        Column(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = if (compact) BrinkSpacing.space100 else BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(if (compact) BrinkSpacing.space100 else BrinkSpacing.space200)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                val openShow = onShow.takeIf { enabled }
                Cover(artwork, size = coverSize, cornerRadius = if (compact) 12.dp else 20.dp,
                    artworkUrl = artworkUrl, fallbackArtworkUrl = fallbackArtworkUrl, onClick = openShow,
                    label = stringResource(R.string.brink_ui_open_416b51, showTitle),
                    holdPreviousArtwork = holdArtwork, decodeSizePx = decodeSize, sampleColorsFromImage = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                    val showLink = if (openShow == null) Modifier else Modifier.clickable { feedback(BrinkHaptic.Press); openShow() }
                    Text(showTitle, showLink, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(title, style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = if (largeType) 3 else 2, overflow = TextOverflow.Ellipsis)
                    if (details != null) Text(details, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                // Menus and the trailing control keep the app's own scheme.
                MaterialTheme(colorScheme = outer) { trailing() }
            }
            if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = if (compact) 2 else 3, overflow = TextOverflow.Ellipsis)
            progress()
            footer()
        }
      }
    }
}

