@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

private data class BrinkTextValue(val text: String, val order: Long?)

/** Small text swaps keep the current label accessible while the outgoing glyphs clear. */
@Composable
internal fun BrinkChangingText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.CenterStart,
    maxLines: Int = 1,
    order: Long? = null,
) {
    if (rememberBrinkDeviceProfile().constrained) {
        Text(text, modifier, style = style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
        return
    }
    val motion = MaterialTheme.motionScheme
    val space = motion.fastSpatialSpec<IntOffset>()
    val fade = motion.fastEffectsSpec<Float>()
    AnimatedContent(BrinkTextValue(text, order), modifier, contentAlignment = alignment, contentKey = { it.text }, transitionSpec = {
        val from = initialState.order
        val to = targetState.order
        val direction = if (from != null && to != null && to < from) -1 else 1
        (fadeIn(fade) + slideInVertically(space) { it * direction / 3 } togetherWith
            fadeOut(fade) + slideOutVertically(space) { -it * direction / 3 })
            .using(SizeTransform(clip = true) { _, _ -> snap() })
    }, label = "Changing text") { value ->
        Text(value.text, Modifier.semantics { if (value.text != text) hideFromAccessibility() },
            style = style.copy(textMotion = TextMotion.Animated), maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

// Split the Material play triangle into two adjacent pieces so each can turn into one pause bar.
private val PlayGlyph = floatArrayOf(8f, 5f, 12f, 7.55f, 12f, 16.45f, 8f, 19f,
    12f, 7.55f, 19f, 12f, 19f, 12f, 12f, 16.45f)
private val PauseGlyph = floatArrayOf(6f, 5f, 10f, 5f, 10f, 19f, 6f, 19f,
    14f, 5f, 18f, 5f, 18f, 19f, 14f, 19f)

/** Reads the spring in draw. The enclosing button owns the play/pause accessibility label. */
@Composable
internal fun BrinkPlaybackGlyph(playing: Boolean, size: Dp = 24.dp) {
    val ink = LocalContentColor.current
    val progress by animateFloatAsState(if (playing) 1f else 0f,
        MaterialTheme.motionScheme.fastEffectsSpec(), label = "Play pause glyph")
    val path = remember { Path() }
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    Box(Modifier.size(size)) {
        Canvas(Modifier.matchParentSize()) {
            val fraction = progress.coerceIn(0f, 1f)
            path.rewind()
            for (piece in 0 until 2) {
                val start = piece * 8
                path.moveTo(lerp(PlayGlyph[start], PauseGlyph[start], fraction),
                    lerp(PlayGlyph[start + 1], PauseGlyph[start + 1], fraction))
                for (point in 1 until 4) {
                    val x = start + point * 2
                    path.lineTo(lerp(PlayGlyph[x], PauseGlyph[x], fraction), lerp(PlayGlyph[x + 1], PauseGlyph[x + 1], fraction))
                }
                path.close()
            }
            scale(this.size.width / 24f, this.size.height / 24f, pivot = Offset.Zero) {
                drawPath(path, ink)
            }
        }
        if (decorative) {
            val sparkle = MaterialShapes.SoftBurst.toShape()
            Box(Modifier.align(Alignment.TopEnd).size(size * .24f).graphicsLayer {
                val fraction = progress.coerceIn(0f, 1f)
                val pulse = 4f * fraction * (1f - fraction)
                alpha = pulse
                scaleX = pulse
                scaleY = pulse
                rotationZ = 30f * fraction
            }.background(ink, sparkle))
        }
    }
}


/** Crossfade the two tiny control visuals without shifting the button or touching its input semantics. */
@Composable
internal fun BrinkTransportGlyph(playing: Boolean, buffering: Boolean, size: Dp, loadingSize: Dp) {
    val ink = LocalContentColor.current
    val glyph: @Composable (Boolean) -> Unit = { waiting ->
        Box(Modifier.size(maxOf(size, loadingSize)).clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
            if (waiting) BrinkControlLoadingIndicator(ink, size = loadingSize)
            else BrinkPlaybackGlyph(playing, size)
        }
    }
    if (rememberBrinkDeviceProfile().constrained) glyph(buffering)
    else Crossfade(buffering, animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "Playback loading", content = glyph)
}
