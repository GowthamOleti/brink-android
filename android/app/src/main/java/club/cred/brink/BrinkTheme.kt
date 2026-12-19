@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.unit.dp

internal val LocalBrinkReleaseTime = staticCompositionLocalOf {
    java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT).withZone(java.time.ZoneId.systemDefault())
}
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
internal fun monochromeColors(dark: Boolean): ColorScheme =
    monochromeSchemes[(if (dark) 3 else 0) + BrinkContrast.level.ordinal]
private val monochromeSchemes by lazy(LazyThreadSafetyMode.PUBLICATION) {
    listOf(false, true).flatMap { dark -> BrinkContrastLevel.entries.map { buildMonochromeColors(dark, it) } }
}

/** M3's three contrast levels (Android 14+ Settings > Accessibility > Colour and motion > Contrast). */
internal enum class BrinkContrastLevel { Standard, Medium, High }

internal object BrinkContrast {
    /** Snapshot state, so every scheme reader recomposes when the listener changes the system setting. */
    var increased by mutableStateOf(false)
    val level get() = if (increased) BrinkContrastLevel.High else systemLevel
    private var systemLevel by mutableStateOf(BrinkContrastLevel.Standard)

    /** Medium starts at 0.5 and High at 1.0 on the platform's -1..1 scale; lower values keep Standard. */
    internal fun levelFor(platformContrast: Float) = when {
        platformContrast >= .75f -> BrinkContrastLevel.High
        platformContrast >= .25f -> BrinkContrastLevel.Medium
        else -> BrinkContrastLevel.Standard
    }

    fun observe(context: android.content.Context) {
        if (android.os.Build.VERSION.SDK_INT < 34) return
        val modes = context.getSystemService(android.app.UiModeManager::class.java) ?: return
        systemLevel = levelFor(modes.contrast)
        modes.addContrastChangeListener(context.mainExecutor) { systemLevel = levelFor(it) }
    }
}

/**
 * Static baseline scheme: neutral greys only, with every role in its M3 pairing. Higher contrast levels
 * strengthen text, icons and boundaries (on-surface-variant, outline, outline variant) and leave
 * containers alone, as M3 does for cards.
 */
internal fun buildMonochromeColors(dark: Boolean, contrast: BrinkContrastLevel = BrinkContrastLevel.Standard): ColorScheme {
    val ink = if (dark) Color.White else Color.Black
    val paper = if (dark) Color(0xFF101010) else Color.White
    val muted = when (contrast) {
        BrinkContrastLevel.Standard -> if (dark) Color(0xFFB8B8B8) else Color(0xFF626262)
        BrinkContrastLevel.Medium -> if (dark) Color(0xFFD4D4D4) else Color(0xFF4A4A4A)
        BrinkContrastLevel.High -> if (dark) Color(0xFFEDEDED) else Color(0xFF2B2B2B)
    }
    // Outline marks important boundaries and needs 3:1 against surface at every level.
    val outline = when (contrast) {
        BrinkContrastLevel.Standard -> muted
        BrinkContrastLevel.Medium -> if (dark) Color(0xFFA8A8A8) else Color(0xFF5C5C5C)
        BrinkContrastLevel.High -> if (dark) Color(0xFFD4D4D4) else Color(0xFF3A3A3A)
    }
    val outlineVariant = when (contrast) {
        BrinkContrastLevel.Standard -> if (dark) Color(0xFF3B3B3B) else Color(0xFFE2E2E2)
        BrinkContrastLevel.Medium -> if (dark) Color(0xFF6A6A6A) else Color(0xFFBDBDBD)
        BrinkContrastLevel.High -> if (dark) Color(0xFFA8A8A8) else Color(0xFF5C5C5C)
    }
    val container = if (dark) Color(0xFF282828) else Color(0xFFF0F0F0)
    val tonal = if (dark) Color(0xFF353535) else Color(0xFFE8E8E8)
    // Fixed roles keep one tone in light and dark themes (tones 90/80 with 10/30 ink).
    val fixed = Color(0xFFE2E2E2)
    val fixedDim = Color(0xFFC6C6C6)
    val onFixed = Color(0xFF1B1B1B)
    val onFixedVariant = Color(0xFF474747)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(primary = ink, onPrimary = paper, primaryContainer = container, onPrimaryContainer = ink,
        secondary = ink, onSecondary = paper, secondaryContainer = tonal, onSecondaryContainer = ink,
        tertiary = ink, onTertiary = paper, tertiaryContainer = container, onTertiaryContainer = ink,
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceVariant = tonal, onSurfaceVariant = muted, surfaceTint = Color.Transparent,
        inverseSurface = ink, inverseOnSurface = paper, inversePrimary = paper,
        outline = outline, outlineVariant = outlineVariant,
        // Dim is the dimmest surface and bright the brightest, in both themes.
        surfaceDim = if (dark) paper else Color(0xFFE0E0E0),
        surfaceBright = if (dark) Color(0xFF363636) else paper,
        surfaceContainerLowest = if (dark) Color(0xFF0B0B0B) else paper,
        surfaceContainerLow = if (dark) Color(0xFF171717) else Color(0xFFFAFAFA),
        surfaceContainer = if (dark) Color(0xFF202020) else Color(0xFFF5F5F5),
        surfaceContainerHigh = container, surfaceContainerHighest = tonal,
        primaryFixed = fixed, primaryFixedDim = fixedDim, onPrimaryFixed = onFixed, onPrimaryFixedVariant = onFixedVariant,
        secondaryFixed = fixed, secondaryFixedDim = fixedDim, onSecondaryFixed = onFixed, onSecondaryFixedVariant = onFixedVariant,
        tertiaryFixed = fixed, tertiaryFixedDim = fixedDim, onTertiaryFixed = onFixed, onTertiaryFixedVariant = onFixedVariant)
}

