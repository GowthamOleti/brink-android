package club.cred.brink.wear

import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.MotionScheme

/**
 * Monochrome Brink chrome on the watch: black canvas, white primary controls, neutral grey surfaces.
 * Wear OS is always dark, so there is no light variant. Error keeps the platform default for legibility.
 */
private val BrinkWatchColors = ColorScheme(
    primary = Color(0xFFFFFFFF),
    primaryDim = Color(0xFFE6E6E6),
    primaryContainer = Color(0xFF3A3A3A),
    onPrimary = Color(0xFF000000),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFFDADADA),
    secondaryDim = Color(0xFFC4C4C4),
    secondaryContainer = Color(0xFF2B2B2B),
    onSecondary = Color(0xFF000000),
    onSecondaryContainer = Color(0xFFF2F2F2),
    tertiary = Color(0xFFBDBDBD),
    tertiaryDim = Color(0xFFA8A8A8),
    tertiaryContainer = Color(0xFF333333),
    onTertiary = Color(0xFF000000),
    onTertiaryContainer = Color(0xFFF2F2F2),
    surfaceContainerLow = Color(0xFF121212),
    surfaceContainer = Color(0xFF1E1E1E),
    surfaceContainerHigh = Color(0xFF292929),
    onSurface = Color(0xFFFFFFFF),
    onSurfaceVariant = Color(0xFFBDBDBD),
    outline = Color(0xFF8C8C8C),
    outlineVariant = Color(0xFF404040),
    background = Color(0xFF000000),
    onBackground = Color(0xFFFFFFFF),
)

@Composable
fun BrinkWatchTheme(content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = BrinkWatchColors, motionScheme = MotionScheme.expressive(), content = content)
}
