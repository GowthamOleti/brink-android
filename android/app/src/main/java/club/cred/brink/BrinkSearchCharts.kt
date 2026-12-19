@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)

package club.cred.brink

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalMultiBrowseCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.Collator
import java.text.NumberFormat

internal data class BrinkChartShelf(val rows: List<BrinkRankedShow>, val failed: Boolean = false)

internal fun brinkToggleDiscoverGenre(selected: Int?, genre: Int?): Int? =
    genre.takeUnless { it == selected }

internal fun brinkDistinctDiscoverRows(rows: List<BrinkRankedShow>): List<BrinkRankedShow> {
    val ids = HashSet<String>()
    val feeds = HashSet<String>()
    return rows.filter { row ->
        val show = row.show
        val feed = show.feedUrl.trim()
        if (show.id in ids || (feed.isNotEmpty() && feed in feeds)) false
        else {
            ids.add(show.id)
            if (feed.isNotEmpty()) feeds.add(feed)
            true
        }
    }
}

@Composable
internal fun rememberBrinkLikedChartGenres(state: BrinkState, model: BrinkViewModel, active: Boolean): Map<Int, Int> {
    val liked = state.liked
    val shows = state.shows
    val counts = remember(model, liked, shows, state.catalogVersion, state.restoring) {
        mutableStateOf<Map<Int, Int>?>(null)
    }
    LaunchedEffect(counts, active) {
        if (!active || liked.isEmpty() || counts.value != null) return@LaunchedEffect
        try {
            counts.value = model.readCatalog { app, check ->
                BrinkPodcastCharts.likedGenreCounts(shows, BrinkCatalogStore.episodeShowIds(app, liked, check), check)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Profile interests still work while a catalog read is interrupted.
        }
    }
    return counts.value.orEmpty()
}

@Composable
internal fun rememberBrinkSearchCharts(
    model: BrinkViewModel,
    region: String,
    genres: List<Int?>,
    active: Boolean,
    offline: Boolean,
    refresh: Int,
): Map<Int?, BrinkChartShelf> {
    // Seed from the in-memory chart cache in the first frame. Starting empty showed skeletons on every return to
    // Discover, so its list had nothing to restore the scroll position onto.
    val shelves = remember(model, region) {
        mutableStateMapOf<Int?, BrinkChartShelf>().apply {
            genres.forEach { genre ->
                model.cachedPodcastChart(region, genre)?.let { put(genre, BrinkChartShelf(it)) }
            }
        }
    }
    val requests = remember(model) { Semaphore(2) }

    suspend fun load(genre: Int?) {
        if (shelves[genre] == null) {
            model.cachedPodcastChart(region, genre)?.let { shelves[genre] = BrinkChartShelf(it) }
        }
        if (offline) return
        val previous = shelves[genre]
        val shelf = try {
            BrinkChartShelf(requests.withPermit { model.podcastChart(region, genre) })
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            BrinkChartShelf(previous?.rows.orEmpty(), failed = true)
        }
        currentCoroutineContext().ensureActive()
        shelves[genre] = shelf
    }

    // A selection change starts and cancels only that genre's job. Keep results for deselected genres so
    // tapping them again can use the same region and refresh without restarting any network requests.
    val loaded = remember(shelves, active, offline, refresh) { mutableSetOf<Int?>() }
    for (genre in genres) key(genre) {
        LaunchedEffect(shelves, active, offline, refresh) {
            if (active && genre !in loaded) {
                load(genre)
                loaded.add(genre)
            }
        }
    }
    return shelves
}

/*
 * Discover follows the Pocket Casts Android discover feed (Automattic/pocket-casts-android, modules/features/discover,
 * revision 0ee9651d): search pill and category pills, a featured pager, a paged four-row "small list", 160 dp
 * "large list" tiles with a follow button on the artwork, a category page of ranked cards over the remaining shows,
 * and a change-region footer. Guest lists (curated collections) are left out. Built here with M3 Expressive parts.
 */

/** What every Discover row needs to open, follow and mark a chart show. */
internal class BrinkDiscoverActions(
    val open: (Show) -> Unit,
    val follow: (Show) -> Unit,
    val followed: (Show) -> Boolean,
    /** The long-press preview's Unfollow and Share; left out of the menu when null. */
    val unfollow: ((Show) -> Unit)? = null,
    val share: ((Show) -> Unit)? = null,
    /** Opens a directory episode's page (trending episodes). */
    val openEpisode: ((BrinkRemoteEpisode) -> Unit)? = null,
    val playEpisode: ((BrinkRemoteEpisode) -> Unit)? = null,
    val isEpisodePlaying: (BrinkRemoteEpisode) -> Boolean = { false },
)

private const val FeaturedCount = 5
private const val SmallListPageSize = 4
private const val MostPopularCount = 5

internal fun LazyListScope.brinkSearchCharts(
    region: String,
    selectedRegion: String,
    pills: List<BrinkChartCategory>,
    shelfCategories: List<BrinkChartCategory>,
    selected: BrinkChartCategory?,
    shelves: Map<Int?, BrinkChartShelf>,
    offline: Boolean,
    actions: BrinkDiscoverActions,
    onCategory: (BrinkChartCategory?) -> Unit,
    onAllCategories: () -> Unit,
    onCategoryChart: (BrinkChartCategory) -> Unit,
    onNetwork: (String) -> Unit,
    onAllNetworks: () -> Unit,
    onRegion: (String) -> Unit,
    retry: () -> Unit,
) {
    item(key = "discover-pills", contentType = "pills") { BrinkDiscoverPills(pills, selected, onCategory, onAllCategories) }
    val visibleGenres = if (selected == null) listOf<Int?>(null) + shelfCategories.map { it.genre } else listOf(selected.genre)
    val hasCharts = visibleGenres.any { shelves[it]?.rows?.isNotEmpty() == true }
    if (offline) item(key = "chart-offline") {
        BrinkOfflineState(stringResource(if (hasCharts) R.string.brink_empty_offline_saved_results
            else R.string.brink_empty_offline_search), hasContent = hasCharts)
    }
    if (selected != null) {
        brinkDiscoverCategoryPage(region, selected, shelves[selected.genre], offline, actions, retry, onCategory)
        return
    }
    val trending = shelves[null]
    val trendingRows = trending?.rows.orEmpty()
    if (trendingRows.isNotEmpty() || !offline && trending == null) {
        item(key = "featured:$region", contentType = "featured") {
            Column {
                BrinkDiscoverHeading(stringResource(R.string.brink_discover_trending))
                BrinkDiscoverHandoff(trending == null, { BrinkRankedCardSkeleton(featuredShowInfoHeight() + BrinkSpacing.space200 * 2) }) {
                    BrinkDiscoverFeatured(trendingRows.take(FeaturedCount), actions)
                }
            }
        }
        val pages = trendingRows.drop(FeaturedCount).chunked(SmallListPageSize)
        if (trending == null || pages.isNotEmpty()) item(key = "trending:$region", contentType = "small-list") {
            Column {
                BrinkDiscoverHandoff(trending == null, { BrinkDiscoverRowSkeletons(SmallListPageSize) }) {
                    BrinkDiscoverSmallList(pages, actions)
                }
            }
        }
    }
    if (!offline && trending != null && (trending.failed || trendingRows.isEmpty())) item(key = "chart-unavailable") {
        BrinkChartStatus(if (trending.failed) R.string.brink_ui_online_results_unavailable_d85aa9 else R.string.brink_empty_discover, retry)
    }
    if (actions.openEpisode != null && (trendingRows.isNotEmpty() || trending == null && !offline)) item(key = "trending-episodes:$region", contentType = "trending-episodes") {
        BrinkDiscoverTrendingEpisodes(region, null, trendingRows, offline, actions, stringResource(R.string.brink_p15_trending_episodes),
            stringResource(R.string.brink_p15_trending_episodes_subtitle, BrinkRegions.label(region)))
    }
    item(key = "networks", contentType = "networks") { BrinkDiscoverNetworks(onNetwork, onAllNetworks) }
    item(key = "editors-choice", contentType = "editors-choice") { BrinkDiscoverEditorsChoice(offline, actions) }
    for (category in shelfCategories) {
        val shelf = shelves[category.genre]
        if (shelf?.rows?.isNotEmpty() != true && (offline || shelf != null)) continue
        item(key = "chart:$region:${category.genre}", contentType = "large-list") {
            Column(Modifier.padding(top = BrinkSpacing.space400)) {
                BrinkDiscoverHeading(stringResource(R.string.brink_onboarding_top_chart, brinkUiLabel(category.name)),
                    onShowAll = { onCategoryChart(category) })
                BrinkDiscoverHandoff(shelf == null, { BrinkLargeListSkeleton() }) {
                    BrinkDiscoverLargeList(shelf?.rows.orEmpty(), actions)
                }
            }
        }
    }
    if (!offline && shelfCategories.any { shelves[it.genre]?.failed == true }) item(key = "category-charts-unavailable") {
        BrinkChartStatus(R.string.brink_ui_online_results_unavailable_d85aa9, retry)
    }
    item(key = "change-region", contentType = "region") { BrinkDiscoverRegion(region, selectedRegion, onRegion) }
}

@Composable
private fun genreDescription(category: BrinkChartCategory, region: String): String = when (category.genre) {
    1318 -> stringResource(R.string.brink_genre_tech)
    1402 -> stringResource(R.string.brink_genre_design)
    1491 -> stringResource(R.string.brink_genre_management)
    1488 -> stringResource(R.string.brink_genre_crime)
    1321 -> stringResource(R.string.brink_genre_business)
    1533 -> stringResource(R.string.brink_genre_science)
    1412 -> stringResource(R.string.brink_genre_investing)
    1527 -> stringResource(R.string.brink_genre_politics)
    1489 -> stringResource(R.string.brink_genre_news)
    1512 -> stringResource(R.string.brink_genre_health)
    1545 -> stringResource(R.string.brink_genre_sports)
    1309 -> stringResource(R.string.brink_genre_film)
    1303 -> stringResource(R.string.brink_genre_comedy)
    1509 -> stringResource(R.string.brink_genre_gaming)
    1487 -> stringResource(R.string.brink_genre_history)
    1310 -> stringResource(R.string.brink_genre_music)
    1324 -> stringResource(R.string.brink_genre_culture)
    else -> stringResource(R.string.brink_genre_description, brinkUiLabel(category.name), BrinkRegions.label(region))
}

@Composable
internal fun BrinkShowsForYou(categories: List<BrinkChartCategory>, state: BrinkState, model: BrinkViewModel,
    openGenre: (Int) -> Unit, afterShelf: Boolean) {
    val region = state.librarySettings.storefront()
    val exclusions = remember(state.shows, state.followed) { BrinkHomeExclusions(state.shows, state.followed) }
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    val constrained = rememberBrinkDeviceProfile().constrained
    val charts = rememberBrinkSearchCharts(model, region, categories.map { it.genre }, true, offline, 0)
    Column(Modifier.padding(top = if (afterShelf) BrinkSpacing.space500 else BrinkSpacing.space0)) {
        Text(stringResource(R.string.brink_shows_for_you),
            Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space100)
                .semantics { heading() }, style = MaterialTheme.typography.brinkEditorialChapter)
        val list = rememberLazyListState()
        LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list),
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            itemsIndexed(categories, key = { _, category -> category.genre }) { index, category ->
                val shelf = charts[category.genre]
                val covers = remember(shelf, exclusions) {
                    exclusions.recommendations(shelf?.rows.orEmpty()).take(3).map { BrinkFolderCover(it.show.artwork, it.show.artworkUrl) }
                }
                BrinkFolderTile(brinkUiLabel(category.name), "", covers, constrained,
                    { openGenre(category.genre) }, Modifier.width(156.dp), accent = brinkPastelAccent(index))
            }
        }
    }
}

