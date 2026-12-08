@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.toPath
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon

/**
 * Material 3 Expressive shape roles. Library polygons are only used in square slots, where they
 * keep their proportions; buttons whose width follows a connected button group morph corners instead.
 */
internal object BrinkShapes {
    val Avatar: RoundedPolygon get() = MaterialShapes.Cookie4Sided
    val StatusBadge: RoundedPolygon get() = MaterialShapes.Sunny
    val EmptyState: RoundedPolygon get() = MaterialShapes.Cookie6Sided
    val StatsHero: RoundedPolygon get() = MaterialShapes.Cookie12Sided
    val RecapHero: RoundedPolygon get() = MaterialShapes.SoftBurst
    /** Speed, trimmed silence, skipping and intro/outro skips, in that order. */
    val TimeSaved: List<RoundedPolygon> get() = listOf(MaterialShapes.Cookie4Sided, MaterialShapes.Clover4Leaf,
        MaterialShapes.Gem, MaterialShapes.Cookie6Sided)
    /** Cover cut-outs on the Continue listening rail, cycled by position. */
    val ContinueCovers: List<RoundedPolygon> get() = listOf(MaterialShapes.Cookie9Sided, MaterialShapes.Clover4Leaf,
        MaterialShapes.Cookie4Sided, MaterialShapes.Sunny, MaterialShapes.Cookie6Sided)
    /** Page indicators under the Inbox hero carousel; bold silhouettes that read clearly at small sizes. */
    val HeroIndicators: List<RoundedPolygon> get() = listOf(
        MaterialShapes.Cookie4Sided, MaterialShapes.Sunny, MaterialShapes.Clover4Leaf, MaterialShapes.Gem,
        MaterialShapes.Cookie6Sided, MaterialShapes.SoftBurst, MaterialShapes.Flower, MaterialShapes.PuffyDiamond,
    )
    /** Ranks one to five in a top-shows list. */
    val Ranks: List<RoundedPolygon> get() = listOf(MaterialShapes.Sunny, MaterialShapes.Cookie9Sided,
        MaterialShapes.Clover8Leaf, MaterialShapes.Flower, MaterialShapes.Puffy)
    /** More buttons on episode cards; [episodeMore] picks one per episode. Only near-square, soft library shapes. */
    val EpisodeMore: List<RoundedPolygon> get() = listOf(MaterialShapes.Cookie4Sided, MaterialShapes.Cookie6Sided,
        MaterialShapes.Cookie7Sided, MaterialShapes.Cookie9Sided, MaterialShapes.Cookie12Sided, MaterialShapes.Clover4Leaf,
        MaterialShapes.Clover8Leaf, MaterialShapes.Sunny, MaterialShapes.Gem, MaterialShapes.Pentagon, MaterialShapes.Puffy,
        MaterialShapes.PuffyDiamond, MaterialShapes.SoftBurst, MaterialShapes.Flower)
    /** Stable for an episode (String.hashCode is fixed by the JVM spec), so a card keeps its shape across launches. */
    fun episodeMoreIndex(episodeId: String, count: Int): Int = (episodeId.hashCode() and Int.MAX_VALUE) % count
    fun episodeMore(episodeId: String): RoundedPolygon = EpisodeMore.let { it[episodeMoreIndex(episodeId, it.size)] }
}

/** A library-polygon morph scaled to its square slot. Polygons are normalised, so progress stays within the slot. */
internal class BrinkMorphShape(private val morph: Morph, private val progress: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress.coerceIn(0f, 1f), Path())
        path.transform(Matrix().apply { scale(size.width, size.height) })
        return Outline.Generic(path)
    }
}

/**
 * Hero badge that morphs from [from] into [to] with a quarter-turn settle when it first appears. The morph
 * runs in the layer only (no recomposition per frame); low-RAM devices draw the settled shape directly.
 */
@Composable
internal fun BrinkMorphingBadge(
    from: RoundedPolygon,
    to: RoundedPolygon,
    containerColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 112.dp,
    content: @Composable () -> Unit
) {
    val animate = rememberBrinkDeviceProfile().decorativeEffects
    if (!animate) {
        BrinkShapedBadge(to, containerColor, modifier, size, content)
        return
    }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    val morph = remember(from, to) { Morph(from, to) }
    val progress = remember(morph) { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, spec) }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Box(Modifier.matchParentSize().graphicsLayer {
            val value = progress.value
            rotationZ = (1f - value) * -90f
            shape = BrinkMorphShape(morph, value)
            clip = true
        }.background(containerColor))
        content()
    }
}

