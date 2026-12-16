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
import androidx.compose.foundation.combinedClickable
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
import androidx.compose.ui.composed
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
private const val MostPopularCount = 5

internal fun LazyListScope.brinkSearchCharts(
    region: String,
    pills: List<BrinkChartCategory>,
    topics: List<BrinkChartCategory>,
    preview: BrinkChartCategory,
    onPreview: (BrinkChartCategory) -> Unit,
    selected: List<BrinkChartCategory>,
    shelves: Map<Int?, BrinkChartShelf>,
    offline: Boolean,
    actions: BrinkDiscoverActions,
    onCategory: (BrinkChartCategory?) -> Unit,
    onAllCategories: () -> Unit,
    retry: () -> Unit,
) {
    if (selected.isNotEmpty()) item(key = "discover-pills", contentType = "pills") { BrinkDiscoverPills(pills, selected, onCategory, onAllCategories) }
    val visibleGenres = if (selected.isEmpty()) listOf(null, preview.genre) else selected.map { it.genre }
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
            brinkDiscoverCategoryPage(region, category, shelf, offline, actions, retry, onCategory, single = selected.size == 1)
        }
        return
    }
    val trending = shelves[null]
    val trendingRows = trending?.rows.orEmpty()
    if (trendingRows.isNotEmpty() || !offline && trending == null) {
        item(key = "featured:$region", contentType = "featured") {
            Column {
                var showAll by rememberSaveable { mutableStateOf(false) }
                val title = stringResource(R.string.brink_discover_trending)
                BrinkDiscoverHeading(title, onShowAll = if (trendingRows.isEmpty()) null else ({ showAll = true }))
                BrinkDiscoverHandoff(trending == null, { BrinkRankedCardSkeleton() }) {
                    BrinkDiscoverFeatured(trendingRows.take(FeaturedCount), actions)
                }
                if (showAll) BrinkPlaybackModalSheet(title, { showAll = false }, fullHeight = true) { _ ->
                    items(trendingRows, key = { it.show.id }) { row ->
                        val sheetActions = BrinkDiscoverActions({ showAll = false; actions.open(it) },
                            actions.follow, actions.followed, actions.unfollow, actions.share)
                        BrinkDiscoverRankedRow(row, rememberRankFormat().format(row.rank), sheetActions)
                    }
                }
            }
        }
    }
    if (!offline && trending != null && (trending.failed || trendingRows.isEmpty())) item(key = "chart-unavailable") {
        BrinkChartStatus(if (trending.failed) R.string.brink_ui_online_results_unavailable_d85aa9 else R.string.brink_empty_discover, retry)
    }
    if (actions.openEpisode != null && (trendingRows.isNotEmpty() || trending == null && !offline)) item(key = "trending-episodes:$region", contentType = "trending-episodes") {
        BrinkDiscoverTrendingEpisodes(region, null, trendingRows, offline, actions, stringResource(R.string.brink_p15_trending_episodes),
            null)
    }
    item(key = "discover-curiosity") {
        Column(Modifier.padding(top = BrinkSpacing.space300)) {
            BrinkDiscoverTopics(topics, preview, onPreview, onAllCategories)
            val shelf = shelves[preview.genre]
            val label = brinkUiLabel(preview.name)
            key(region, preview.genre) {
                if (shelf?.rows?.isNotEmpty() == true) {
                    BrinkDiscoverTrendingEpisodes(region, preview.genre, shelf.rows, offline, actions, label, null, mix = true)
                } else if (!offline && shelf == null) BrinkDiscoverRowSkeletons(2)
                else if (!offline && shelf?.failed == true) BrinkChartStatus(R.string.brink_ui_online_results_unavailable_d85aa9, retry)
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { onCategory(preview) }, modifier = Modifier.padding(horizontal = BrinkSpacing.space100)) {
                    Text(stringResource(R.string.brink_p15_explore_category, label))
                    Spacer(Modifier.width(BrinkSpacing.space100))
                    Icon(BrinkSymbols.ArrowForward, null)
                }
            }
        }
    }
    item(key = "editors-choice", contentType = "editors-choice") { BrinkDiscoverEditorsChoice(offline, actions) }
    item(key = "topic-rails:$region", contentType = "topic-rails") { BrinkDiscoverTopicRails(region, offline, actions) }
    item(key = "networks:$region", contentType = "networks") { BrinkDiscoverNetworks(region, offline, actions) }
}