private data class GlobalGenreGrid(
    val rows: List<BrinkRankedShow>,
    val loading: Boolean,
    val hasMore: Boolean,
    val failed: Boolean,
    val next: () -> Unit,
)

@Composable
private fun rememberGlobalGenreGrid(model: BrinkViewModel, region: String, genre: Int,
    local: BrinkChartShelf?, exclusions: BrinkHomeExclusions, offline: Boolean, refresh: Int): GlobalGenreGrid {
    val markets = remember(region) { BrinkPodcastCharts.globalMarkets(region) }
    val step = BrinkPodcastCharts.MarketsPerPage
    var count by rememberSaveable(region, genre) { mutableIntStateOf(minOf(step, markets.size)) }
    val shelves = remember(model, region, genre) {
        mutableStateMapOf<String, BrinkChartShelf>().apply {
            markets.drop(1).forEach { market ->
                model.cachedPodcastChart(market, genre)?.let { put(market, BrinkChartShelf(it)) }
            }
        }
    }
    val visible = markets.take(count)
    val requests = remember(model) { Semaphore(2) }
    // Revalidate cached previews once per visit. Only retry failed markets on refresh or reconnect.
    val checked = remember(model, region, genre, offline, refresh) { mutableStateMapOf<String, Boolean>() }
    LaunchedEffect(shelves, count, offline, refresh) {
        if (offline) return@LaunchedEffect
        for (page in visible.chunked(step)) {
            val pending = page.filter { it != region && it !in checked }
            if (pending.isEmpty()) continue
            val results = coroutineScope {
                pending.map { market ->
                    async {
                        val shelf = try {
                            BrinkChartShelf(requests.withPermit { model.podcastChart(market, genre) })
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            BrinkChartShelf(shelves[market]?.rows.orEmpty(), failed = true)
                        }
                        market to shelf
                    }
                }.awaitAll()
            }
            shelves.putAll(results)
            pending.forEach { checked[it] = true }
        }
    }
    val sources = visible.map { if (it == region) local else shelves[it] }
    val loading = !offline && (local == null || visible.any { it != region && it !in checked })
    val failed = sources.any { it?.failed == true }
    val merged by produceState<Pair<List<BrinkChartShelf?>, List<BrinkRankedShow>>?>(null, sources, exclusions) {
        value = withContext(Dispatchers.Default) {
            sources to BrinkPodcastCharts.globalShows(sources.map { it?.rows.orEmpty() }, exclusions)
        }
    }
    return GlobalGenreGrid(merged?.second.orEmpty(), loading || merged?.first != sources, count < markets.size, failed) {
        count = minOf(count + step, markets.size)
    }
}

