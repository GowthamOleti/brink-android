@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.animate
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces

/** Interpolate opaque sampled light in a common linear space, then encode for the destination. */
internal fun brinkArtworkBlend(from: Color, to: Color, fraction: Float): Color {
    if (fraction <= 0f || from == to) return from
    if (fraction >= 1f) return to
    val linear = ColorSpaces.LinearExtendedSrgb
    val a = from.convert(linear)
    val b = to.convert(linear)
    fun mix(x: Float, y: Float) = x + (y - x) * fraction
    return Color(mix(a.red, b.red), mix(a.green, b.green), mix(a.blue, b.blue),
        mix(a.alpha, b.alpha), linear).convert(to.colorSpace)
}

@Composable
internal fun rememberArtworkTransitionColor(target: Color): Color {
    if (!rememberBrinkDeviceProfile().decorativeEffects) return target
    val spec = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    var shown by remember { mutableStateOf(target) }
    LaunchedEffect(target) {
        val start = shown
        if (start != target) animate(0f, 1f, animationSpec = spec) { fraction, _ ->
            shown = brinkArtworkBlend(start, target, fraction)
        }
    }
    return shown
}

/** Keep colour updates inside this destination. Once a cover settles there is no animation clock. */
@Composable
internal fun BrinkArtworkTheme(target: BrinkEdgeArtworkTheme, content: @Composable (BrinkEdgeArtworkTheme) -> Unit) {
    val page = rememberArtworkTransitionColor(target.colors.background)
    val top = rememberArtworkTransitionColor(target.top)
    val play = rememberArtworkTransitionColor(target.playColor)
    val theme = remember(target, page, top, play) {
        val ink = BrinkArtworkTones.ink(page)
        val colors = if (page == target.colors.background) target.colors else target.colors.copy(
            background = page, surface = page, onBackground = ink, onSurface = ink,
            onSurfaceVariant = ink, outline = ink, outlineVariant = ink.copy(alpha = .12f),
            surfaceDim = page, surfaceBright = page, surfaceContainerLowest = page,
        )
        BrinkEdgeArtworkTheme(colors, top, if (play == target.playColor && page == target.colors.background) play
            else BrinkArtworkTones.actionFill(page, play))
    }
    MaterialTheme(colorScheme = theme.colors) { content(theme) }
}