/** Icon or monogram centred in a static library shape; the path is built once per polygon and size. */
@Composable
internal fun BrinkShapedBadge(
    polygon: RoundedPolygon,
    containerColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp,
    content: @Composable () -> Unit
) {
    Box(modifier.size(size).background(containerColor, polygon.toShape()), contentAlignment = Alignment.Center) { content() }
}

@Composable
internal fun BrinkShapedIcon(
    icon: ImageVector,
    polygon: RoundedPolygon,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 56.dp
) {
    BrinkShapedBadge(polygon, containerColor, modifier, size) {
        Icon(icon, null, Modifier.size(size * 0.45f), tint = contentColor)
    }
}

/**
 * Play/pause state morph: a full pill while paused, a rounded square while playing, tighter on press.
 * Corner morphs stay proportional at any width, so the play button keeps its button-group expansion.
 */
@Composable
internal fun rememberBrinkPlayPauseShape(playing: Boolean, pressed: Boolean, height: Dp): Shape {
    val corner by animateDpAsState(playPauseOuterCorner(playing, pressed, height),
        MaterialTheme.motionScheme.fastSpatialSpec(), label = "brinkPlayPauseCorner")
    return remember(corner) { RoundedCornerShape(corner) }
}

/**
 * Same morph for a play button that leads a connected button group: only the outer (start) corners
 * follow the play state, while the inner joined corners stay tight so the group still reads as one.
 */
@Composable
internal fun rememberBrinkConnectedPlayPauseShape(playing: Boolean, pressed: Boolean, height: Dp): Shape {
    val spec = MaterialTheme.motionScheme.fastSpatialSpec<Dp>()
    val outer by animateDpAsState(playPauseOuterCorner(playing, pressed, height), spec, label = "brinkPlayPauseOuter")
    val inner by animateDpAsState(if (pressed) 4.dp else 8.dp, spec, label = "brinkPlayPauseInner")
    return remember(outer, inner) {
        RoundedCornerShape(topStart = outer, bottomStart = outer, topEnd = inner, bottomEnd = inner)
    }
}

/** Keep a center transport visually connected to both of its neighbors in either playback state. */
@Composable
internal fun rememberBrinkCenterPlayPauseShape(playing: Boolean): Shape {
    val target = if (playing) 8.dp else 16.dp
    if (!rememberBrinkDeviceProfile().decorativeEffects) return RoundedCornerShape(target)
    val corner by animateDpAsState(target, MaterialTheme.motionScheme.fastSpatialSpec(), label = "brinkCenterPlayPause")
    return remember(corner) { RoundedCornerShape(corner) }
}

private fun playPauseOuterCorner(playing: Boolean, pressed: Boolean, height: Dp): Dp = when {
    pressed -> height * 0.2f
    playing -> height * 0.3f
    else -> height / 2
}

/** Buffering inside a filled control: the expressive morphing indicator, or a plain spinner on low-RAM devices. */
@Composable
internal fun BrinkControlLoadingIndicator(color: Color, modifier: Modifier = Modifier, size: Dp = 36.dp) {
    if (rememberBrinkDeviceProfile().constrained) CircularProgressIndicator(modifier.size(size * 0.78f), color = color)
    else LoadingIndicator(modifier.size(size), color = color)
}

/**
 * The More button on episode cards: a Material 3 Expressive library shape chosen per episode, so neighbouring cards
 * differ while each episode keeps its own. Pressing morphs it toward a circle and back with the spatial spring; the
 * morph runs in the layer (no recomposition per frame). Low-RAM devices draw the static shape.
 */
@Composable
internal fun BrinkEpisodeMoreButton(
    episodeId: String,
    contentDescription: String,
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val polygon = remember(episodeId) { BrinkShapes.episodeMore(episodeId) }
    val interaction = remember { MutableInteractionSource() }
    val outline = if (rememberBrinkDeviceProfile().decorativeEffects) {
        val pressed by interaction.collectIsPressedAsState()
        val morph = remember(polygon) { Morph(polygon, MaterialShapes.Circle) }
        val progress = animateFloatAsState(if (pressed) 1f else 0f, MaterialTheme.motionScheme.fastSpatialSpec(),
            label = "More button morph")
        Modifier.graphicsLayer {
            val value = progress.value
            shape = BrinkMorphShape(morph, value)
            clip = true
            val scale = 1f - .08f * value
            scaleX = scale; scaleY = scale
        }
    } else {
        Modifier.clip(polygon.toShape())
    }
    FilledTonalIconButton(onClick = onClick, enabled = enabled, interactionSource = interaction,
        modifier = modifier.size(48.dp).then(outline),
        shapes = IconButtonDefaults.shapes(shape = RectangleShape, pressedShape = RectangleShape),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = containerColor, contentColor = contentColor)) {
        Icon(icon, contentDescription)
    }
}
