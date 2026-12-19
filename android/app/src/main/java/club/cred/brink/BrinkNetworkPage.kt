@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.clickable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.material3.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.clearAndSetSemantics
import java.text.Collator
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val BrinkNetworkShapes by lazy {
    listOf(MaterialShapes.Cookie6Sided, MaterialShapes.Sunny, MaterialShapes.Cookie9Sided,
        MaterialShapes.Clover8Leaf, MaterialShapes.Cookie4Sided, MaterialShapes.Cookie12Sided)
}
private val BrinkNetworkIndexById by lazy {
    BrinkPodcastNetworks.all.withIndex().associate { it.value.id to it.index }
}

@Composable
internal fun BrinkNetworkLogo(network: BrinkPodcastNetwork, modifier: Modifier, banner: Boolean = false) {
    val shape = if (banner) MaterialTheme.shapes.extraLarge else remember(network.id) {
        BrinkNetworkShapes[(BrinkNetworkIndexById[network.id] ?: 0) % BrinkNetworkShapes.size]
    }.toShape()
    val colors = MaterialTheme.colorScheme
    val background = when (network.logo) {
        null -> colors.surfaceContainerHighest
        R.drawable.brink_network_rte_radio_1, R.drawable.brink_network_arte_radio -> Color.Black
        else -> Color.White
    }
    val outlined = if (LocalBrinkDarkTheme.current) modifier
        else modifier.border(1.dp, Color.Black.copy(alpha = .12f), shape)
    Box(outlined.background(background, shape).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
        if (network.logo != null) {
            Image(painterResource(network.logo), contentDescription = null,
                modifier = if (banner) Modifier.fillMaxSize().padding(BrinkSpacing.space150) else Modifier.fillMaxSize(.66f))
        } else {
            val initials = remember(network.name) {
                val words = network.name.removePrefix("The ").split(' ')
                if (words.first().length in 2..4 && words.first().all { it.isUpperCase() }) words.first()
                else if (words.size == 1) words.first().take(2).uppercase()
                else words.take(2).joinToString("") { it.take(1).uppercase() }
            }
            Text(if (banner) network.name else initials, style = MaterialTheme.typography.headlineLarge.brinkDiscoverDisplay(),
                color = colors.onSurface, maxLines = 1, autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
                    maxFontSize = MaterialTheme.typography.headlineLarge.fontSize),
                modifier = Modifier.fillMaxWidth(.66f),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
    }
}

@Composable
internal fun BrinkNetworkTile(network: BrinkPodcastNetwork, open: (String) -> Unit, modifier: Modifier) {
    val feedback = LocalBrinkFeedback.current
    Column(modifier.clip(MaterialTheme.shapes.large).clickable {
        feedback(BrinkHaptic.Selection)
        open(network.id)
    }, horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        BrinkNetworkLogo(network, Modifier.fillMaxWidth().aspectRatio(1f))
        Text(network.name, style = MaterialTheme.typography.titleSmall, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
internal fun BrinkNetworkDirectory(back: () -> Unit, open: (String) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    val sorted = remember(androidx.compose.ui.platform.LocalConfiguration.current) {
        val collator = Collator.getInstance()
        BrinkPodcastNetworks.all.sortedWith { a, b -> collator.compare(a.name, b.name) }
    }
    val results = remember(sorted, query) {
        val term = BrinkPodcastNetwork.normalize(query)
        sorted.filter { network -> network.aliases.any { term in it } || network.name.contains(term, ignoreCase = true) }
    }
    BrinkPushedPage(stringResource(R.string.brink_p15_networks), back, pinTopInset = true, large = true) { modifier ->
        LazyVerticalGrid(columns = GridCells.Adaptive(136.dp), modifier = modifier.fillMaxWidth().imePadding(),
            contentPadding = brinkPageContentPadding(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            item(key = "search", span = { GridItemSpan(maxLineSpan) }, contentType = "search") {
                BrinkPageSearchField(query, stringResource(R.string.brink_search_networks)) { query = it }
            }
            if (results.isEmpty()) item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                Text(stringResource(R.string.brink_ui_no_results_a43619))
            }
            items(results, key = { it.id }, contentType = { "network" }) { network ->
                BrinkNetworkTile(network, open, Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun BrinkNetworkPage(network: BrinkPodcastNetwork, region: String, actions: BrinkDiscoverActions, back: () -> Unit) {
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    val rail = BrinkDiscoverData.networkShows(region, network)
    val shows = rail?.rows.orEmpty()
    var retry by remember(network.id, region) { mutableIntStateOf(0) }
    LaunchedEffect(network.id, region, offline, retry) {
        if (!offline) BrinkDiscoverData.loadNetwork(region, network, force = retry > 0)
    }
    BrinkPushedPage(network.name, back, pinTopInset = true) { modifier ->
        LazyVerticalGrid(columns = GridCells.Adaptive(136.dp), modifier = modifier.fillMaxWidth(),
            contentPadding = brinkPageContentPadding(horizontal = BrinkSpacing.space200),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
            item(key = "about", span = { GridItemSpan(maxLineSpan) }, contentType = "about") {
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    BrinkNetworkLogo(network, Modifier.fillMaxWidth().height(144.dp), banner = true)
                    Text(stringResource(R.string.brink_ui_about_4efca0),
                        Modifier.padding(top = BrinkSpacing.space100).semantics { heading() },
                        style = MaterialTheme.typography.titleLarge.brinkDiscoverDisplay())
                    Text(stringResource(network.about), style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(stringResource(R.string.brink_network_shows_by, network.name),
                        Modifier.padding(top = BrinkSpacing.space200).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall.brinkDiscoverDisplay())
                    val genres = remember(shows) { BrinkPodcastNetworks.topGenres(shows) }
                    if (genres.isNotEmpty()) {
                        val labels = genres.map { brinkUiLabel(it) }.joinToString(" · ")
                        Text(stringResource(R.string.brink_network_top_genres, labels),
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (offline) item(key = "offline", span = { GridItemSpan(maxLineSpan) }, contentType = "offline") {
                BrinkOfflineState(stringResource(if (shows.isEmpty()) R.string.brink_empty_offline_search
                    else R.string.brink_empty_offline_saved_results), hasContent = shows.isNotEmpty())
            }
            if (shows.isEmpty() && !offline) {
                if (rail == null || rail.loading) items(4, contentType = { "skeleton" }) {
                    BrinkSkeletonBlock(Modifier.fillMaxWidth().aspectRatio(1f), MaterialTheme.shapes.large, artwork = true)
                } else item(key = "empty", span = { GridItemSpan(maxLineSpan) }, contentType = "empty") {
                    val message = if (rail.failed) stringResource(R.string.brink_ui_online_results_unavailable_d85aa9)
                        else stringResource(R.string.brink_network_no_shows)
                    EmptyCollection(message, "", style = BrinkEmptyStyle.Search, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087)) { retry++ }
                    }
                }
            }
            items(shows, key = { it.id }, contentType = { "network-show" }) {
                BrinkDiscoverTile(it, actions, grid = true)
            }
        }
    }
}
