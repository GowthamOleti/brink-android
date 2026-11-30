@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.animateColorAsState
import androidx.compose.ui.res.stringResource

import android.app.DownloadManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalCenteredHeroCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import kotlinx.coroutines.flow.distinctUntilChanged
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
    openProfile: (() -> Unit)?, openSchedule: () -> Unit, openContinueListening: () -> Unit) {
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
    val resources = androidx.compose.ui.platform.LocalResources.current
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
    val rankedHero by produceState(BrinkInboxMemory.hero, releases, state.resumes, state.completed, state.archived, now, settings.hiddenShows, priorities) {
        value = if (releases.isEmpty()) emptyList() else withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            BrinkInboxPolicy.carousel(releases, state.resumes, state.completed, now, state.archived, settings.hiddenShows, priorities) { job.ensureActive() }
        }
    }
    val hero = if (releases.isEmpty()) emptyList() else rankedHero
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
    val followedShows = if (!smallLibrary) emptyList() else remember(state.shows, state.followed, locale) {
        val collator = java.text.Collator.getInstance(locale)
        state.shows.filter { it.id in state.followed && it.id != "local-files" }
            .sortedWith(compareBy(collator) { it.title })
    }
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
    val listState = rememberLazyListState()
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
    fun hideShow(episode: Episode) {
        val hidden = settings.hiddenShows + episode.showId
        if (runCatching { settings.copy(hiddenShows = hidden).validated() }.isFailure) {
            model.message("Unhide a show before hiding another.")
            return
        }
        updateSettings { it.copy(hiddenShows = it.hiddenShows + episode.showId) }
        uiScope.launch {
            val result = snackbar.showSnackbar(resources.getString(R.string.brink_inbox_hidden_show, episode.showTitle),
                actionLabel = resources.getString(R.string.brink_action_undo), withDismissAction = true)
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
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = brinkPageContentPadding()) {
        item(key = "home-header") {
            var inboxMenu by remember { mutableStateOf(false) }
            val ink = if (smallLibrary || backdrop == null) MaterialTheme.colorScheme.onBackground
                else if (backdrop.darkStatusIcons) Color.Black else Color.White
            CompositionLocalProvider(LocalContentColor provides ink) {
                BrinkPageHeader(stringResource(R.string.brink_nav_inbox),
                    Modifier.padding(start = BrinkSpacing.large, end = BrinkSpacing.large, bottom = BrinkSpacing.medium),
                    onProfile = openProfile,
                    groupActions = listOf(BrinkIconAction(Icons.Default.MoreHoriz, "Inbox options") { haptic(false); inboxMenu = true }),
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
        if (hero.isNotEmpty()) item(key = "hero") {
            InboxHeroRail(hero, state, model, openEpisode, show, play)
        }
        if (unfinished.isNotEmpty()) {
            item(key = "continue-heading") { BrinkContinueListeningHeading(openContinueListening, smallLibrary) }
            item(key = "continue-rail") { BrinkContinueListeningRail(unfinished, state, model, openEpisode, show, play) }
        }
        if (followedShows.isNotEmpty()) item(key = "followed-shows") {
            Column {
                SectionHeading(stringResource(R.string.brink_library_your_podcasts), topSpacing = if (unfinished.isEmpty()) 8.dp else BrinkSpacing.section)
                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerLow, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    followedShows.forEach { podcast ->
                        ListItem(onClick = { haptic(false); show(podcast.id) },
                            content = { Text(podcast.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Cover(podcast.artwork, size = 40.dp, artworkUrl = podcast.artworkUrl) },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
                    }
                }
            }
        }
        if (state.followed.isNotEmpty()) item(key = "inbox-filters") {
            val hasShelvesAbove = hero.isNotEmpty() || unfinished.isNotEmpty() || followedShows.isNotEmpty()
            Box(Modifier.padding(top = if (hasShelvesAbove) BrinkSpacing.section else 0.dp, bottom = BrinkSpacing.large)) {
                BrinkInboxFilterBar(settings, scope, refinement, facet, rows?.counts.orEmpty(), rows?.facets.orEmpty(),
                    selectScope = { selectedScope = it; facet = null },
                    refine = { refinement = it }, selectFacet = { facet = if (facet == it) null else it },
                    sort = { order -> updateSettings { it.copy(sort = order) } },
                    selectEpisodes = { selection.start() }, canSelect = rowCount > 0, customize = { customize = true })
            }
        }
        if (selection.active) item(key = "inbox-selection") {
            BrinkBulkSelectionBar(selection, state, model, visibleIds, onInboxArchive = {
                model.archiveFromInbox(it)
                selection.clear()
            })
        }
        when {
            state.followed.isEmpty() -> item(key = "no-follows") {
                EmptyCollection(stringResource(R.string.brink_ui_your_next_good_listen_starts_here_7c52b1),
                    stringResource(R.string.brink_ui_follow_a_podcast_to_see_its_releases_in_your_inbox_db4cec), Icons.Default.Podcasts) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_find_podcasts_6701cc), Icons.Default.Search, discover)
                }
            }
            rows == null -> item(key = "loading-releases") {
                BrinkFeedSkeleton(settings.compact)
            }
            rowCount == 0 -> item(key = "empty-filter") {
                val refined = facet != null || refinement != BrinkInboxRefinement.All
                val filtered = scope != BrinkInboxScope.All || refined
                when {
                    offline && !filtered -> BrinkOfflineState(stringResource(R.string.brink_empty_offline_inbox))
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
                        EmptyCollection(stringResource(title), message, if (refined) Icons.Default.FilterList else Icons.Default.Inbox) {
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
                if (visibleCount < rowCount) item(key = "inbox-more") {
                    TextButton(onClick = { haptic(false); visibleCount = BrinkEpisodePaging.next(visibleCount, rowCount) }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Text(stringResource(R.string.brink_label_load_more_releases_of, visibleCount, rowCount))
                    }
                } else if (!smallLibrary) item(key = "inbox-end") {
                    Text(stringResource(R.string.brink_ui_that_s_it_for_now_852ea0), Modifier.fillMaxWidth().padding(BrinkSpacing.large),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    }
}

@Composable
private fun InboxHeroRail(hero: List<Episode>, state: BrinkState, model: BrinkViewModel,
    openEpisode: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    val detailsHeight = rememberInboxHeroDetailsHeight()
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val heroWidth = (maxWidth - BrinkSpacing.large * 2).coerceIn(1.dp, 420.dp)
        if (hero.size == 1) {
            val episode = hero.single()
            val backdrop = LocalBrinkHomeBackdrop.current
            val weight = remember { { 1f } }
            DisposableEffect(backdrop, episode.id) {
                backdrop?.selectHero(episode.id)
                backdrop?.observeHero(episode.id, weight)
                onDispose { backdrop?.forgetHero(episode.id, weight) }
            }
            Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large), contentAlignment = Alignment.TopCenter) {
                InboxHero(episode, state, model, Modifier.width(heroWidth), heroWidth, detailsHeight,
                    openEpisode = { openEpisode(episode.id) }, openShow = { show(episode.showId) }, play = { play(episode) })
            }
        } else InboxHeroCarousel(hero, state, model, heroWidth, detailsHeight, openEpisode, show, play)
    }
}

private val InboxHeroActionHeight = 48.dp

@Composable
private fun rememberInboxHeroDetailsHeight(): Dp {
    val typography = MaterialTheme.typography
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer(cacheSize = 0)
    return remember(typography, density, measurer) {
        fun textHeight(style: TextStyle, lines: Int): Int =
            measurer.measure(List(lines) { "Ag" }.joinToString("\n"), style = style, maxLines = lines).size.height

        val title = typography.titleLargeEmphasized
        val body = typography.bodyMedium
        val summaryHeight = maxOf(textHeight(title, 1) + textHeight(body, 3), textHeight(title, 2) + textHeight(body, 2))
        with(density) {
            val labels = textHeight(typography.labelMedium, 1) * 2
            val gaps = BrinkSpacing.medium.roundToPx() * 3 + BrinkSpacing.small.roundToPx()
            (summaryHeight + labels + gaps + BrinkSpacing.large.roundToPx() + InboxHeroActionHeight.roundToPx()).toDp()
        }
    }
}

@Composable
private fun InboxHeroCarousel(hero: List<Episode>, state: BrinkState, model: BrinkViewModel,
    heroWidth: Dp, detailsHeight: Dp, openEpisode: (String) -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit) {
    val carouselState = rememberCarouselState { hero.size }
    // Sample every card's colour from the image cache up front. A card sampled only once it slid into view
    // arrived grey on a black backdrop and then jumped to its artwork colour, most visibly in dark mode.
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val showArtwork = remember(state.shows) { state.shows.associate { it.id to it.artworkUrl } }
    val episodeArtwork = LocalBrinkEpisodeArtwork.current
    val carouselArtwork = remember(hero, showArtwork, episodeArtwork) {
        hero.map { episode ->
            val showUrl = showArtwork[episode.showId].orEmpty()
            BrinkCarouselArtwork(episode.artwork, episodeArtwork(episode, BrinkArtworkSurface.Home).ifBlank { showUrl }, showUrl)
        }
    }
    LaunchedEffect(carouselArtwork) { warmBrinkCarouselSwatches(context, carouselArtwork) }
    val backdrop = LocalBrinkHomeBackdrop.current
    val feedback = LocalBrinkFeedback.current
    val scope = rememberCoroutineScope()
    LaunchedEffect(backdrop, carouselState, hero) {
        if (carouselState.currentItem !in hero.indices) carouselState.scrollToItem(hero.lastIndex)
        var centred = carouselState.currentItem
        snapshotFlow { carouselState.currentItem }.distinctUntilChanged().collect { index ->
            // An index past a list that just shrank is not "no hero": the scroll above moves it back in range.
            hero.getOrNull(index)?.let { backdrop?.selectHero(it.id) }
            // One crisp detent per card reaching the centre. A continuous drag "sweep" re-sent faint
            // envelopes every 32 ms and cancelled them mid-play, which read as grit, not a click.
            if (index != centred && carouselState.isScrollInProgress) feedback(BrinkHaptic.Selection)
            centred = index
        }
    }
    // A centred hero grows with its carousel. Capping the carousel keeps the lead card at its phone
    // width on unfolded and tablet windows, so its actions stay above the fold. It starts under the
    // page heading rather than floating in the middle of the spare width.
    HorizontalCenteredHeroCarousel(
        state = carouselState,
        modifier = Modifier.fillMaxWidth().wrapContentWidth(Alignment.Start).widthIn(max = heroWidth + 160.dp).fillMaxWidth(),
        preferredItemWidth = heroWidth,
        itemSpacing = 8.dp,
        contentPadding = PaddingValues(horizontal = BrinkSpacing.large),
    ) { index ->
        val episode = hero[index]
        val drawInfo = carouselItemDrawInfo
        key(episode.id) {
            val weight = remember(drawInfo) { { BrinkHomeBackdropPolicy.expansion(drawInfo.size, drawInfo.minSize, drawInfo.maxSize) } }
            DisposableEffect(backdrop, episode.id, weight) {
                backdrop?.observeHero(episode.id, weight)
                onDispose { backdrop?.forgetHero(episode.id, weight) }
            }
            InboxHero(episode, state, model, Modifier.fillMaxWidth().maskClip(RoundedCornerShape(28.dp)), heroWidth, detailsHeight,
                openEpisode = { openEpisode(episode.id) }, openShow = { show(episode.showId) }, play = { play(episode) },
                front = carouselState.currentItem == index, expansion = weight,
                bringToFront = { scope.launch { carouselState.animateScrollToItem(index) } })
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
    /** The first few pixels absorb mask jitter; text then appears with the widening card. */
    fun alpha(expansion: Float): Float = ((expansion - .06f) / .54f).coerceIn(0f, 1f)
}

@Composable
private fun InboxHero(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier, heroWidth: Dp, detailsHeight: Dp,
    openEpisode: () -> Unit, openShow: () -> Unit, play: () -> Unit,
    front: Boolean = true, expansion: () -> Float = { 1f },
    bringToFront: () -> Unit = {}) {
    val showArtworkUrl = remember(state.shows, episode.showId) {
        state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty()
    }
    val url = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home).ifBlank { showArtworkUrl }
    val fallbackUrl = showArtworkUrl.takeUnless { it == url }.orEmpty()
    val palette = rememberCarouselColors(episode.artwork, url, fallbackUrl)
    val artworkSize = (heroWidth - BrinkSpacing.large * 2).coerceAtLeast(1.dp)
    val decodeSizePx = if (rememberBrinkDeviceProfile().constrained) {
        with(LocalDensity.current) { artworkSize.roundToPx().coerceIn(1, 640) }
    } else null
    val backdrop = LocalBrinkHomeBackdrop.current
    SideEffect { backdrop?.publishHeroColor(episode.id, palette.background) }
    val haptic = LocalBrinkHaptic.current
    val visibility by remember(front, expansion) { derivedStateOf { front || BrinkHeroReveal.alpha(expansion()) > 0f } }
    // Stable gesture key: a recomposition must not restart the side-card tap handler mid-press.
    val latestBringToFront by rememberUpdatedState(bringToFront)
    val tapToFront = remember { { latestBringToFront() } }
    // Read here, not inside semantics: the carousel recycles cards, and a recycled card's Material nodes are detached
    // while a state read inside semantics would still re-run them on the next change (a crash with an accessibility
    // service reading the screen). [visibility] is derived, so this recomposes only when a card crosses the threshold.
    val hidden = !visibility
    MaterialTheme(colorScheme = palette) {
        Card(onClick = { haptic(false); openEpisode() }, modifier = modifier.semantics {
            if (hidden) contentDescription = "${episode.title}, ${episode.showTitle}"
            customActions = listOf(CustomAccessibilityAction("Open ${episode.showTitle}") { openShow(); true })
        }.heroSideCardTap(!front, tapToFront), shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = palette.background),
            border = if (front) BorderStroke(1.dp, palette.onSurface.copy(alpha = .12f)) else null) {
            Column(Modifier.fillMaxWidth()) {
                Cover(episode.artwork, artworkUrl = url, fallbackArtworkUrl = fallbackUrl, size = artworkSize,
                    modifier = Modifier.fillMaxWidth().padding(BrinkSpacing.large).aspectRatio(1f),
                    cornerRadius = 16.dp, contentScale = ContentScale.Crop,
                    decodeSizePx = decodeSizePx, imageAlignment = Alignment.Center, sampleColorsFromImage = true)
                Column(Modifier.fillMaxWidth().height(detailsHeight)
                    .graphicsLayer { alpha = if (front) 1f else BrinkHeroReveal.alpha(expansion()) }
                    .padding(start = BrinkSpacing.large, end = BrinkSpacing.large, bottom = BrinkSpacing.large),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    // Composed for every card: rebuilding the actions as a card crossed a size threshold
                    // composed a button group mid-drag. Side cards fade them and route taps to the centre.
                    val showLink = Modifier.clickable(role = Role.Button) { haptic(false); openShow() }
                    Text(episode.showTitle.uppercase(androidx.compose.ui.platform.LocalConfiguration.current.locales[0]), showLink, style = MaterialTheme.typography.labelMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = palette.onSurfaceVariant)
                    Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                        var descriptionMaxLines by remember(episode.title) { mutableIntStateOf(3) }
                        Text(episode.title, style = MaterialTheme.typography.titleLargeEmphasized,
                            maxLines = 2, overflow = TextOverflow.Ellipsis, color = palette.onSurface,
                            onTextLayout = { title -> descriptionMaxLines = if (title.lineCount == 1) 3 else 2 })
                        if (episode.description.isNotBlank()) Text(episode.description, style = MaterialTheme.typography.bodyMedium,
                            maxLines = descriptionMaxLines, overflow = TextOverflow.Ellipsis, color = palette.onSurfaceVariant)
                    }
                    val released = remember(episode.publishedAt, episode.date) {
                        if (episode.publishedAt <= 0) episode.date else android.text.format.DateUtils.getRelativeTimeSpanString(
                            episode.publishedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                        ).toString()
                    }
                    Text(released, style = MaterialTheme.typography.labelMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = palette.onSurfaceVariant)
                    BrinkInboxHeroActions(episode, state, model, play, openShow)
                }
            }
        }
    }
}

@Composable
private fun BrinkInboxHeroActions(episode: Episode, state: BrinkState, model: BrinkViewModel, play: () -> Unit, openShow: () -> Unit) {
    var menu by remember(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val active = state.current?.id == episode.id && state.playing
    val queued = episode.id in state.queueSet
    val status = state.downloads[episode.id]?.status
    val canDownload = status == null || status == DownloadManager.STATUS_FAILED
    val local = status == DownloadManager.STATUS_SUCCESSFUL
    val remaining = BrinkQueueListeningTime.remaining(
        BrinkQueueDuration(episode.id, episode.showId, BrinkQueueListeningTime.duration(episode.durationSeconds)),
        state.resumes, state.completed, state.playbackSettings.speed, state.showPreferences,
    )
    val playLabel = when {
        active -> brinkUiLabel("Pause")
        remaining != null && remaining > 0 -> stringResource(R.string.brink_queue_play_time, brinkDuration(remaining))
        else -> brinkUiLabel("Play")
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { feedback(BrinkHaptic.Press); if (active) model.togglePlayback() else play() },
            enabled = state.connected, modifier = Modifier.weight(1f).height(InboxHeroActionHeight),
            shapes = ButtonDefaults.shapes(ButtonGroupDefaults.connectedLeadingButtonShape, ButtonGroupDefaults.connectedLeadingButtonPressShape)) {
            BrinkPlaybackGlyph(active)
            Spacer(Modifier.width(8.dp))
            Text(playLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box {
            FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); menu = true },
                modifier = Modifier.size(InboxHeroActionHeight), shapes = IconButtonDefaults.shapes(
                    shape = ButtonGroupDefaults.connectedTrailingButtonShape, pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape)) {
                Icon(Icons.Default.MoreHoriz, stringResource(R.string.brink_episode_options_for, episode.title))
            }
            DropdownMenu(menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text(if (queued) stringResource(R.string.brink_ui_remove_from_up_next_357fcf)
                    else stringResource(R.string.brink_ui_add_to_queue_34b25c)) }, enabled = state.connected,
                    leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) }, onClick = {
                        menu = false
                        if (queued) model.removeQueued(episode.id) else model.enqueue(episode)
                    })
                if (episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode)) DropdownMenuItem(text = { Text(when {
                    local -> "Remove download"
                    canDownload -> stringResource(R.string.brink_ui_download_d6eafe)
                    else -> "Cancel download"
                }) }, leadingIcon = { Icon(Icons.Default.Download, null) }, onClick = {
                    menu = false
                    if (canDownload) model.download(episode) else model.removeDownload(episode.id)
                })
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) },
                    leadingIcon = { Icon(Icons.Default.Podcasts, null) }, onClick = { menu = false; openShow() })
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
    Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.small)) {
    BrinkEpisodeSwipe(enabled = !selecting && !state.bulkWorking && !state.restoring && state.connected,
        episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(),
        leading = queueActions, trailing = tidyActions, shape = MaterialTheme.shapes.extraLarge) {
        BrinkFeedEpisodeCard(episode, state, surface = BrinkArtworkSurface.Home,
            compact = compact, metadata = releaseDate, isNew = isNew, artworkColors = actionColors,
            onOpen = { haptic(false); if (selecting) selection.toggle(episode.id) else open() },
            onShow = show.takeUnless { selecting },
            trailing = {
                if (selecting) Checkbox(episode.id in selection.ids, onCheckedChange = null) else Box {
                    FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); menu = true },
                        shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = actionColors.primaryContainer,
                            contentColor = actionColors.onPrimaryContainer)) {
                        Icon(Icons.Default.MoreVert, stringResource(R.string.brink_episode_options_for, episode.title))
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        if (!current) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) }, onClick = { haptic(false); menu = false; model.enqueue(episode, true) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_add_to_playlist_5d0200)) }, onClick = { haptic(false); menu = false; model.requestPlaylist(episode.id) })
                        DropdownMenuItem(text = { Text(if (episode.id in state.completed) "Mark unplayed" else "Mark played") }, onClick = { haptic(true); menu = false; model.markCompleted(episode.id) })
                        DropdownMenuItem(text = { Text(if (episode.id in state.liked) "Unlike" else "Like") }, onClick = { haptic(true); menu = false; model.like(episode.id) })
                        if (compact && BrinkPublisherVideo.canDownload(episode)) {
                            val download = state.downloads[episode.id]
                            val needsDownload = download == null || download.status == DownloadManager.STATUS_FAILED
                            val downloaded = download?.status == DownloadManager.STATUS_SUCCESSFUL
                            DropdownMenuItem(text = { Text(when {
                                downloaded -> "Remove download"
                                needsDownload -> "Download"
                                else -> "Cancel download"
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
            if (!selecting) MaterialTheme(colorScheme = actionColors) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrinkEpisodeButtons(episode, state, model, play, showQueue = !compact,
                        height = if (compact) 48.dp else 56.dp, showDownload = !compact)
                    if (episode.id in state.completed) Text(stringResource(R.string.brink_ui_played_900b1e),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    val control = lerp(colors.primaryContainer, Color.White, .45f)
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
    metadata: String? = null,
    isNew: Boolean = false,
    enabled: Boolean = true,
    artworkColors: ColorScheme? = null,
    trailing: @Composable () -> Unit,
    footer: @Composable () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    val outer = MaterialTheme.colorScheme
    // Light mode tints the card with the cover's pastel; dark mode keeps the neutral container.
    val tinted = artworkColors?.takeUnless { LocalBrinkDarkTheme.current }
    val container by animateColorAsState(tinted?.background ?: outer.surfaceContainerLow, label = "feedCardTint")
    Card(onClick = onOpen, enabled = enabled, shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = container,
            contentColor = tinted?.onBackground ?: contentColorFor(outer.surfaceContainerLow))) {
      MaterialTheme(colorScheme = tinted ?: outer) {
        val largeType = LocalDensity.current.fontScale >= 1.4f
        Column(Modifier.padding(horizontal = BrinkSpacing.large, vertical = if (compact) BrinkSpacing.medium else BrinkSpacing.large),
            verticalArrangement = Arrangement.spacedBy(if (compact) BrinkSpacing.medium else BrinkSpacing.large)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                Cover(episode.artwork, size = if (compact) 48.dp else 64.dp, cornerRadius = if (compact) 12.dp else 20.dp,
                    artworkUrl = brinkEpisodeArtwork(episode, surface), onClick = onShow, sampleColorsFromImage = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                    val showLink = if (onShow == null) Modifier else Modifier.clickable { feedback(BrinkHaptic.Press); onShow() }
                    Text(episode.showTitle, showLink, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(episode.title, style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = if (largeType) 3 else 2, overflow = TextOverflow.Ellipsis)
                    if (metadata != null) Text(metadata, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (isNew) Text(stringResource(R.string.brink_label_new), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
                }
                // Menus and the trailing control keep the app's own scheme.
                MaterialTheme(colorScheme = outer) { trailing() }
            }
            if (!compact && episode.description.isNotBlank()) Text(episode.description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            EpisodeListeningProgress(episode, state)
            footer()
        }
      }
    }
}