private fun LazyListScope.brinkDiscoverCategoryPage(
    region: String, category: BrinkChartCategory, shelf: BrinkChartShelf?, offline: Boolean,
    actions: BrinkDiscoverActions, retry: () -> Unit, onCategory: (BrinkChartCategory?) -> Unit, single: Boolean,
) {
    val rows = shelf?.rows.orEmpty()
    // iPhone's "Explore <Category>": recent episodes from the category chart, the chart, then narrower topics.
    if (single) item(key = "explore:${category.genre}", contentType = "explore-header") {
        BrinkDiscoverCategoryHeader(category)
        Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Text(stringResource(R.string.brink_p15_explore_category, brinkUiLabel(category.name)), Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium.brinkDiscoverDisplay())
            Text(stringResource(R.string.brink_p15_explore_category_body, BrinkRegions.label(region)),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (single && actions.openEpisode != null) item(key = "category-episodes:$region:${category.genre}", contentType = "trending-episodes") {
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
    val narrower = if (single) BrinkPodcastCharts.subcategoriesOf(category.genre) else emptyList()
    if (narrower.isNotEmpty()) item(key = "narrower:${category.genre}", contentType = "narrower-topics") {
        BrinkDiscoverNarrowerTopics(narrower) { sub -> onCategory(category); onCategory(sub) }
    }
}

@Composable
private fun BrinkDiscoverPills(
    pills: List<BrinkChartCategory>, selected: List<BrinkChartCategory>,
    onCategory: (BrinkChartCategory?) -> Unit, onAllCategories: () -> Unit,
) {
    val visible = remember(pills, selected) { (selected + pills).distinctBy(BrinkChartCategory::genre) }
    LazyRow(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space300),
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
private fun BrinkDiscoverHeading(title: String, subtitle: String? = null, large: Boolean = false,
    onShowAll: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space200,
        end = if (onShowAll == null) BrinkSpacing.space200 else BrinkSpacing.space50,
        bottom = if (onShowAll == null) BrinkSpacing.space200 else BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Text(title, Modifier.semantics { heading() },
                style = (if (large) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.titleLarge).brinkDiscoverDisplay(FontWeight.Bold),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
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
 * dots. Show all opens the complete chart.
 */
@Composable
private fun BrinkDiscoverFeatured(rows: List<BrinkRankedShow>, actions: BrinkDiscoverActions) {
    if (rows.isEmpty()) return
    val pager = rememberPagerState { rows.size }
    val format = rememberRankFormat()
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        HorizontalPager(pager, Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            pageSpacing = BrinkSpacing.space200, key = { rows[it].show.id }) { page ->
            val row = rows[page]
            Box(Modifier.fillMaxWidth()) {
                val rank = BrinkChartNumeralSpec(32, 88)
                val rankText = format.format(row.rank)
                BrinkChartNumeral(rankText, rank)
                BrinkDiscoverCard(row.show, null, actions,
                    Modifier.padding(start = rank.leading.dp).semantics {
                        stateDescription = "#$rankText"
                    }, compact = true)
            }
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
private fun BrinkDiscoverCard(show: Show, rankLabel: String?, actions: BrinkDiscoverActions, modifier: Modifier = Modifier,
    compact: Boolean = false) {
    val (container, ink) = brinkDiscoverCardColors(show)
    val control = rememberDiscoverControl(container, ink)
    var preview by remember { mutableStateOf(false) }
    val shape = MaterialTheme.shapes.extraLarge
    Surface(modifier = modifier.fillMaxWidth().heightIn(min = if (compact) 88.dp else RankedCardHeight).clip(shape)
        .brinkDiscoverPress(show, actions) { preview = true },
        shape = shape, color = container, contentColor = ink) {
        BrinkDiscoverPreviewMenu(show, actions, preview) { preview = false }
        Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            Cover(show.artwork, size = if (compact) 64.dp else RankedCardArtwork, artworkUrl = show.artworkUrl, cornerRadius = 16.dp)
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
    val list = rememberLazyListState()
    LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        items(rows, key = { it.show.id }) { row -> BrinkDiscoverTile(row.show, actions) }
    }
}

@Composable
private fun BrinkDiscoverTile(show: Show, actions: BrinkDiscoverActions) {
    var preview by remember { mutableStateOf(false) }
    Column(Modifier.width(LargeTile).clip(MaterialTheme.shapes.large).brinkDiscoverPress(show, actions) { preview = true }) {
        BrinkDiscoverPreviewMenu(show, actions, preview) { preview = false }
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
    val width = (brinkWindowSizeDp().width.dp - BrinkSpacing.space200 * 2 - 24.dp).coerceIn(260.dp, 400.dp)
    LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list), modifier = Modifier.padding(bottom = BrinkSpacing.space300),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        items(rows, key = { it.show.id }) { row ->
            BrinkDiscoverCard(row.show, "#" + format.format(row.rank), actions, Modifier.width(width))
        }
    }
}

@Composable
internal fun BrinkDiscoverRegion(region: String, selectedRegion: String, onRegion: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Box {
        FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); expanded = true }, shapes = ButtonDefaults.shapes(),
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space150)) {
            Text(BrinkRegions.label(region), Modifier.widthIn(max = 92.dp), maxLines = 1, overflow = TextOverflow.Ellipsis)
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

/** Pocket Casts' categories sheet: every main category, alphabetised for the current locale. */
@Composable
internal fun BrinkDiscoverCategoriesSheet(selected: List<Int>, onPick: (BrinkChartCategory) -> Unit, onDismiss: () -> Unit) {
    val labelled = BrinkPodcastCharts.mainCategories().map { it to brinkUiLabel(it.name) }
    val categories = remember(labelled) {
        val collator = Collator.getInstance()
        labelled.sortedWith { a, b -> collator.compare(a.second, b.second) }
    }
    BrinkBottomSheet(stringResource(R.string.brink_design_all_categories), onDismiss, headerIcon = BrinkSymbols.Interests) {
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

/** First-frame placeholder for the Discover tab: a ranked trending card over the small list. */
@Composable
internal fun BrinkChartShelfSkeleton(@Suppress("UNUSED_PARAMETER") ranked: Boolean) {
    Column { BrinkRankedCardSkeleton(); BrinkDiscoverRowSkeletons(2) }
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
    val feedback = LocalBrinkFeedback.current
    DropdownMenu(expanded, dismiss) {
        Text(show.title, Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100).widthIn(max = 260.dp),
            style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
        DropdownMenuItem(text = { Text(stringResource(R.string.brink_open_show)) }, leadingIcon = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
            onClick = { dismiss(); actions.open(show) })
        val followed = actions.followed(show)
        if (!followed) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_follow_641d1e)) }, leadingIcon = { Icon(BrinkSymbols.Add, null) },
            onClick = { dismiss(); feedback(BrinkHaptic.Confirm); actions.follow(show) })
        else actions.unfollow?.let { unfollow ->
            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_unfollow_e3a6fe)) }, leadingIcon = { Icon(BrinkSymbols.Close, null) },
                onClick = { dismiss(); feedback(BrinkHaptic.Press); unfollow(show) })
        }
        actions.share?.let { share ->
            if (BrinkLinkedPrivacy.canShareFeed(show.feedUrl)) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_share_29887a)) },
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
    actions: BrinkDiscoverActions, title: String, subtitle: String?, mix: Boolean = false) {
    val open = actions.openEpisode ?: return
    val key = BrinkDiscoverData.trendingKey(region, genre)
    val rail = BrinkDiscoverData.trending[key]
    val constrained = rememberBrinkDeviceProfile().constrained
    var retry by remember(key) { mutableIntStateOf(0) }
    LaunchedEffect(key, chart.firstOrNull()?.show?.id, offline, retry) {
        if (!offline) BrinkDiscoverData.loadTrending(region, genre, chart, constrained, force = retry > 0)
    }
    val rows = rail?.rows.orEmpty()
    // The chart's own skeleton covers its loading; with no chart there are no seeds, so nothing to wait for.
    if (rows.isEmpty() && chart.isEmpty()) {
        if (!offline && genre == null) BrinkEpisodePairs(title, emptyList(), actions, mix = false)
        return
    }
    val waiting = rows.isEmpty() && !offline && (rail == null || rail.loading)
    if (rows.isEmpty() && !waiting && rail?.failed != true) {
        if (mix && chart.isNotEmpty()) {
            BrinkDiscoverHeading(title)
            BrinkDiscoverLargeList(chart, actions)
        }
        return
    }
    Column(Modifier.fillMaxWidth().padding(top = if (genre == null) BrinkSpacing.space150 else BrinkSpacing.space0)) {
        if ((genre == null || mix) && (rows.isNotEmpty() || waiting)) {
            BrinkEpisodePairs(title, rows, actions, mix)
            return@Column
        }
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

/** Brink's topic rails (`/v1/topic-show-discovery`): shows with recent episodes about a current topic. */
@Composable
private fun BrinkDiscoverTopicRails(region: String, offline: Boolean, actions: BrinkDiscoverActions) {
    val rail = BrinkDiscoverData.topics[region]
    LaunchedEffect(region, offline) { if (!offline) BrinkDiscoverData.loadTopics(region) }
    val topics = rail?.rows.orEmpty()
    if (topics.isEmpty()) return
    var picked by rememberSaveable(region) { mutableStateOf<String?>(null) }
    val active = topics.firstOrNull { it.id == picked } ?: topics.first()
    Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space400)) {
        if (topics.size > 1) LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            items(topics) { topic ->
                BrinkFilterPill(selected = topic.id == active.id, onClick = { picked = topic.id },
                    label = { Text(topic.title) })
            }
        }
        key(active.id) {
            Spacer(Modifier.height(BrinkSpacing.space100))
            BrinkDiscoverHeading(active.title, active.subtitle)
            BrinkDiscoverLargeList(active.shows.mapIndexed { index, show -> BrinkRankedShow(index + 1, show) }, actions)
        }
    }
}