/** Shared by appearance settings, auxiliary pages and the monochrome app theme. */
internal const val BRINK_DARK_MODE_AVAILABLE = true

internal fun brinkResolveDarkTheme(mode: BrinkThemeMode, systemDark: Boolean): Boolean =
    BRINK_DARK_MODE_AVAILABLE && when (mode) {
        BrinkThemeMode.System -> systemDark
        BrinkThemeMode.Light -> false
        BrinkThemeMode.Dark -> true
    }

@Composable
internal fun BrinkTheme(state: BrinkState, playbackPosition: State<Long>, content: @Composable () -> Unit) {
    val view = LocalView.current
    val systemDark = isSystemInDarkTheme()
    val dark = brinkResolveDarkTheme(state.librarySettings.theme, systemDark)
    val experienceState = rememberBrinkExperience()
    val experience = experienceState.value
    SideEffect { BrinkContrast.increased = experience.highContrast }
    val contrast = BrinkContrast.level
    val systemMotionOff = rememberSystemMotionOff()
    val baseProfile = remember(view) { BrinkDeviceProfile.from(view.context.applicationContext) }
    val animateTheme = !systemMotionOff && !experience.reduceAnimations && !baseProfile.constrained
    val motion = brinkMotionScheme(animateTheme)
    val darkFraction by animateFloatAsState(
        targetValue = if (dark) 1f else 0f,
        animationSpec = if (animateTheme) motion.slowEffectsSpec() else snap(),
        label = "Theme fade",
    )
    // Once settled at 0f or 1f, return the shared singleton scheme so idle recompositions stay zero-cost.
    val colors = remember(dark, contrast, darkFraction) {
        when {
            darkFraction <= 0.001f -> monochromeColors(false)
            darkFraction >= 0.999f -> monochromeColors(true)
            else -> lerpMonochromeColors(monochromeColors(false), monochromeColors(true), darkFraction)
        }
    }
    val surfaces = state.librarySettings.episodeArtwork
    // A library refresh replaces every Show instance but rarely changes artwork. Keep the previous map (and so
    // the resolver lambda below) when its content is equal: a new lambda invalidates every artwork reader.
    val lastShowArtwork = remember { arrayOfNulls<Map<String, String>>(1) }
    val showArtwork = remember(state.shows) {
        val next = state.shows.associate { it.id to it.artworkUrl }
        (lastShowArtwork[0]?.takeIf { it == next } ?: next).also { lastShowArtwork[0] = it }
    }
    val artwork = remember(showArtwork) { { episode: Episode, _: BrinkArtworkSurface ->
        episode.artworkUrl.ifBlank { showArtwork[episode.showId].orEmpty() } } }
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
    val systemWeight = if (android.os.Build.VERSION.SDK_INT >= 31) LocalConfiguration.current.fontWeightAdjustment else 0
    val systemBold = brinkSystemBold(systemWeight)
    val typography = when {
        systemBold -> BrinkSystemBoldTypography
        brinkNeedsBoldTypography(experience.boldText, systemWeight) -> BrinkBoldTypography
        else -> BrinkAppTypography
    }
    CompositionLocalProvider(LocalBrinkAssistiveNavigation provides rememberAssistiveNavigation(),
        LocalBrinkExperience provides experienceState, LocalBrinkSystemBold provides systemBold,
        LocalBrinkSystemMotionOff provides systemMotionOff, LocalHapticFeedback provides materialFeedback, LocalBrinkFeedback provides feedback,
        LocalBrinkReleaseTime provides rememberReleaseTimeFormatter(java.time.ZoneId.systemDefault()),
        LocalBrinkDarkTheme provides dark, LocalBrinkEpisodeArtwork provides artwork, LocalBrinkArtworkGeneration provides state.artworkGeneration,
        LocalBrinkHaptic provides confirmFeedback, LocalBrinkPlaybackPosition provides playbackPosition) {
        MaterialExpressiveTheme(colorScheme = colors, motionScheme = motion, typography = typography,
            shapes = BrinkAppShapes, content = content)
    }
}