@Composable
internal fun BrinkCategoryChartPage(category: BrinkChartCategory, region: String, model: BrinkViewModel,
    actions: BrinkDiscoverActions, back: () -> Unit, home: BrinkState? = null) {
    val fromHome = home != null
    val exclusions = home?.let { remember(it.shows, it.followed) { BrinkHomeExclusions(it.shows, it.followed) } }
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    var refresh by remember(region, category.genre) { mutableIntStateOf(0) }
    val shelf = rememberBrinkSearchCharts(model, region, listOf(category.genre), active = true,
        offline = offline, refresh = refresh)[category.genre]
    val localRows = remember(shelf, exclusions) {
        val chart = shelf?.rows.orEmpty()
        brinkDistinctDiscoverRows(exclusions?.recommendations(chart) ?: chart)
    }
    val global = exclusions?.let {
        rememberGlobalGenreGrid(model, region, category.genre, shelf, it, offline, refresh)
    }
    val rows = global?.rows ?: localRows
    val title = if (fromHome) brinkUiLabel(category.name) else stringResource(R.string.brink_onboarding_top_chart, brinkUiLabel(category.name))
    BrinkPushedPage(title, back, showBar = !fromHome, pinTopInset = true, large = true) { modifier ->
        // Give the episode rail the whole viewport. Only the grid cells and text need gutters.
        val gutter = if (fromHome) BrinkSpacing.space200 else BrinkSpacing.space0
        LazyVerticalGrid(columns = GridCells.Adaptive(136.dp + gutter * 2), modifier = modifier.fillMaxWidth(),
            contentPadding = brinkPageContentPadding(horizontal = if (fromHome) BrinkSpacing.space0 else BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(if (fromHome) BrinkSpacing.space0 else BrinkSpacing.space150),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            if (fromHome) {
                item(key = "genre", span = { GridItemSpan(maxLineSpan) }) {
                    Column(Modifier.fillMaxWidth()) {
                        Box(Modifier.padding(start = BrinkSpacing.space100)) { BrinkPageBack(back) }
                        BrinkGenreHeading(category, title)
                    }
                }
                item(key = "description", span = { GridItemSpan(maxLineSpan) }) {
                    Text(genreDescription(category, region), Modifier.padding(horizontal = gutter),
                        style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                item(key = "trending", span = { GridItemSpan(maxLineSpan) }) {
                    BrinkDiscoverTrendingEpisodes(region, category.genre, localRows, offline, actions,
                        stringResource(R.string.brink_p15_trending_episodes), null, exclusions)
                }
                item(key = "shows", span = { GridItemSpan(maxLineSpan) }) {
                    Text(stringResource(R.string.brink_global_genre_shows), Modifier.padding(horizontal = gutter).semantics { heading() },
                        style = MaterialTheme.typography.brinkEditorialChapter)
                }
            }
            if (offline) item(key = "offline", span = { GridItemSpan(maxLineSpan) }) {
                BrinkOfflineState(stringResource(if (rows.isEmpty()) R.string.brink_empty_offline_search
                    else R.string.brink_empty_offline_saved_results), hasContent = rows.isNotEmpty())
            }
            if (!offline && global == null && shelf == null) items(6) {
                BrinkSkeletonBlock(Modifier.padding(horizontal = gutter).fillMaxWidth().aspectRatio(1f), MaterialTheme.shapes.large, artwork = true)
            }
            items(rows, key = { it.show.id }, contentType = { "chart-show" }) { row ->
                Box(Modifier.padding(horizontal = gutter)) {
                    BrinkDiscoverTile(row.show, actions, grid = true)
                }
            }
            val failed = global?.failed ?: (shelf?.failed == true)
            if (!offline && global != null && (global.loading || global.hasMore && !(failed && rows.isEmpty()))) {
                item(key = "more-markets", span = { GridItemSpan(maxLineSpan) }) {
                    if (!global.loading) LaunchedEffect(global.rows.size, global.hasMore) { global.next() }
                    Box(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            } else if (!offline && (global != null || shelf != null) && (failed || rows.isEmpty())) {
                item(key = "unavailable", span = { GridItemSpan(maxLineSpan) }) {
                    BrinkChartStatus(if (failed) R.string.brink_ui_online_results_unavailable_d85aa9
                        else R.string.brink_empty_discover) { refresh++ }
                }
            }
        }
    }
}

private fun LazyListScope.brinkDiscoverCategoryPage(
    region: String, category: BrinkChartCategory, shelf: BrinkChartShelf?, offline: Boolean,
    actions: BrinkDiscoverActions, retry: () -> Unit, onCategory: (BrinkChartCategory?) -> Unit,
) {
    val rows = brinkDistinctDiscoverRows(shelf?.rows.orEmpty())
    // iPhone's "Explore <Category>": recent episodes from the category chart, the chart, then narrower topics.
    item(key = "explore:${category.genre}", contentType = "explore-header") {
        Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Text(stringResource(R.string.brink_p15_explore_category, brinkUiLabel(category.name)), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium.brinkDiscoverDisplay())
            Text(stringResource(R.string.brink_p15_explore_category_body, BrinkRegions.label(region)),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (actions.openEpisode != null) item(key = "category-episodes:$region:${category.genre}", contentType = "trending-episodes") {
        BrinkDiscoverTrendingEpisodes(region, category.genre, rows, offline, actions,
            stringResource(R.string.brink_p15_category_episodes, brinkUiLabel(category.name)), null)
    }
    if (rows.isNotEmpty() || !offline && shelf == null) item(key = "popular:$region:${category.genre}", contentType = "most-popular") {
        Column(Modifier.padding(top = BrinkSpacing.space300)) {
            BrinkDiscoverHeading(stringResource(R.string.brink_discover_most_popular, brinkUiLabel(category.name)),
                large = true)
            BrinkDiscoverHandoff(shelf == null, { BrinkRankedCardSkeleton() }) {
                BrinkDiscoverMostPopular(rows.take(MostPopularCount), actions)
            }
        }
    }
    if (shelf == null && !offline) item(key = "remaining-loading:${category.genre}") { BrinkDiscoverRowSkeletons(6) }
    val remaining = rows.drop(MostPopularCount)
    itemsIndexed(remaining, key = { _, row -> "remaining:${category.genre}:${row.show.id}" }, contentType = { _, _ -> "ranked-row" }) { index, row ->
        val format = rememberRankFormat()
        BrinkDiscoverRankedRow(row, format.format(row.rank), actions, Modifier
            .padding(horizontal = BrinkSpacing.space200).padding(top = if (index == 0) BrinkSpacing.space0 else BrinkSpacing.space25)
            .clip(brinkSegmentShape(index, remaining.size)).background(MaterialTheme.colorScheme.surfaceContainer))
    }
    if (!offline && shelf != null && (shelf.failed || rows.isEmpty())) item(key = "category-unavailable:${category.genre}") {
        BrinkChartStatus(if (shelf.failed) R.string.brink_ui_online_results_unavailable_d85aa9 else R.string.brink_empty_discover, retry)
    }
    val narrower = BrinkPodcastCharts.subcategoriesOf(category.genre)
    if (narrower.isNotEmpty()) item(key = "narrower:${category.genre}", contentType = "narrower-topics") {
        BrinkDiscoverNarrowerTopics(narrower, onCategory)
    }
}

@Composable
private fun BrinkDiscoverPills(
    pills: List<BrinkChartCategory>, selected: BrinkChartCategory?,
    onCategory: (BrinkChartCategory?) -> Unit, onAllCategories: () -> Unit,
) {
    val visible = remember(pills, selected) { (listOfNotNull(selected) + pills).distinctBy(BrinkChartCategory::genre) }
    LazyRow(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space300),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically) {
        if (selected != null) item(key = "clear") {
            val label = stringResource(R.string.brink_discover_clear_category)
            FilledTonalIconButton(onClick = { onCategory(null) }, shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(40.dp).semantics { contentDescription = label }) {
                Icon(BrinkSymbols.Close, null, Modifier.size(20.dp))
            }
        }
        item(key = "all") {
            BrinkActionPill(onClick = onAllCategories, label = { Text(stringResource(R.string.brink_design_all_categories)) },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                trailingIcon = { Icon(BrinkSymbols.KeyboardArrowDown, null, Modifier.size(18.dp)) })
        }
        items(visible, key = { "pill:${it.genre}" }) { category ->
            BrinkFilterPill(selected = category.genre == selected?.genre, onClick = { onCategory(category) },
                label = { Text(brinkUiLabel(category.name)) })
        }
    }
}

@Composable
private fun BrinkDiscoverHeading(title: String, subtitle: String? = null, large: Boolean = false,
    eyebrow: String? = null, onShowAll: (() -> Unit)? = null) {
    val locale = LocalConfiguration.current.locales[0]
    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space200,
        end = BrinkSpacing.space200,
        bottom = if (onShowAll == null) BrinkSpacing.space200 else BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            if (!eyebrow.isNullOrBlank()) Text(eyebrow.uppercase(locale),
                style = MaterialTheme.typography.brinkEditorialEyebrow,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(title, Modifier.semantics { heading() },
                style = if (large) MaterialTheme.typography.brinkEditorialChapter else MaterialTheme.typography.titleLarge.brinkDiscoverDisplay(),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (onShowAll != null) FilledTonalButton(
            onClick = onShowAll,
            shapes = ButtonDefaults.shapes(),
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space50),
            modifier = Modifier.heightIn(min = 36.dp),
        ) {
            Text(stringResource(R.string.brink_discover_show_all), style = MaterialTheme.typography.labelMediumEmphasized)
        }
    }
}

/** Animate only the first loading handoff; constrained phones swap without a crossfade. */
@Composable
private fun BrinkDiscoverHandoff(loading: Boolean, placeholder: @Composable () -> Unit, content: @Composable () -> Unit) {
    val body: @Composable (Boolean) -> Unit = { waiting ->
        if (waiting) Box(Modifier.semantics { if (!loading) hideFromAccessibility() }) { placeholder() } else content()
    }
    if (rememberBrinkDeviceProfile().constrained) body(loading)
    else Crossfade(loading, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(), label = "Discover loading", content = body)
}

/**
 * Follow toggle: the M3E toggle shape morphs from round to square once followed; tapping a followed show opens it.
 * Followed keeps the same soft fill, so a shelf of followed shows reads as quiet ticks rather than black blocks.
 */
@Composable
internal fun BrinkDiscoverFollow(show: Show, actions: BrinkDiscoverActions, modifier: Modifier = Modifier, size: Dp = 40.dp,
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh) {
    val followed = actions.followed(show)
    val feedback = LocalBrinkFeedback.current
    val label = if (followed) stringResource(R.string.brink_ui_following_344b42) else stringResource(R.string.brink_ui_follow_641d1e)
    val ink = BrinkArtworkTones.ink(containerColor)
    FilledTonalIconToggleButton(checked = followed,
        onCheckedChange = {
            if (followed) { feedback(BrinkHaptic.Press); actions.open(show) }
            else { feedback(BrinkHaptic.Confirm); actions.follow(show) }
        },
        shapes = IconButtonDefaults.toggleableShapes(),
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(containerColor = containerColor, contentColor = ink,
            checkedContainerColor = containerColor, checkedContentColor = ink.copy(alpha = .72f)),
        modifier = modifier.size(size).semantics { contentDescription = "$label, ${show.title}" }) {
        Icon(if (followed) BrinkSymbols.Check else BrinkSymbols.Add, null, Modifier.size(size * .5f))
    }
}

@Composable
private fun brinkDiscoverCardColors(show: Show): Pair<Color, Color> {
    val sampled = rememberInboxButtonColors(show.artwork, show.artworkUrl)
    val soft = remember(sampled) { brinkSoftPastelColors(sampled) }
    return if (LocalBrinkDarkTheme.current) MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface
        else soft.primaryContainer to soft.onPrimaryContainer
}

/** A soft control fill deepened against its card, so tonal buttons and chips still read on pastel. */
@Composable
private fun rememberDiscoverControl(container: Color, ink: Color): Color = remember(container, ink) {
    BrinkArtworkTones.separated(ink.copy(alpha = .08f).compositeOver(container), container, ink)
}

private val RankedCardArtwork = 100.dp

private val FeaturedTitleLineHeight = 24.sp

// Reserve the same two title lines, publisher line and Follow control on every page.
@Composable
private fun featuredShowInfoHeight(): Dp = with(LocalDensity.current) {
    val publisher = MaterialTheme.typography.bodyMedium.lineHeight.toDp()
    val button = maxOf(48.dp, MaterialTheme.typography.labelLarge.lineHeight.toDp() + BrinkSpacing.space200)
    FeaturedTitleLineHeight.toDp() * 2 + publisher + button + BrinkSpacing.space200
}

/**
 * Featured pager: the top five of the trending chart, one ranked card per page with a peek of the next and page
 * dots. Trending carries on below from rank six.
 */
@Composable
private fun BrinkDiscoverFeatured(rows: List<BrinkRankedShow>, actions: BrinkDiscoverActions) {
    if (rows.isEmpty()) return
    val pager = rememberPagerState { rows.size }
    val format = rememberRankFormat()
    Column(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space300), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        HorizontalPager(pager, Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            pageSpacing = BrinkSpacing.space200, key = { rows[it].show.id }) { page ->
            val row = rows[page]
            val swatch = rememberCoverSwatch(row.show.artwork, row.show.artworkUrl)
            val dominant = swatch?.let(BrinkArtworkTones::carouselBackground)
            val surface = if (swatch != null && dominant != null) lerp(dominant, swatch.background, .38f)
                else MaterialTheme.colorScheme.surfaceContainerHigh
            val rankText = format.format(row.rank)
            BrinkRankedRow(rankText, brinkRankWidth(row.rank), dominant, Modifier.fillMaxWidth()) {
                BrinkFeaturedShowCard(row, actions, surface, active = pager.currentPage == page,
                    modifier = Modifier.weight(1f).semantics { stateDescription = "#$rankText" })
            }
        }
        if (rows.size > 1) BrinkPagerDots(pager)
    }
}

@Composable
private fun BrinkFeaturedShowCard(row: BrinkRankedShow, actions: BrinkDiscoverActions, surface: Color,
    active: Boolean, modifier: Modifier) {
    val show = row.show
    val ink = BrinkArtworkTones.ink(surface)
    val shape = MaterialTheme.shapes.extraLarge
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    var preview by remember { mutableStateOf(false) }
    Surface(modifier.clip(shape).brinkDiscoverPress(show, actions) { preview = true },
        shape = shape, color = surface, contentColor = ink,
        border = if (active && decorative) BorderStroke(1.dp, ink.copy(alpha = .12f)) else null) {
        BrinkDiscoverPreviewMenu(show, actions, preview) { preview = false }
        BoxWithConstraints(Modifier.fillMaxWidth(),
            contentAlignment = Alignment.CenterStart) {
            val stacked = maxWidth < 230.dp || LocalDensity.current.fontScale >= 1.5f
            val infoHeight = featuredShowInfoHeight()
            val side = if (stacked) 88.dp else (maxWidth * .36f).coerceIn(80.dp, minOf(infoHeight, 136.dp))
            val art: @Composable () -> Unit = {
                Cover(show.artwork, Modifier.brinkSharedShowArtwork(show.id), size = side, artworkUrl = show.artworkUrl, cornerRadius = 16.dp,
                    sampleColorsFromImage = true)
            }
            if (stacked) {
                Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    art()
                    BrinkFeaturedShowInfo(show, actions, surface, ink, Modifier.fillMaxWidth().height(infoHeight))
                }
            } else {
                Row(Modifier.fillMaxWidth().padding(BrinkSpacing.space200),
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically) {
                    art()
                    BrinkFeaturedShowInfo(show, actions, surface, ink, Modifier.weight(1f).height(infoHeight))
                }
            }
        }
    }
}

@Composable
private fun BrinkFeaturedShowInfo(show: Show, actions: BrinkDiscoverActions, surface: Color, ink: Color,
    modifier: Modifier) {
    val feedback = LocalBrinkFeedback.current
    val followed = actions.followed(show)
    val fill = lerp(surface, Color.White, .52f)
    val label = stringResource(if (followed) R.string.brink_ui_following_344b42 else R.string.brink_ui_follow_641d1e)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        Text(show.title, style = MaterialTheme.typography.titleLarge.copy(
            fontSize = 19.sp, lineHeight = FeaturedTitleLineHeight),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.weight(1f))
        FilledTonalToggleButton(checked = followed, onCheckedChange = {
            if (followed) { feedback(BrinkHaptic.Press); actions.open(show) }
            else { feedback(BrinkHaptic.Confirm); actions.follow(show) }
        }, shapes = FilledTonalToggleButtonDefaults.shapesFor(40.dp),
            colors = FilledTonalToggleButtonDefaults.colors(containerColor = fill,
                contentColor = BrinkArtworkTones.ink(fill), checkedContainerColor = fill,
                checkedContentColor = BrinkArtworkTones.ink(fill)),
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100),
            modifier = Modifier.semantics { contentDescription = "$label, ${show.title}" }) {
            Icon(if (followed) BrinkSymbols.Check else BrinkSymbols.Add, null, Modifier.size(20.dp))
            Spacer(Modifier.width(BrinkSpacing.space50))
            Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Small "#1" chip for the head of a category chart; part of the card's merged label. */
@Composable
private fun BrinkRankChip(label: String, container: Color, ink: Color) {
    Surface(shape = CircleShape, color = container, contentColor = ink) {
        Text(label, Modifier.padding(horizontal = BrinkSpacing.space100, vertical = BrinkSpacing.space25),
            style = MaterialTheme.typography.labelMediumEmphasized.copy(fontFeatureSettings = "tnum"), maxLines = 1)
    }
}

/** Ranked show card for a category's "Most popular" row: artwork, a rank chip over the title, follow at the trailing edge. */
@Composable
private fun BrinkDiscoverCard(show: Show, rankLabel: String?, actions: BrinkDiscoverActions, modifier: Modifier = Modifier) {
    val (container, ink) = brinkDiscoverCardColors(show)
    val feedback = LocalBrinkFeedback.current
    val control = rememberDiscoverControl(container, ink)
    var preview by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.extraLarge
    Surface(modifier = modifier.fillMaxWidth().height(RankedCardHeight).clip(shape)
        .brinkDiscoverPress(show, actions) { preview = true },
        shape = shape, color = container, contentColor = ink) {
        BrinkDiscoverPreviewMenu(show, actions, preview) { preview = false }
        Row(Modifier.fillMaxSize().padding(start = BrinkSpacing.space150, end = BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Cover(show.artwork, Modifier.brinkSharedShowArtwork(show.id), size = RankedCardArtwork, artworkUrl = show.artworkUrl, cornerRadius = 16.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                if (rankLabel != null) BrinkRankChip(rankLabel, control, ink)
                Text(show.title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodySmall,
                    color = ink.copy(alpha = .72f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BrinkDiscoverFollow(show, actions, containerColor = control)
        }
    }
}

@Composable
private fun BrinkPagerDots(pager: PagerState) {
    val constrained = rememberBrinkDeviceProfile().constrained
    Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space75), verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics { hideFromAccessibility() }) {
        repeat(pager.pageCount) { page ->
            val active = pager.currentPage == page
            val target = if (active) 20.dp else 6.dp
            val width = if (constrained) target else animateDpAsState(target, MaterialTheme.motionScheme.fastSpatialSpec(), label = "dot").value
            Box(Modifier.size(width, 6.dp).background(
                if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.outlineVariant, CircleShape))
        }
    }
}

@Composable
private fun rememberRankFormat(): NumberFormat {
    val locale = LocalConfiguration.current.locales[0]
    return remember(locale) { NumberFormat.getIntegerInstance(locale) }
}

/** Trending: pages of four ranked rows, each page an M3E segmented list group. */
@Composable
private fun BrinkDiscoverSmallList(pages: List<List<BrinkRankedShow>>, actions: BrinkDiscoverActions) {
    if (pages.isEmpty()) return
    val pager = rememberPagerState { pages.size }
    val format = rememberRankFormat()
    Column(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space100), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        HorizontalPager(pager, Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            pageSpacing = BrinkSpacing.space200, beyondViewportPageCount = 1, verticalAlignment = Alignment.Top) { page ->
            BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                pages[page].forEach { row -> BrinkDiscoverRankedRow(row, format.format(row.rank), actions) }
            }
        }
        if (pages.size > 1) BrinkPagerDots(pager)
    }
}

private fun brinkSegmentShape(index: Int, count: Int, outer: Dp = 24.dp, inner: Dp = 4.dp): RoundedCornerShape {
    val top = if (index == 0) outer else inner
    val bottom = if (index == count - 1) outer else inner
    return RoundedCornerShape(topStart = top, topEnd = top, bottomEnd = bottom, bottomStart = bottom)
}

/** Chart row: a plain tabular rank, artwork, title and publisher, and the follow toggle. */
@Composable
private fun BrinkDiscoverRankedRow(row: BrinkRankedShow, rankLabel: String, actions: BrinkDiscoverActions,
    modifier: Modifier = Modifier) {
    val show = row.show
    val scheme = MaterialTheme.colorScheme
    var preview by remember { mutableStateOf(false) }
    Box(modifier.fillMaxWidth()) {
    BrinkDiscoverPreviewMenu(show, actions, preview) { preview = false }
    Row(Modifier.fillMaxWidth().brinkDiscoverPress(show, actions) { preview = true }
        .padding(start = BrinkSpacing.space100, end = BrinkSpacing.space100, top = BrinkSpacing.space150, bottom = BrinkSpacing.space150),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Text(rankLabel, Modifier.widthIn(min = 28.dp).semantics { hideFromAccessibility() },
            style = MaterialTheme.typography.titleMediumEmphasized.copy(fontFeatureSettings = "tnum"),
            color = scheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1)
        Cover(show.artwork, size = 56.dp, artworkUrl = show.artworkUrl, cornerRadius = 12.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
            Text(show.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodySmall,
                color = scheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        BrinkDiscoverFollow(show, actions, containerColor = scheme.surfaceContainerHighest)
    }
    }
}

private val LargeTile = 156.dp

/** Category shelf: artwork tiles with the title, author and follow toggle beneath, never on the cover. */
@Composable
private fun BrinkDiscoverLargeList(rows: List<BrinkRankedShow>, actions: BrinkDiscoverActions) {
    if (!rememberBrinkDeviceProfile().constrained && rows.size >= 3) {
        val state = rememberCarouselState { rows.size }
        HorizontalMultiBrowseCarousel(
            state = state,
            preferredItemWidth = LargeTile,
            modifier = Modifier.fillMaxWidth(),
            itemSpacing = BrinkSpacing.space150,
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        ) { index ->
            BrinkDiscoverTile(rows[index].show, actions, grid = true,
                coverModifier = Modifier.maskClip(MaterialTheme.shapes.largeIncreased))
        }
        return
    }
    val list = rememberLazyListState()
    LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        items(rows, key = { it.show.id }) { row -> BrinkDiscoverTile(row.show, actions) }
    }
}

@Composable
internal fun BrinkDiscoverTile(show: Show, actions: BrinkDiscoverActions, grid: Boolean = false,
    coverModifier: Modifier = Modifier) {
    var preview by remember { mutableStateOf(false) }
    val tile = if (grid) Modifier.fillMaxWidth() else Modifier.width(LargeTile)
    Column(tile.clip(MaterialTheme.shapes.large).brinkDiscoverPress(show, actions) { preview = true }) {
        BrinkDiscoverPreviewMenu(show, actions, preview) { preview = false }
        val decodeSizePx = with(LocalDensity.current) { LargeTile.roundToPx().coerceIn(1, BrinkArtworkSizing.LIBRARY_BUCKET) }
        Cover(show.artwork, Modifier.brinkSharedShowArtwork(show.id).then(coverModifier).fillMaxWidth().aspectRatio(1f),
            size = LargeTile, artworkUrl = show.artworkUrl, cornerRadius = 20.dp,
            decodeSizePx = decodeSizePx)
        Row(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space100, start = BrinkSpacing.space50, bottom = BrinkSpacing.space50),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Column(Modifier.weight(1f)) {
                Text(show.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = if (grid) 2 else 1, overflow = TextOverflow.Ellipsis)
                if (!grid) Text(show.publisher.ifBlank { " " }, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            BrinkDiscoverFollow(show, actions, size = 36.dp)
        }
    }
}

/** Category page head: ranked cards, as Pocket Casts' "Most popular in" row. */
@Composable
private fun BrinkDiscoverMostPopular(rows: List<BrinkRankedShow>, actions: BrinkDiscoverActions) {
    val format = rememberRankFormat()
    val constrained = rememberBrinkDeviceProfile().constrained
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = (maxWidth - BrinkSpacing.space200 * 2 - BrinkSpacing.space300).coerceIn(200.dp, 400.dp)
        if (!constrained && rows.size >= 2) {
            val state = rememberCarouselState { rows.size }
            HorizontalMultiBrowseCarousel(
                state = state,
                preferredItemWidth = width,
                modifier = Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space300),
                itemSpacing = BrinkSpacing.space100,
                contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            ) { index ->
                val row = rows[index]
                BrinkDiscoverCard(row.show, "#" + format.format(row.rank), actions,
                    Modifier.fillMaxWidth().maskClip(MaterialTheme.shapes.extraLarge))
            }
        } else {
            val list = rememberLazyListState()
            LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list), modifier = Modifier.padding(bottom = BrinkSpacing.space300),
                contentPadding = PaddingValues(horizontal = BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                items(rows, key = { it.show.id }) { row ->
                    BrinkDiscoverCard(row.show, "#" + format.format(row.rank), actions, Modifier.width(width))
                }
            }
        }
    }
}

@Composable
private fun BrinkDiscoverRegion(region: String, selectedRegion: String, onRegion: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200).padding(top = BrinkSpacing.space200),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Text(stringResource(R.string.brink_discover_select_region), style = MaterialTheme.typography.titleSmall)
        Box {
            OutlinedButton(onClick = { feedback(BrinkHaptic.Press); expanded = true }, shapes = ButtonDefaults.shapes()) {
                Text(BrinkRegions.label(region))
                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                Icon(BrinkSymbols.ArrowDropDown, stringResource(R.string.brink_ui_discover_and_search_region_7c735e), Modifier.size(18.dp))
            }
            if (expanded) BrinkMoreMenu(expanded = true, onDismissRequest = { expanded = false }) {
                val countries = remember {
                    val collator = Collator.getInstance()
                    BrinkRegions.codes.sortedWith { a, b -> collator.compare(BrinkRegions.label(a), BrinkRegions.label(b)) }
                }
                (listOf("") + countries).forEachIndexed { index, code ->
                    BrinkMenuChoice(index, countries.size + 1, selectedRegion == code,
                        text = { Text(BrinkRegions.label(code)) },
                        onClick = { expanded = false; feedback(BrinkHaptic.Selection); onRegion(code) })
                }
            }
        }
    }
}

/** Pocket Casts' categories sheet: every main category, alphabetised for the current locale. */
@Composable
internal fun BrinkDiscoverCategoriesSheet(selected: Int?, onPick: (BrinkChartCategory) -> Unit, onDismiss: () -> Unit) {
    val labelled = BrinkPodcastCharts.mainCategories().map { it to brinkUiLabel(it.name) }
    val categories = remember(labelled) {
        val collator = Collator.getInstance()
        labelled.sortedWith { a, b -> collator.compare(a.second, b.second) }
    }
    BrinkBottomSheet(stringResource(R.string.brink_design_all_categories), onDismiss, headerIcon = BrinkSymbols.Interests) {
        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
            categories.forEach { (category, label) ->
                val checked = category.genre == selected
                ListItem(
                    modifier = Modifier.selectable(selected = checked, role = Role.RadioButton, onClick = { onPick(category) }),
                    trailingContent = {
                        RadioButton(checked, onClick = null, modifier = Modifier.clearAndSetSemantics { })
                    },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    content = { Text(label) },
                )
            }
        }
    }
}

@Composable
private fun BrinkChartStatus(message: Int, retry: () -> Unit) {
    EmptyCollection(stringResource(message), "", style = BrinkEmptyStyle.Search, compact = true) {
        BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), onClick = retry)
    }
}

