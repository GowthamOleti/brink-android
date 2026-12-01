@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.PlaylistAdd
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlin.math.roundToInt
import androidx.graphics.shapes.RoundedPolygon

@Composable
internal fun BrinkCollectionToolbar(
    title: String,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(modifier.fillMaxWidth().heightIn(min = 56.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).padding(end = BrinkSpacing.small).semantics { heading() },
            style = MaterialTheme.typography.headlineSmallEmphasized)
        actions()
        if (onClose != null) ActionIcon(Icons.Default.Close, stringResource(R.string.brink_adaptive_close_sheet), onClick = onClose)
    }
}

@Composable
internal fun BrinkCollectionMenu(
    label: String,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    Box {
        ActionIcon(Icons.Default.MoreVert, label, enabled = enabled) { onExpandedChange(true) }
        DropdownMenu(expanded, onDismissRequest = { onExpandedChange(false) }, content = content)
    }
}

@Composable
internal fun BrinkCollectionSearch(query: String, placeholder: String, requestFocus: Boolean,
    onFocusRequested: () -> Unit, onQuery: (String) -> Unit) {
    val requester = remember { FocusRequester() }
    BrinkPageSearchField(query, placeholder, Modifier.focusRequester(requester), onQuery)
    LaunchedEffect(requestFocus) {
        if (requestFocus) {
            requester.requestFocus()
            onFocusRequested()
        }
    }
}

/**
 * [textInset] is how far, as a share of the tile's width, each side of the text stays from the tile edge. The soft
 * burst's inner points reach about a third of the way in, so a full-width line ("Nothing kept close yet") was cut
 * off at both ends; the cookies and the clover keep the plain padding.
 */
internal enum class BrinkLibraryCollection(
    val title: String, val icon: ImageVector, val shape: RoundedPolygon, val accent: Int, val textInset: Float = 0f,
) {
    Downloads("Downloads", Icons.Default.Download, MaterialShapes.Cookie4Sided, 2),
    Liked("Liked", Icons.Default.Favorite, MaterialShapes.SoftBurst, 3, textInset = .2f),
    Bookmarks("Bookmarks", Icons.Default.BookmarkBorder, MaterialShapes.Cookie9Sided, 0),
    Playlists("Playlists", Icons.AutoMirrored.Filled.QueueMusic, MaterialShapes.Clover4Leaf, 4),
}

/** Insets the content horizontally by [fraction] of the available width on each side, never below [minimum]. */
internal fun Modifier.brinkFractionalInset(fraction: Float, minimum: Dp): Modifier = layout { measurable, constraints ->
    val inset = maxOf((constraints.maxWidth * fraction).roundToInt(), minimum.roundToPx())
    val placeable = measurable.measure(constraints.offset(horizontal = -2 * inset))
    layout((placeable.width + 2 * inset).coerceIn(constraints.minWidth, constraints.maxWidth), placeable.height) {
        placeable.place(inset, 0)
    }
}

@Composable
internal fun BrinkCollectionTopBar(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Box(Modifier.fillMaxWidth().padding(top = LocalBrinkPageTopInset.current)) {
        // The title and Back stay reachable as artwork and results scroll beneath them.
        if (onBack != null) BrinkDetailTopBar(title, onBack, actions = actions)
        else BrinkCollectionToolbar(title, onClose = null, modifier = Modifier.padding(horizontal = BrinkSpacing.large), actions = actions)
    }
}