/** iPhone's Networks row: curated publishers; a tile opens that network's shows. Needs at least two networks. */
@Composable
private fun BrinkDiscoverNetworks(region: String, offline: Boolean, actions: BrinkDiscoverActions) {
    val rail = BrinkDiscoverData.networks[region]
    LaunchedEffect(region, offline) { if (!offline) BrinkDiscoverData.loadNetworks(region) }
    val networks = rail?.rows.orEmpty()
    if (networks.size < 2) return
    var opened by rememberSaveable { mutableStateOf<String?>(null) }
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space400)) {
        BrinkDiscoverHeading(stringResource(R.string.brink_p15_networks), stringResource(R.string.brink_p15_networks_subtitle))
        val list = rememberLazyListState()
        LazyRow(state = list, flingBehavior = rememberSnapFlingBehavior(list), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            items(networks, key = { it.first.id }) { (network, shows) ->
                val cover = shows.first()
                Surface(onClick = { feedback(BrinkHaptic.Selection); opened = network.id }, modifier = Modifier.width(LargeTile + 24.dp),
                    shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainer) {
                    Column(Modifier.padding(BrinkSpacing.space150), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                        Cover(cover.artwork, size = LargeTile, artworkUrl = cover.artworkUrl, cornerRadius = 20.dp)
                        Text(network.name, Modifier.padding(top = BrinkSpacing.space50), style = MaterialTheme.typography.titleSmall, maxLines = 1)
                        Text(stringResource(network.tagline), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    val current = networks.firstOrNull { it.first.id == opened }
    if (current != null) {
        val (network, shows) = current
        BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_from_network, network.name), { opened = null }, headerIcon = BrinkSymbols.Hub, fullHeight = shows.size > 6) { _ ->
            item(key = "tagline") {
                Text(stringResource(network.tagline), Modifier.padding(horizontal = BrinkSpacing.space100).padding(bottom = BrinkSpacing.space150),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            item(key = "shows") {
                val format = rememberRankFormat()
                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
                    shows.forEachIndexed { index, show ->
                        BrinkDiscoverRankedRow(BrinkRankedShow(index + 1, show), format.format(index + 1),
                            BrinkDiscoverActions({ opened = null; actions.open(it) }, actions.follow, actions.followed, actions.unfollow, actions.share))
                    }
                }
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

@Composable
private fun BrinkDiscoverTopics(topics: List<BrinkChartCategory>, preview: BrinkChartCategory,
    choose: (BrinkChartCategory) -> Unit, all: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val scheme = MaterialTheme.colorScheme
    Text(stringResource(R.string.brink_discover_curious),
        Modifier.padding(horizontal = BrinkSpacing.space200).semantics { heading() },
        style = MaterialTheme.typography.headlineSmall.brinkDiscoverDisplay(FontWeight.Bold))
    BoxWithConstraints(Modifier.fillMaxWidth().padding(BrinkSpacing.space200)) {
        val width = maxWidth / LocalDensity.current.fontScale
        val columns = when {
            width >= 480.dp -> 3
            width >= 288.dp -> 2
            else -> 1
        }
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            (topics + listOf(null)).chunked(columns).forEachIndexed { line, cells ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    cells.forEachIndexed { column, topic ->
                        val chosen = topic == preview
                        val shape = when {
                            chosen -> RoundedCornerShape(32.dp, 16.dp, 32.dp, 16.dp)
                            (line + column) % 2 == 0 -> RoundedCornerShape(20.dp)
                            else -> CircleShape
                        }
                        val label = topic?.let { brinkUiLabel(it.name) } ?: stringResource(R.string.brink_discover_all_topics)
                        Surface(onClick = {
                            feedback(BrinkHaptic.Selection)
                            if (topic == null) all() else choose(topic)
                        }, modifier = Modifier.weight(1f).fillMaxHeight().heightIn(min = 68.dp)
                            .semantics { if (topic != null) this.selected = chosen },
                            shape = shape, color = if (chosen) scheme.onSurface else scheme.surfaceContainerHigh,
                            contentColor = if (chosen) scheme.surface else scheme.onSurface) {
                            Row(Modifier.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100, Alignment.CenterHorizontally)) {
                                if (topic != null) {
                                    val icon = brinkGenreIcon(topic.name)
                                    if (chosen) BrinkMorphingBadge(BrinkShapes.Avatar, BrinkShapes.StatsHero,
                                        scheme.surface, size = 36.dp) { Icon(icon, null, Modifier.size(22.dp), tint = scheme.onSurface) }
                                    else Icon(icon, null, Modifier.size(28.dp))
                                }
                                Text(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.titleMediumEmphasized)
                                if (chosen || topic == null) Icon(if (chosen) BrinkSymbols.Check else BrinkSymbols.ArrowForward,
                                    null, Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkEpisodePairs(title: String, rows: List<BrinkRemoteEpisode>, actions: BrinkDiscoverActions, mix: Boolean) {
    val feedback = LocalBrinkFeedback.current
    val pages = remember(rows) { rows.chunked(2) }
    val pager = rememberPagerState { pages.size }
    val scope = rememberCoroutineScope()
    val animate = rememberBrinkDeviceProfile().decorativeEffects
    Row(Modifier.fillMaxWidth().padding(start = BrinkSpacing.space200, end = BrinkSpacing.space100)
        .heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.titleLarge.brinkDiscoverDisplay(FontWeight.Bold))
        if (mix && pages.size > 1) TextButton(shapes = ButtonDefaults.shapes(), onClick = {
            feedback(BrinkHaptic.Selection)
            val next = (pager.currentPage + 1) % pages.size
            scope.launch {
                if (animate && next > 0) pager.animateScrollToPage(next) else pager.scrollToPage(next)
            }
        }) {
            Icon(BrinkSymbols.Shuffle, null, Modifier.size(20.dp))
            Spacer(Modifier.width(BrinkSpacing.space100))
            Text(stringResource(R.string.brink_discover_mix))
        }
    }
    if (pages.isEmpty()) {
        BrinkDiscoverRowSkeletons(2)
        return
    }
    HorizontalPager(pager, Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
        pageSpacing = BrinkSpacing.space200, verticalAlignment = Alignment.Top) { page ->
        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerLow, Modifier.fillMaxWidth()) {
            pages[page].forEach { row -> key(row.feedUrl, row.guid, row.audio) { BrinkCompactEpisode(row, actions) } }
        }
    }
    if (pages.size > 1) Box(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space100), contentAlignment = Alignment.Center) {
        BrinkPagerDots(pager)
    }
}

@Composable
private fun BrinkCompactEpisode(row: BrinkRemoteEpisode, actions: BrinkDiscoverActions) {
    val feedback = LocalBrinkFeedback.current
    val cover = R.drawable.brink_podcast_placeholder
    val color = rememberCoverSwatch(cover, row.artworkUrl)?.let(BrinkArtworkTones::dominantBackground)
        ?: MaterialTheme.colorScheme.surfaceContainerHighest
    Row(Modifier.fillMaxWidth().clickable(role = Role.Button) {
        feedback(BrinkHaptic.Selection)
        actions.openEpisode?.invoke(row)
    }.padding(horizontal = BrinkSpacing.space150, vertical = BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Cover(cover, size = 56.dp, artworkUrl = row.artworkUrl, cornerRadius = 12.dp, sampleColorsFromImage = true)
        Column(Modifier.weight(1f)) {
            Text(row.title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(row.showTitle, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.durationMs > 0) Text(" · " + brinkDuration(row.durationMs), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        actions.playEpisode?.let { play ->
            val playing = actions.isEpisodePlaying(row)
            val label = stringResource(if (playing) R.string.brink_ui_pause_48f9cd else R.string.brink_ui_play_9507b9, row.title)
            FilledIconButton(onClick = { play(row) }, shapes = IconButtonDefaults.shapes(),
                colors = IconButtonDefaults.filledIconButtonColors(containerColor = color, contentColor = BrinkArtworkTones.ink(color))) {
                Icon(if (playing) BrinkSymbols.Pause else BrinkSymbols.PlayArrow, label)
            }
        }
    }
}