@Composable
private fun BrinkRankedCardSkeleton(height: Dp = RankedCardHeight) {
    Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space400)) {
        BrinkSkeletonBlock(Modifier.fillMaxWidth().height(height), MaterialTheme.shapes.extraLarge)
    }
}

@Composable
private fun BrinkDiscoverRowSkeletons(count: Int) {
    Column(Modifier.brinkLoadingSemantics()) {
        repeat(count) {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                BrinkSkeletonBlock(Modifier.size(56.dp), RoundedCornerShape(12.dp), artwork = true)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
                    BrinkSkeletonLine(.7f, 14.dp); BrinkSkeletonLine(.4f, 12.dp)
                }
                BrinkSkeletonBlock(Modifier.size(40.dp))
            }
        }
    }
}

@Composable
private fun BrinkLargeListSkeleton() {
    LazyRow(Modifier.fillMaxWidth().brinkLoadingSemantics(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200), userScrollEnabled = false) {
        items(3) {
            Column(Modifier.width(LargeTile), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                BrinkSkeletonBlock(Modifier.size(LargeTile), RoundedCornerShape(20.dp), artwork = true)
                BrinkSkeletonBlock(Modifier.fillMaxWidth(.8f).height(14.dp), MaterialTheme.shapes.small)
            }
        }
    }
}

