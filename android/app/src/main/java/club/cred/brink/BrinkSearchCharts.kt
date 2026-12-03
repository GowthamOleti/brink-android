@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.Crossfade
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.text.Collator
import java.text.NumberFormat

internal data class BrinkChartShelf(val rows: List<BrinkRankedShow>, val failed: Boolean = false)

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

    LaunchedEffect(shelves, region, active, offline, refresh) {
        if (active) load(null)
    }
    LaunchedEffect(shelves, region, categories, active, offline, refresh) {
        if (!active) return@LaunchedEffect
        val genres = categories.map(BrinkChartCategory::genre)
        shelves.keys.retainAll(genres.toSet() + null)
        if (offline) {
            genres.forEach { load(it) }
            return@LaunchedEffect
        }
        // Keep country loading independent of changes to the listener's categories.
        genres.chunked(2).forEach { window ->
            coroutineScope { window.forEach { genre -> launch { load(genre) } } }
        }
    }
    return shelves
}

internal fun LazyListScope.brinkSearchCharts(
    region: String,
    selectedRegion: String,
    categories: List<BrinkChartCategory>,
    shelves: Map<Int?, BrinkChartShelf>,
    offline: Boolean,
    onRegion: (String) -> Unit,
    retry: () -> Unit,
    openShow: (Show) -> Unit,
) {
    item(key = "chart-heading") { BrinkTrendingHeading(region, selectedRegion, onRegion) }
    val trending = shelves[null]
    val categoriesFailed = categories.any { shelves[it.genre]?.failed == true }
    val hasCharts = trending?.rows?.isNotEmpty() == true || categories.any { shelves[it.genre]?.rows?.isNotEmpty() == true }
    if (offline) item(key = "chart-offline") {
        BrinkOfflineState(stringResource(if (hasCharts) R.string.brink_empty_offline_saved_results
            else R.string.brink_empty_offline_search), hasContent = hasCharts)
    }
    if (trending?.rows?.isNotEmpty() == true || !offline && trending == null) item(key = "trending:$region") {
        BrinkChartShelfHandoff(trending, ranked = true, openShow = openShow)
    }
    if (!offline && trending != null && (trending.failed || trending.rows.isEmpty())) item(key = "chart-unavailable") {
        BrinkChartStatus(if (trending.failed) R.string.brink_ui_online_results_unavailable_d85aa9 else R.string.brink_empty_discover, retry)
    }
    for (category in categories) {
        val shelf = shelves[category.genre]
        if (shelf?.rows?.isNotEmpty() != true && (offline || shelf != null)) continue
        item(key = "chart:$region:${category.genre}") {
            Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.section), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                Text(stringResource(R.string.brink_onboarding_top_chart, brinkUiLabel(category.name)),
                    Modifier.padding(horizontal = BrinkSpacing.large).semantics { heading() },
                    style = MaterialTheme.typography.headlineSmallEmphasized.brinkDiscoverDisplay())
                BrinkChartShelfHandoff(shelf, ranked = false, openShow = openShow)
            }
        }
    }
    if (!offline && categoriesFailed) item(key = "category-charts-unavailable") {
        BrinkChartStatus(R.string.brink_ui_online_results_unavailable_d85aa9, retry)
    }
}

@Composable
private fun BrinkTrendingHeading(region: String, selectedRegion: String, onRegion: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(stringResource(R.string.brink_onboarding_top_chart, BrinkRegions.label(region)), Modifier.weight(1f).semantics { heading() },
            style = MaterialTheme.typography.headlineMediumEmphasized.brinkDiscoverDisplay())
        Box {
            FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); expanded = true }, shapes = IconButtonDefaults.shapes()) {
                Icon(BrinkSymbols.ArrowDropDown, stringResource(R.string.brink_ui_discover_and_search_region_7c735e))
            }
            DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
                val countries = remember {
                    val collator = Collator.getInstance()
                    BrinkRegions.codes.sortedWith { a, b -> collator.compare(BrinkRegions.label(a), BrinkRegions.label(b)) }
                }
                (listOf("") + countries).forEach { code ->
                    DropdownMenuItem(
                        text = { Text(BrinkRegions.label(code)) },
                        trailingIcon = if (selectedRegion == code) ({ Icon(BrinkSymbols.Check, null) }) else null,
                        onClick = {
                            expanded = false
                            feedback(BrinkHaptic.Selection)
                            onRegion(code)
                        },
                    )
                }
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

/** Animate only the initial loading handoff, not refetches, row updates, or search typing. */
@Composable
private fun BrinkChartShelfHandoff(shelf: BrinkChartShelf?, ranked: Boolean, openShow: (Show) -> Unit) {
    val rows = remember(shelf, ranked) { if (ranked) shelf?.rows.orEmpty() else shelf?.rows.orEmpty().take(12) }
    val loading = shelf == null
    val shelfContent: @Composable (Boolean) -> Unit = { placeholder ->
        if (placeholder) {
            Box(Modifier.semantics { if (!loading) hideFromAccessibility() }) { BrinkChartShelfSkeleton(ranked) }
        } else BrinkChartShelf(rows, ranked, openShow)
    }
    if (rememberBrinkDeviceProfile().constrained) shelfContent(loading)
    else Crossfade(loading, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "Discover chart loading", content = shelfContent)
}

