@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp

internal val LocalBrinkHaptic = staticCompositionLocalOf<(Boolean) -> Unit> { {} }
/** Effective dark mode after the listener's System/Light/Dark choice. */
internal val LocalBrinkDarkTheme = staticCompositionLocalOf { false }
/** Changes after Refresh artwork so visible covers request their images again. */
internal val LocalBrinkArtworkGeneration = staticCompositionLocalOf { 0 }
/** Episode artwork, or the show's artwork on surfaces where the listener turned episode artwork off. */
internal val LocalBrinkEpisodeArtwork = compositionLocalOf<(Episode, BrinkArtworkSurface) -> String> { { episode, _ -> episode.artworkUrl } }

@Composable
internal fun brinkEpisodeArtwork(episode: Episode, surface: BrinkArtworkSurface): String = LocalBrinkEpisodeArtwork.current(episode, surface)

/** One shared instance per mode. ColorScheme has no structural equality, so a fresh copy handed to
 * MaterialTheme (player sheets build one on every recomposition) recomposed the whole subtree. */
internal fun monochromeColors(dark: Boolean): ColorScheme = if (dark) monochromeDark else monochromeLight
private val monochromeLight by lazy(LazyThreadSafetyMode.PUBLICATION) { buildMonochromeColors(false) }
private val monochromeDark by lazy(LazyThreadSafetyMode.PUBLICATION) { buildMonochromeColors(true) }

private fun buildMonochromeColors(dark: Boolean): ColorScheme {
    val ink = if (dark) Color.White else Color.Black
    val paper = if (dark) Color(0xFF101010) else Color.White
    val muted = if (dark) Color(0xFFB8B8B8) else Color(0xFF626262)
    val container = if (dark) Color(0xFF282828) else Color(0xFFF0F0F0)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(primary = ink, onPrimary = paper, primaryContainer = container, onPrimaryContainer = ink,
        secondary = ink, onSecondary = paper, secondaryContainer = container, onSecondaryContainer = ink,
        tertiary = ink, onTertiary = paper, tertiaryContainer = container, onTertiaryContainer = ink,
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceVariant = container, onSurfaceVariant = muted, surfaceTint = Color.Transparent,
        inverseSurface = ink, inverseOnSurface = paper, inversePrimary = paper,
        outline = muted, outlineVariant = if (dark) Color(0xFF3B3B3B) else Color(0xFFE2E2E2),
        surfaceDim = paper, surfaceBright = paper, surfaceContainerLowest = paper,
        surfaceContainerLow = if (dark) Color(0xFF171717) else Color(0xFFFAFAFA),
        surfaceContainer = if (dark) Color(0xFF202020) else Color(0xFFF5F5F5),
        surfaceContainerHigh = container, surfaceContainerHighest = if (dark) Color(0xFF353535) else Color(0xFFE8E8E8),
        primaryFixed = container, primaryFixedDim = container, onPrimaryFixed = ink, onPrimaryFixedVariant = muted,
        secondaryFixed = container, secondaryFixedDim = container, onSecondaryFixed = ink, onSecondaryFixedVariant = muted,
        tertiaryFixed = container, tertiaryFixedDim = container, onTertiaryFixed = ink, onTertiaryFixedVariant = muted)
}

@Composable
internal fun BrinkTheme(state: BrinkState, playbackPosition: State<Long>, content: @Composable () -> Unit) {
    val view = LocalView.current
    val systemDark = isSystemInDarkTheme()
    val dark = when (state.librarySettings.theme) { BrinkThemeMode.System -> systemDark; BrinkThemeMode.Light -> false; BrinkThemeMode.Dark -> true }
    val colors = remember(dark) { monochromeColors(dark) }
    val motion = if (rememberBrinkDeviceProfile().constrained) BrinkStandardMotion else BrinkExpressiveMotion
    val surfaces = state.librarySettings.episodeArtwork
    // A library refresh replaces every Show instance but rarely changes artwork. Keep the previous map (and so
    // the resolver lambda below) when its content is equal: a new lambda invalidates every artwork reader.
    val lastShowArtwork = remember { arrayOfNulls<Map<String, String>>(1) }
    val showArtwork = remember(state.shows) {
        val next = state.shows.associate { it.id to it.artworkUrl }
        (lastShowArtwork[0]?.takeIf { it == next } ?: next).also { lastShowArtwork[0] = it }
    }
    val artwork = remember(surfaces, showArtwork) { { episode: Episode, surface: BrinkArtworkSurface ->
        if (surface in surfaces) episode.artworkUrl else showArtwork[episode.showId]?.takeIf { it.isNotBlank() } ?: episode.artworkUrl } }
    // Keep the haptics callbacks stable and read the latest toggle at call time.
    val hapticsEnabled by rememberUpdatedState(state.haptics)
    val platformFeedback = LocalHapticFeedback.current
    val materialFeedback = remember(platformFeedback, view) { object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (!hapticsEnabled) return
            // Material's own long-press, toggle and slider haptics take the same basic-motor path as Brink's.
            if (BrinkHapticMotor.of(view.context).rich) platformFeedback.performHapticFeedback(hapticFeedbackType)
            else view.brinkFeedback(brinkHapticFor(hapticFeedbackType))
        }
    } }
    val feedback: (BrinkHaptic) -> Unit = remember(view) { { event -> if (hapticsEnabled) view.brinkFeedback(event) } }
    val confirmFeedback: (Boolean) -> Unit = remember(feedback) { { confirm -> feedback(if (confirm) BrinkHaptic.Confirm else BrinkHaptic.Press) } }
    CompositionLocalProvider(LocalHapticFeedback provides materialFeedback, LocalBrinkFeedback provides feedback,
        LocalBrinkDarkTheme provides dark, LocalBrinkEpisodeArtwork provides artwork, LocalBrinkArtworkGeneration provides state.artworkGeneration,
        LocalBrinkHaptic provides confirmFeedback, LocalBrinkPlaybackPosition provides playbackPosition) {
        MaterialExpressiveTheme(colorScheme = colors, motionScheme = motion, typography = BrinkAppTypography,
            shapes = BrinkAppShapes, content = content)
    }
}

private val BrinkAppTypography = brinkTypography()
private val BrinkAppShapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp))
private val BrinkExpressiveMotion = MotionScheme.expressive()
private val BrinkStandardMotion = MotionScheme.standard()