/** First-frame placeholder for the Discover tab: a ranked trending card over the small list. */
@Composable
internal fun BrinkChartShelfSkeleton(@Suppress("UNUSED_PARAMETER") ranked: Boolean) {
    Column { BrinkRankedCardSkeleton(); BrinkDiscoverRowSkeletons(SmallListPageSize) }
}

/** Tap opens; a long press opens iPhone's show preview menu (Open, Follow or Unfollow, Share). */
private fun Modifier.brinkDiscoverPress(show: Show, actions: BrinkDiscoverActions, preview: () -> Unit): Modifier = composed {
    val feedback = LocalBrinkFeedback.current
    combinedClickable(role = Role.Button, onClick = { feedback(BrinkHaptic.Selection); actions.open(show) },
        onLongClick = { feedback(BrinkHaptic.Press); preview() },
        onLongClickLabel = stringResource(R.string.brink_p15_discover_preview))
}

@Composable
private fun BrinkDiscoverPreviewMenu(show: Show, actions: BrinkDiscoverActions, expanded: Boolean, dismiss: () -> Unit) {
    if (!expanded) return
    val feedback = LocalBrinkFeedback.current
    BrinkMoreMenu(true, dismiss) {
        Text(show.title, Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100).widthIn(max = 260.dp),
            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        BrinkMoreItem(text = { Text(stringResource(R.string.brink_open_show)) }, leadingIcon = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
            onClick = { dismiss(); actions.open(show) })
        val followed = actions.followed(show)
        if (!followed) BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_follow_641d1e)) }, leadingIcon = { Icon(BrinkSymbols.Add, null) },
            onClick = { dismiss(); feedback(BrinkHaptic.Confirm); actions.follow(show) })
        else actions.unfollow?.let { unfollow ->
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_unfollow_e3a6fe)) }, leadingIcon = { Icon(BrinkSymbols.Close, null) },
                onClick = { dismiss(); feedback(BrinkHaptic.Press); unfollow(show) })
        }
        actions.share?.let { share ->
            if (BrinkLinkedPrivacy.canShareFeed(show.feedUrl)) BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_share_29887a)) },
                leadingIcon = { Icon(BrinkSymbols.Share, null) }, onClick = { dismiss(); share(show) })
        }
    }
}

