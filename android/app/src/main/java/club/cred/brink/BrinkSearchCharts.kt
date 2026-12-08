@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.Collator
import java.text.NumberFormat

internal data class BrinkChartShelf(val rows: List<BrinkRankedShow>, val failed: Boolean = false)

internal fun brinkToggleDiscoverGenre(selected: List<Int>, genre: Int?): ArrayList<Int> = when {
    genre == null -> arrayListOf()
    genre in selected -> ArrayList(selected.filterNot { it == genre })
    else -> ArrayList(selected + genre)
}

/** In a filtered view, a show is shown under its first selected category, in that chart's original order. */
internal fun brinkDistinctDiscoverShelves(categories: List<BrinkChartCategory>, shelves: Map<Int?, BrinkChartShelf>): Map<Int, BrinkChartShelf> {
    val ids = HashSet<String>()
    val feeds = HashSet<String>()
    return buildMap {
        for (category in categories) {
            val shelf = shelves[category.genre] ?: continue
            val rows = shelf.rows.filter { row ->
                val show = row.show
                val feed = show.feedUrl.trim()
                if (show.id in ids || (feed.isNotEmpty() && feed in feeds)) false
                else {
                    ids.add(show.id)
                    if (feed.isNotEmpty()) feeds.add(feed)
                    true
                }
            }
            put(category.genre, shelf.copy(rows = rows))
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
    categories: List<BrinkChartCategory>,
    active: Boolean,
    offline: Boolean,
    refresh: Int,
): Map<Int?, BrinkChartShelf> {
    // Seed from the in-memory chart cache in the first frame. Starting empty showed skeletons on every return to
    // Discover, so its list had nothing to restore the scroll position onto.
    val shelves = remember(model, region) {
        mutableStateMapOf<Int?, BrinkChartShelf>().apply {
            (listOf<Int?>(null) + categories.map(BrinkChartCategory::genre)).forEach { genre ->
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
    val genres = listOf<Int?>(null) + categories.map(BrinkChartCategory::genre)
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
)

private const val FeaturedCount = 5
private const val SmallListPageSize = 4
private const val MostPopularCount = 5

internal fun LazyListScope.brinkSearchCharts(
    region: String,
    selectedRegion: String,
    pills: List<BrinkChartCategory>,
    shelfCategories: List<BrinkChartCategory>,
    selected: List<BrinkChartCategory>,
    shelves: Map<Int?, BrinkChartShelf>,
    offline: Boolean,
    actions: BrinkDiscoverActions,
    onCategory: (BrinkChartCategory?) -> Unit,
    onAllCategories: () -> Unit,
    onRegion: (String) -> Unit,
    retry: () -> Unit,
) {
    item(key = "discover-pills", contentType = "pills") { BrinkDiscoverPills(pills, selected, onCategory, onAllCategories) }
    val visibleGenres = if (selected.isEmpty()) listOf<Int?>(null) + shelfCategories.map { it.genre } else selected.map { it.genre }
    val hasCharts = visibleGenres.any { shelves[it]?.rows?.isNotEmpty() == true }
    if (offline) item(key = "chart-offline") {
        BrinkOfflineState(stringResource(if (hasCharts) R.string.brink_empty_offline_saved_results
            else R.string.brink_empty_offline_search), hasContent = hasCharts)
    }
    if (selected.isNotEmpty()) {
        val distinct = brinkDistinctDiscoverShelves(selected, shelves)
        for (category in selected) {
            val shelf = distinct[category.genre]
            if (shelf?.rows?.isEmpty() == true && shelves[category.genre]?.rows?.isNotEmpty() == true && !shelf.failed) continue
            brinkDiscoverCategoryPage(region, category, shelf, offline, actions, retry)
        }
        return
    }
    val trending = shelves[null]
    val trendingRows = trending?.rows.orEmpty()
    if (trendingRows.isNotEmpty() || !offline && trending == null) {
        item(key = "featured:$region", contentType = "featured") {
            Column {
                BrinkDiscoverHeading(stringResource(R.string.brink_discover_trending))
                BrinkDiscoverHandoff(trending == null, { BrinkRankedCardSkeleton() }) {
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
    for (category in shelfCategories) {
        val shelf = shelves[category.genre]
        if (shelf?.rows?.isNotEmpty() != true && (offline || shelf != null)) continue
        item(key = "chart:$region:${category.genre}", contentType = "large-list") {
            Column(Modifier.padding(top = BrinkSpacing.space200)) {
                BrinkDiscoverHeading(stringResource(R.string.brink_onboarding_top_chart, brinkUiLabel(category.name)),
                    onShowAll = { onCategory(category) })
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

private fun LazyListScope.brinkDiscoverCategoryPage(
    region: String, category: BrinkChartCategory, shelf: BrinkChartShelf?, offline: Boolean,
    actions: BrinkDiscoverActions, retry: () -> Unit,
) {
    val rows = shelf?.rows.orEmpty()
    if (rows.isNotEmpty() || !offline && shelf == null) item(key = "popular:$region:${category.genre}", contentType = "most-popular") {
        Column {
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
}

@Composable
private fun BrinkDiscoverPills(
    pills: List<BrinkChartCategory>, selected: List<BrinkChartCategory>,
    onCategory: (BrinkChartCategory?) -> Unit, onAllCategories: () -> Unit,
) {
    val visible = remember(pills, selected) { (selected + pills).distinctBy(BrinkChartCategory::genre) }
    LazyRow(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space200),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically) {
        if (selected.isNotEmpty()) item(key = "clear") {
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
            BrinkFilterPill(selected = category in selected, onClick = { onCategory(category) },
                label = { Text(brinkUiLabel(category.name)) })
        }
    }
}

@Composable
private fun BrinkDiscoverHeading(title: String, large: Boolean = false, onShowAll: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space200, end = BrinkSpacing.space50, bottom = BrinkSpacing.space50)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() },
            style = (if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge).brinkDiscoverDisplay(),
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (onShowAll != null) TextButton(onClick = onShowAll, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_discover_show_all))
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

private val RankedCardHeight = 124.dp
private val RankedCardArtwork = 100.dp
/**
 * Featured pager: the top five of the trending chart, one ranked card per page with a peek of the next and page
 * dots. Trending carries on below from rank six.
 */
@Composable
private fun BrinkDiscoverFeatured(rows: List<BrinkRankedShow>, actions: BrinkDiscoverActions) {
    if (rows.isEmpty()) return
    val pager = rememberPagerState { rows.size }
    val format = rememberRankFormat()
    Column(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space200), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        HorizontalPager(pager, Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            pageSpacing = BrinkSpacing.space100, key = { rows[it].show.id }) { page ->
            val row = rows[page]
            BrinkDiscoverCard(row.show, "#" + format.format(row.rank), actions)
        }
        if (rows.size > 1) BrinkPagerDots(pager)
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
private fun BrinkDiscoverCard(show: Show, rankLabel: String, actions: BrinkDiscoverActions, modifier: Modifier = Modifier) {
    val (container, ink) = brinkDiscoverCardColors(show)
    val feedback = LocalBrinkFeedback.current
    val control = rememberDiscoverControl(container, ink)
    Surface(onClick = { feedback(BrinkHaptic.Selection); actions.open(show) }, modifier = modifier.fillMaxWidth().height(RankedCardHeight),
        shape = MaterialTheme.shapes.extraLarge, color = container, contentColor = ink) {
        Row(Modifier.fillMaxSize().padding(start = BrinkSpacing.space150, end = BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Cover(show.artwork, size = RankedCardArtwork, artworkUrl = show.artworkUrl, cornerRadius = 16.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                BrinkRankChip(rankLabel, control, ink)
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
    val feedback = LocalBrinkFeedback.current
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth().clickable(role = Role.Button) { feedback(BrinkHaptic.Selection); actions.open(show) }
        .padding(start = BrinkSpacing.space100, end = BrinkSpacing.space100, top = BrinkSpacing.space100, bottom = BrinkSpacing.space100),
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

private val LargeTile = 156.dp

/** Category shelf: artwork tiles with the title, author and follow toggle beneath, never on the cover. */
@Composable
private fun BrinkDiscoverLargeList(rows: List<BrinkRankedShow>, actions: BrinkDiscoverActions) {
    val list = rememberLazyListState()
    LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        items(rows, key = { it.show.id }) { row -> BrinkDiscoverTile(row.show, actions) }
    }
}

@Composable
private fun BrinkDiscoverTile(show: Show, actions: BrinkDiscoverActions) {
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.width(LargeTile).clip(MaterialTheme.shapes.large)
        .clickable(role = Role.Button) { feedback(BrinkHaptic.Selection); actions.open(show) }) {
        Cover(show.artwork, size = LargeTile, artworkUrl = show.artworkUrl, cornerRadius = 20.dp)
        Row(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space100, start = BrinkSpacing.space50, bottom = BrinkSpacing.space50),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Column(Modifier.weight(1f)) {
                Text(show.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(show.publisher.ifBlank { " " }, style = MaterialTheme.typography.bodySmall,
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
    val list = rememberLazyListState()
    val width = (LocalConfiguration.current.screenWidthDp.dp - BrinkSpacing.space200 * 2 - 24.dp).coerceIn(260.dp, 400.dp)
    LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list), modifier = Modifier.padding(bottom = BrinkSpacing.space300),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        items(rows, key = { it.show.id }) { row ->
            BrinkDiscoverCard(row.show, "#" + format.format(row.rank), actions, Modifier.width(width))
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
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                val countries = remember {
                    val collator = Collator.getInstance()
                    BrinkRegions.codes.sortedWith { a, b -> collator.compare(BrinkRegions.label(a), BrinkRegions.label(b)) }
                }
                (listOf("") + countries).forEach { code ->
                    DropdownMenuItem(text = { Text(BrinkRegions.label(code)) },
                        trailingIcon = if (selectedRegion == code) ({ Icon(BrinkSymbols.Check, null) }) else null,
                        onClick = { expanded = false; feedback(BrinkHaptic.Selection); onRegion(code) })
                }
            }
        }
    }
}

/** Pocket Casts' categories sheet: every main category, alphabetised for the current locale. */
@Composable
internal fun BrinkDiscoverCategoriesSheet(selected: List<Int>, onPick: (BrinkChartCategory) -> Unit, onDismiss: () -> Unit) {
    val labelled = BrinkPodcastCharts.mainCategories().map { it to brinkUiLabel(it.name) }
    val categories = remember(labelled) {
        val collator = Collator.getInstance()
        labelled.sortedWith { a, b -> collator.compare(a.second, b.second) }
    }
    BrinkBottomSheet(stringResource(R.string.brink_design_all_categories), onDismiss) {
        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
            categories.forEach { (category, label) ->
                val checked = category.genre in selected
                ListItem(
                    modifier = Modifier.toggleable(value = checked, role = Role.Checkbox, onValueChange = { onPick(category) }),
                    trailingContent = {
                        Checkbox(checked, onCheckedChange = null, modifier = Modifier.clearAndSetSemantics { })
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
private fun BrinkRankedCardSkeleton() {
    Box(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space400)) {
        BrinkSkeletonBlock(Modifier.fillMaxWidth().height(RankedCardHeight), MaterialTheme.shapes.extraLarge)
    }
}

@Composable
private fun BrinkDiscoverRowSkeletons(count: Int) {
    Column(Modifier.brinkLoadingSemantics()) {
        repeat(count) {
            Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100),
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
