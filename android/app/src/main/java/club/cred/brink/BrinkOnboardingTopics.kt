@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalToggleButton
import androidx.compose.material3.FilledTonalToggleButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

// Each tile clips its three covers to neighbouring shapes from this list and grows one big shape from its corner.
private val TopicCoverShapes: List<RoundedPolygon> get() = listOf(MaterialShapes.Cookie6Sided, MaterialShapes.Clover4Leaf,
    MaterialShapes.Sunny, MaterialShapes.Puffy, MaterialShapes.Gem, MaterialShapes.Cookie9Sided, MaterialShapes.Flower,
    MaterialShapes.Arch)
private val TopicCornerShapes: List<RoundedPolygon> get() = listOf(MaterialShapes.Flower, MaterialShapes.Cookie12Sided,
    MaterialShapes.Clover8Leaf, MaterialShapes.SoftBurst, MaterialShapes.Sunny, MaterialShapes.Puffy, MaterialShapes.Cookie7Sided)

private fun onboardingTopicCornerShape(index: Int): RoundedPolygon = TopicCornerShapes.let { it[Math.floorMod(index, it.size)] }

/**
 * "Pick what you love": pastel topic tiles in a page that scrolls edge to edge, under the status bar and the floating
 * back button, with Continue floating over the last rows. Continue waits for [BrinkOnboardingPolicy.MinimumTopics].
 */
@Composable
internal fun OnboardingTopics(
    model: BrinkViewModel,
    topics: List<String>,
    language: BrinkOnboardingLanguage,
    choices: List<BrinkOnboardingTopic>,
    decorative: Boolean,
    onToggle: (String) -> Unit,
    onContinue: () -> Unit,
) {
    val permits = remember { Semaphore(2) }
    val safe = WindowInsets.safeDrawing.asPaddingValues()
    val direction = LocalLayoutDirection.current
    val density = LocalDensity.current
    val gutter = LocalOnboardingGutter.current
    var actionsHeight by remember { mutableIntStateOf(0) }
    val actionsInset = with(density) { actionsHeight.toDp() }
    Box(Modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val columns = if (maxWidth - gutter * 2 < 336.dp || density.fontScale >= 1.4f) 1 else 2
            LazyVerticalGrid(
                GridCells.Fixed(columns),
                Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = maxOf(safe.calculateStartPadding(direction), gutter) + BrinkSpacing.space200,
                    top = safe.calculateTopPadding() + OnboardingTopBarHeight + BrinkSpacing.space200,
                    end = maxOf(safe.calculateEndPadding(direction), gutter) + BrinkSpacing.space200,
                    bottom = actionsInset + BrinkSpacing.space200,
                ),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
            ) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    OnboardingHeading(stringResource(R.string.brink_onboarding_topics), stringResource(R.string.brink_onboarding_topics_detail),
                        Modifier.padding(bottom = BrinkSpacing.space50))
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    BrinkLanguageSettings(enabled = true)
                }
                itemsIndexed(choices, key = { _, topic -> "${language.code}:${topic.name}" }) { index, topic ->
                    val covers by produceState(emptyList<Show>(), topic, decorative) {
                        if (decorative) value = permits.withPermit { model.onboardingTopicShows(topic, language, preview = true) }
                    }
                    OnboardingTopicTile(topic, index, topic.name in topics, covers, decorative) { onToggle(topic.name) }
                }
            }
        }
        Column(Modifier.align(Alignment.BottomCenter).widthIn(max = BrinkLayout.ONBOARDING_MAX).fillMaxWidth()
            .onSizeChanged { actionsHeight = it.height }
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))) {
            OnboardingActions {
                val colors = MaterialTheme.colorScheme
                OnboardingContinue(
                    label = stringResource(if (topics.isEmpty()) R.string.brink_onboarding_import_skip else R.string.brink_ui_continue_31fbef),
                    colors = ButtonDefaults.buttonColors(
                        disabledContainerColor = colors.onSurface.copy(alpha = .12f).compositeOver(colors.surface),
                        disabledContentColor = colors.onSurface.copy(alpha = .38f).compositeOver(colors.surface),
                    ),
                    onClick = onContinue,
                )
            }
        }
    }
}

@Composable
private fun OnboardingTopicTile(
    topic: BrinkOnboardingTopic,
    index: Int,
    selected: Boolean,
    covers: List<Show>,
    decorative: Boolean,
    onToggle: () -> Unit,
) {
    // Index order keeps side-by-side and stacked neighbours on different pastels in a two-column grid.
    val (pastel, ink) = brinkPastelPair(index)
    val accent = brinkPastelAccent(index)
    val colors = MaterialTheme.colorScheme
    val coverShapes = TopicCoverShapes
    val corner = onboardingTopicCornerShape(index).toShape()
    val spin by animateFloatAsState(if (selected && decorative) 72f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec<Float>(),
        label = "Topic corner shape")
    FilledTonalToggleButton(
        checked = selected,
        onCheckedChange = { onToggle() },
        modifier = Modifier.fillMaxWidth(),
        shapes = FilledTonalToggleButtonDefaults.shapesFor(116.dp).copy(
            shape = MaterialTheme.shapes.large,
            pressedShape = MaterialTheme.shapes.medium,
            checkedShape = MaterialTheme.shapes.extraLarge,
        ),
        colors = FilledTonalToggleButtonDefaults.colors(
            containerColor = pastel,
            contentColor = ink,
            checkedContainerColor = colors.inverseSurface,
            checkedContentColor = colors.inverseOnSurface,
        ),
        contentPadding = PaddingValues(0.dp),
    ) {
        Box(Modifier.fillMaxWidth().heightIn(min = 116.dp)) {
            // The tile clips this to its own shape, so only a quarter of it shows. It keeps its colour on a picked
            // (black) tile and turns with a spring.
            Box(Modifier.align(Alignment.TopEnd).offset(x = 32.dp, y = (-32).dp).size(112.dp)
                .graphicsLayer { rotationZ = index * 23f + spin }
                .background(accent, corner))
            Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Box(Modifier.height(48.dp), contentAlignment = Alignment.CenterStart) {
                    if (covers.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(-BrinkSpacing.space100)) {
                        covers.forEachIndexed { position, show ->
                            TopicCover(show, coverShapes[(index + position) % coverShapes.size],
                                Modifier.size(42.dp).graphicsLayer { rotationZ = (position - 1) * 9f })
                        }
                    } else BrinkShapedIcon(BrinkSymbols.Headphones, coverShapes[index % coverShapes.size],
                        containerColor = Color.White, contentColor = Color.Black, size = 44.dp)
                }
                Text(brinkTopicLabel(topic.name), style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2,
                    overflow = TextOverflow.Ellipsis)
            }
            if (selected) {
                Box(Modifier.align(Alignment.TopEnd).padding(BrinkSpacing.space100).size(30.dp)
                    .background(Color.White, MaterialShapes.Sunny.toShape()), contentAlignment = Alignment.Center) {
                    Icon(BrinkSymbols.Check, null, Modifier.size(18.dp), tint = Color.Black)
                }
            }
        }
    }
}

@Composable
private fun TopicCover(show: Show, polygon: RoundedPolygon, modifier: Modifier) {
    Box(modifier.clip(polygon.toShape()).background(Color.White)) {
        if (show.artworkUrl.isBlank()) {
            Image(painterResource(show.artwork), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        } else {
            val context = LocalContext.current
            val model = remember(context, show.artworkUrl) {
                ImageRequest.Builder(context).data(show.artworkUrl).size(BrinkArtworkSizing.LIBRARY_BUCKET).build()
            }
            AsyncImage(model, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
        }
    }
}