/**
 * iPhone's "Trending Episodes": the newest episode of each chart show, ranked by Brink's chart-and-freshness score
 * ([BrinkDiscoverData.loadTrending]). Tapping a card opens the episode page; it starts nothing on its own.
 */
@Composable
private fun BrinkDiscoverTrendingEpisodes(region: String, genre: Int?, chart: List<BrinkRankedShow>, offline: Boolean,
    actions: BrinkDiscoverActions, title: String, subtitle: String?, exclusions: BrinkHomeExclusions? = null) {
    val open = actions.openEpisode ?: return
    val key = BrinkDiscoverData.trendingKey(region, genre, exclusions != null)
    val rail = BrinkDiscoverData.trending[key]
    val constrained = rememberBrinkDeviceProfile().constrained
    var retry by remember(key) { mutableIntStateOf(0) }
    LaunchedEffect(key, chart.firstOrNull()?.show?.id, offline, retry) {
        if (!offline) BrinkDiscoverData.loadTrending(region, genre, chart, constrained, force = retry > 0, home = exclusions != null)
    }
    val rows = remember(rail, chart, exclusions) {
        val episodes = rail?.rows.orEmpty()
        if (exclusions == null) episodes else {
            // Cached episodes may predate a follow or a chart refresh.
            val eligible = chart.mapNotNull { BrinkFeedIdentity.key(it.show.feedUrl) }.toSet()
            episodes.filter { BrinkFeedIdentity.key(it.feedUrl) in eligible && !exclusions.excludes(it.feedUrl) }
        }
    }
    // The chart's own skeleton covers its loading; with no chart there are no seeds, so nothing to wait for.
    if (rows.isEmpty() && chart.isEmpty()) return
    val waiting = rows.isEmpty() && !offline && (rail == null || rail.loading)
    if (rows.isEmpty() && !waiting && rail?.failed != true) return
    Column(Modifier.fillMaxWidth().padding(top = if (genre == null) BrinkSpacing.space300 else BrinkSpacing.space0)) {
        BrinkDiscoverHeading(title, subtitle)
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val available = (maxWidth - BrinkSpacing.space200 * 2).value
            val geometry = brinkChartPosterGeometry(available, LocalDensity.current.fontScale >= 1.6f)
            when {
                rows.isNotEmpty() -> {
                    val list = rememberLazyListState()
                    val format = rememberRankFormat()
                    LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list),
                        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                        itemsIndexed(rows, key = { _, row -> row.feedUrl + "|" + row.guid.ifBlank { row.audio } }) { index, row ->
                            BrinkDiscoverEpisodePoster(row, index + 1, format.format(index + 1), geometry, actions.isEpisodePlaying(row),
                                { open(row) }, actions.playEpisode?.let { play -> { play(row) } })
                        }
                    }
                }
                waiting -> Row(Modifier.padding(horizontal = BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    repeat(2) { BrinkDiscoverPosterSkeleton(geometry) }
                }
                else -> Surface(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200), shape = MaterialTheme.shapes.large,
                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Row(Modifier.padding(start = BrinkSpacing.space200, end = BrinkSpacing.space100, top = BrinkSpacing.space150, bottom = BrinkSpacing.space150),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                        Icon(BrinkSymbols.Headphones, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.brink_p15_episodes_unavailable), style = MaterialTheme.typography.titleSmall)
                            Text(stringResource(R.string.brink_p15_episodes_unavailable_body), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        FilledTonalButton(onClick = { retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                    }
                }
            }
        }
    }
}