@Composable
private fun BrinkChartShelf(rows: List<BrinkRankedShow>, ranked: Boolean, openShow: (Show) -> Unit) {
    val listState = rememberLazyListState()
    LazyRow(
        state = listState,
        flingBehavior = rememberSnapFlingBehavior(listState),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.large),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.large),
        verticalAlignment = Alignment.Bottom,
    ) {
        items(rows, key = { it.show.id }) { row -> BrinkChartTile(row, ranked) { openShow(row.show) } }
    }
}

private val ChartCoverSize = 152.dp
private val FeaturedChartCoverSize = 216.dp
private val FeaturedChartRankSize = 88.dp
private val ChartRankSize = 64.dp
private val ChartRankOverlap = 14.dp

private fun chartRankShape(rank: Int) = BrinkShapes.Ranks.let { it[(rank - 1).mod(it.size)] }

@Composable
private fun BrinkChartTile(row: BrinkRankedShow, ranked: Boolean, onClick: () -> Unit) {
    val show = row.show
    val featured = ranked && row.rank == 1
    val feedback = LocalBrinkFeedback.current
    val rank = if (ranked) {
        val locale = LocalConfiguration.current.locales[0]
        remember(row.rank, locale) { NumberFormat.getIntegerInstance(locale).format(row.rank) }
    } else null
    BrinkChartArtwork(
        ranked = ranked,
        featured = featured,
        modifier = Modifier.clip(MaterialTheme.shapes.extraLarge)
            .clickable(role = Role.Button) { feedback(BrinkHaptic.Selection); onClick() }
            .semantics { contentDescription = if (rank == null) show.title else "$rank, ${show.title}" },
        badge = { modifier, size -> if (rank != null) BrinkChartRank(row, rank, size, modifier) },
        title = {
            Text(show.title, Modifier.padding(horizontal = BrinkSpacing.small).semantics { hideFromAccessibility() },
                style = if (featured) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleSmallEmphasized,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
        },
    ) { modifier ->
        Cover(show.artwork, modifier, artworkUrl = show.artworkUrl,
            cornerRadius = 24.dp, sampleColorsFromImage = ranked)
    }
}

@Composable
private fun BrinkChartArtwork(
    ranked: Boolean,
    featured: Boolean,
    modifier: Modifier = Modifier,
    badge: @Composable (Modifier, Dp) -> Unit,
    title: @Composable () -> Unit,
    cover: @Composable (Modifier) -> Unit,
) {
    val coverSize = if (featured) FeaturedChartCoverSize else ChartCoverSize
    val badgeSize = if (featured) FeaturedChartRankSize else ChartRankSize
    val rankInset = if (ranked) badgeSize - ChartRankOverlap else 0.dp
    Column(modifier.width(coverSize + rankInset), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        Box(Modifier.fillMaxWidth().height(coverSize)) {
            if (ranked) badge(Modifier.align(Alignment.BottomStart), badgeSize)
            cover(Modifier.align(Alignment.TopEnd).size(coverSize))
        }
        title()
    }
}

@Composable
private fun BrinkChartRank(row: BrinkRankedShow, rank: String, size: Dp, modifier: Modifier) {
    val swatch = rememberCoverSwatch(row.show.artwork, row.show.artworkUrl)
    val pastel = swatch?.background?.takeUnless { it == BrinkArtworkTones.neutral.background }
    val fill = pastel ?: MaterialTheme.colorScheme.surfaceContainerHigh
    val polygon = remember(row.rank) { chartRankShape(row.rank) }
    val density = LocalDensity.current
    val numerals = rank.count(Char::isDigit).coerceAtLeast(1)
    val fontSize = size * minOf(.60f, 1.36f / numerals)
    BrinkShapedBadge(polygon, fill, modifier, size = size) {
        Text(rank, Modifier.padding(end = ChartRankOverlap).semantics { hideFromAccessibility() },
            style = MaterialTheme.typography.displaySmallEmphasized.brinkDiscoverDisplay().copy(
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
            ),
            fontSize = with(density) { fontSize.toSp() }, lineHeight = with(density) { (fontSize * 1.15f).toSp() },
            color = BrinkArtworkTones.ink(fill), maxLines = 1)
    }
}

@Composable
internal fun BrinkChartShelfSkeleton(ranked: Boolean) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().brinkLoadingSemantics(),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.large),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.large),
        verticalAlignment = Alignment.Bottom,
        userScrollEnabled = false,
    ) {
        items(if (ranked) 3 else 5) { index ->
            BrinkChartArtwork(ranked, featured = ranked && index == 0, badge = { modifier, size ->
                val polygon = remember(index) { chartRankShape(index + 1) }
                BrinkSkeletonBlock(modifier.size(size), polygon.toShape())
            }, title = { BrinkSkeletonBlock(Modifier.fillMaxWidth(.82f).height(32.dp), MaterialTheme.shapes.small) }) { modifier ->
                BrinkSkeletonBlock(modifier, RoundedCornerShape(BrinkPodcastTileCornerRadius), artwork = true)
            }
        }
    }
}