@Composable
internal fun BrinkCollectionHero(
    title: String,
    category: String,
    summary: String,
    artwork: List<Episode>,
    icon: ImageVector,
    playLabel: String,
    enabled: Boolean,
    onPlay: (() -> Unit)?,
    onPlayLater: (() -> Unit)?,
    queueIsLimited: Boolean = false,
    backdrop: RoundedPolygon = MaterialShapes.SoftBurst,
    backdropColor: Color? = null,
    coverSide: Dp = 160.dp,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
    ) {
        BrinkCollectionArtworkFan(artwork, icon, Modifier.fillMaxWidth().height(240.dp), side = coverSide, backdrop = backdrop, backdropColor = backdropColor)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(category, style = MaterialTheme.typography.labelMediumEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
            Text(title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineLargeEmphasized, textAlign = TextAlign.Center)
            Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center)
        }
        if (onPlay != null) {
            val feedback = LocalBrinkFeedback.current
            val surface = MaterialTheme.colorScheme.background
            val playFill = artwork.firstOrNull()?.let {
                rememberEpisodePlayTint(it.artwork, brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists), surface)
            } ?: MaterialTheme.colorScheme.primary
            val playColors = ButtonDefaults.buttonColors(containerColor = playFill, contentColor = BrinkArtworkTones.ink(playFill))
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val laterLabel = stringResource(if (queueIsLimited) R.string.brink_collection_play_later_limited else R.string.brink_collection_play_later)
            if (onPlayLater == null || LocalDensity.current.fontScale >= 1.4f) {
                Button(onClick = { feedback(BrinkHaptic.Press); onPlay() }, enabled = enabled,
                    modifier = Modifier.widthIn(max = 440.dp).fillMaxWidth().heightIn(min = 56.dp),
                    colors = playColors, shape = rememberBrinkPlayPauseShape(playing = false, pressed, 56.dp),
                    interactionSource = interaction) {
                    Icon(Icons.Default.PlayArrow, null)
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(playLabel, style = MaterialTheme.typography.labelLargeEmphasized)
                }
                if (onPlayLater != null) FilledTonalButton(onClick = {
                    feedback(BrinkHaptic.Press)
                    onPlayLater()
                }, enabled = enabled, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null)
                    Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                    Text(laterLabel)
                }
            } else {
                Row(Modifier.widthIn(max = 440.dp).fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    Button(
                        onClick = { feedback(BrinkHaptic.Press); onPlay() },
                        enabled = enabled,
                        modifier = Modifier.weight(1.15f).heightIn(min = 56.dp).fillMaxHeight(),
                        colors = playColors,
                        shape = rememberBrinkConnectedPlayPauseShape(playing = false, pressed, 56.dp),
                        interactionSource = interaction,
                    ) {
                        Icon(Icons.Default.PlayArrow, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(playLabel, style = MaterialTheme.typography.labelLargeEmphasized)
                    }
                    FilledTonalButton(
                        onClick = { feedback(BrinkHaptic.Press); onPlayLater() },
                        enabled = enabled,
                        modifier = Modifier.weight(1f).heightIn(min = 56.dp).fillMaxHeight(),
                        shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                            pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.PlaylistAdd, null, Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(laterLabel)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkCollectionArtworkFan(episodes: List<Episode>, icon: ImageVector, modifier: Modifier, side: Dp,
    backdrop: RoundedPolygon = MaterialShapes.SoftBurst, backdropColor: Color? = null) {
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val artworkFor = LocalBrinkEpisodeArtwork.current
    val artwork = remember(episodes, decorative, artworkFor) {
        episodes.asSequence().map { it.artwork to artworkFor(it, BrinkArtworkSurface.Lists) }
            .filter { (drawable, url) -> drawable != 0 || url.isNotBlank() }
            .distinct().take(if (decorative) 3 else 1).toList()
    }
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val tile = minOf(side, maxWidth * .65f, maxHeight * .78f)
        if (artwork.isEmpty()) {
            BrinkShapedIcon(icon, MaterialShapes.Cookie4Sided, MaterialTheme.colorScheme.surfaceContainer,
                MaterialTheme.colorScheme.onSurfaceVariant, size = tile.coerceAtMost(96.dp))
        } else {
            // A coloured backdrop frames the stack, as on the Library cards, so it fills the fan's height.
            if (decorative) BrinkShapedBadge(backdrop, backdropColor ?: MaterialTheme.colorScheme.surfaceContainer,
                size = if (backdropColor != null) minOf(maxWidth, maxHeight) else minOf(tile * 1.4f, maxWidth, maxHeight)) {}
            val slots = if (decorative) List(3) { artwork.getOrElse(it) { artwork.first() } } else artwork
            val decodeSize = with(LocalDensity.current) { tile.roundToPx().coerceIn(1, if (decorative) 384 else 224) }
            slots.forEachIndexed { index, (drawable, url) ->
                val transform = when {
                    slots.size == 1 -> Modifier
                    index == 0 -> Modifier.offset(x = tile * -.20f, y = tile * -.08f).rotate(-12f)
                    index == 1 -> Modifier.offset(x = tile * .18f, y = tile * -.02f).rotate(10f)
                    else -> Modifier.offset(y = tile * .08f).rotate(-3f)
                }
                val corner = tile * .13f
                Cover(drawable, transform, size = tile, artworkUrl = url,
                    cornerRadius = corner, decodeSizePx = decodeSize,
                    sampleColorsFromImage = index == 0)
            }
        }
    }
}

@Composable
internal fun BrinkCollectionEpisodeCard(content: @Composable () -> Unit) {
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.small),
        shape = MaterialTheme.shapes.extraLarge,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        content = content,
    )
}