/** iPhone's Editor's Choice: shows picked by Brink's editors (trybrink.app/api/editors-choice), the hero first. */
@Composable
private fun BrinkDiscoverEditorsChoice(offline: Boolean, actions: BrinkDiscoverActions) {
    val rail = BrinkDiscoverData.editorsChoice["all"]
    LaunchedEffect(offline) { if (!offline) BrinkDiscoverData.loadEditorsChoice() }
    val rows = rail?.rows.orEmpty()
    if (rows.isEmpty()) return
    Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space400)) {
        BrinkDiscoverHeading(stringResource(R.string.brink_p15_editors_choice), stringResource(R.string.brink_p15_editors_choice_subtitle))
        BrinkDiscoverCard(rows.first(), null, actions, Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space150))
        if (rows.size > 1) BrinkDiscoverLargeList(rows.drop(1).mapIndexed { index, show -> BrinkRankedShow(index + 2, show) }, actions)
    }
}

@Composable
private fun BrinkDiscoverNetworks(open: (String) -> Unit, onShowAll: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space400)) {
        BrinkDiscoverHeading(stringResource(R.string.brink_p15_networks), stringResource(R.string.brink_p15_networks_subtitle),
            onShowAll = onShowAll)
        val list = rememberLazyListState()
        LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            items(BrinkPodcastNetworks.all, key = { it.id }) { network ->
                BrinkNetworkTile(network, open, Modifier.width(LargeTile))
            }
        }
    }
}

/** The category page's narrower Apple genres; choosing one replaces the category. */
@Composable
private fun BrinkDiscoverNarrowerTopics(topics: List<BrinkChartCategory>, choose: (BrinkChartCategory) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space300)) {
        BrinkDiscoverHeading(stringResource(R.string.brink_p15_narrower_topics))
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            topics.forEach { topic ->
                BrinkActionPill(onClick = { feedback(BrinkHaptic.Selection); choose(topic) }, label = { Text(brinkUiLabel(topic.name)) },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh)
            }
        }
    }
}