private fun lerpMonochromeColors(light: ColorScheme, dark: ColorScheme, fraction: Float): ColorScheme = light.copy(
    primary = lerp(light.primary, dark.primary, fraction),
    onPrimary = lerp(light.onPrimary, dark.onPrimary, fraction),
    primaryContainer = lerp(light.primaryContainer, dark.primaryContainer, fraction),
    onPrimaryContainer = lerp(light.onPrimaryContainer, dark.onPrimaryContainer, fraction),
    secondary = lerp(light.secondary, dark.secondary, fraction),
    onSecondary = lerp(light.onSecondary, dark.onSecondary, fraction),
    secondaryContainer = lerp(light.secondaryContainer, dark.secondaryContainer, fraction),
    onSecondaryContainer = lerp(light.onSecondaryContainer, dark.onSecondaryContainer, fraction),
    tertiary = lerp(light.tertiary, dark.tertiary, fraction),
    onTertiary = lerp(light.onTertiary, dark.onTertiary, fraction),
    tertiaryContainer = lerp(light.tertiaryContainer, dark.tertiaryContainer, fraction),
    onTertiaryContainer = lerp(light.onTertiaryContainer, dark.onTertiaryContainer, fraction),
    background = lerp(light.background, dark.background, fraction),
    onBackground = lerp(light.onBackground, dark.onBackground, fraction),
    surface = lerp(light.surface, dark.surface, fraction),
    onSurface = lerp(light.onSurface, dark.onSurface, fraction),
    surfaceVariant = lerp(light.surfaceVariant, dark.surfaceVariant, fraction),
    onSurfaceVariant = lerp(light.onSurfaceVariant, dark.onSurfaceVariant, fraction),
    inverseSurface = lerp(light.inverseSurface, dark.inverseSurface, fraction),
    inverseOnSurface = lerp(light.inverseOnSurface, dark.inverseOnSurface, fraction),
    inversePrimary = lerp(light.inversePrimary, dark.inversePrimary, fraction),
    outline = lerp(light.outline, dark.outline, fraction),
    outlineVariant = lerp(light.outlineVariant, dark.outlineVariant, fraction),
    surfaceDim = lerp(light.surfaceDim, dark.surfaceDim, fraction),
    surfaceBright = lerp(light.surfaceBright, dark.surfaceBright, fraction),
    surfaceContainerLowest = lerp(light.surfaceContainerLowest, dark.surfaceContainerLowest, fraction),
    surfaceContainerLow = lerp(light.surfaceContainerLow, dark.surfaceContainerLow, fraction),
    surfaceContainer = lerp(light.surfaceContainer, dark.surfaceContainer, fraction),
    surfaceContainerHigh = lerp(light.surfaceContainerHigh, dark.surfaceContainerHigh, fraction),
    surfaceContainerHighest = lerp(light.surfaceContainerHighest, dark.surfaceContainerHighest, fraction),
)

private val BrinkBoldTypography by lazy { brinkTypography(bold = true) }
private val BrinkSystemBoldTypography by lazy { brinkTypography(systemBold = true) }
private val BrinkAppTypography = brinkTypography()
internal val BrinkAppShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(12.dp),
    large = RoundedCornerShape(16.dp),
    largeIncreased = RoundedCornerShape(20.dp),
    extraLarge = RoundedCornerShape(28.dp),
    extraLargeIncreased = RoundedCornerShape(32.dp),
    extraExtraLarge = RoundedCornerShape(48.dp),
)
internal fun brinkMotionScheme(decorativeEffects: Boolean): MotionScheme =
    if (decorativeEffects) BrinkExpressiveMotion else BrinkStandardMotion

private val BrinkStandardMotion = MotionScheme.standard()

private val BrinkExpressiveMotion = MotionScheme.expressive()
