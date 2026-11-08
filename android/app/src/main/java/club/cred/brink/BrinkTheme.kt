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

internal fun monochromeColors(dark: Boolean): ColorScheme {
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
internal fun BrinkTheme(state: BrinkState, content: @Composable () -> Unit) {
    val view = LocalView.current
    val colors = monochromeColors(isSystemInDarkTheme())
    val platformFeedback = LocalHapticFeedback.current
    val materialFeedback = remember(state.haptics, platformFeedback) { object : HapticFeedback {
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (state.haptics) platformFeedback.performHapticFeedback(hapticFeedbackType)
        }
    } }
    val feedback: (BrinkHaptic) -> Unit = { event -> if (state.haptics) view.brinkFeedback(event) }
    CompositionLocalProvider(LocalHapticFeedback provides materialFeedback, LocalBrinkFeedback provides feedback,
        LocalBrinkHaptic provides { confirm -> feedback(if (confirm) BrinkHaptic.Confirm else BrinkHaptic.Press) }) {
        MaterialExpressiveTheme(colorScheme = colors, typography = brinkTypography(),
            shapes = Shapes(small = RoundedCornerShape(8.dp), medium = RoundedCornerShape(12.dp), large = RoundedCornerShape(16.dp)),
            content = content)
    }
}
