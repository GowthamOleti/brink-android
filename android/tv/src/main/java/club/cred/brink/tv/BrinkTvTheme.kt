package club.cred.brink.tv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import club.cred.brink.BrinkGoogleSans
import club.cred.brink.BrinkState
import club.cred.brink.LocalBrinkFeedback
import club.cred.brink.brinkTypography
import club.cred.brink.monochromeColors
import androidx.compose.material3.ColorScheme as PhoneColorScheme
import androidx.compose.material3.MaterialTheme as PhoneMaterialTheme

/** TV overscan-safe margins from the Android TV layout guidance (5% of a 960×540dp canvas). */
internal val TvHorizontalMargin = 48.dp
internal val TvVerticalMargin = 27.dp

/** Map a phone Material 3 scheme (monochrome chrome or artwork tones) onto TV Material. */
internal fun tvColors(phone: PhoneColorScheme) = darkColorScheme(
    primary = phone.primary, onPrimary = phone.onPrimary,
    primaryContainer = phone.primaryContainer, onPrimaryContainer = phone.onPrimaryContainer,
    inversePrimary = phone.inversePrimary,
    secondary = phone.secondary, onSecondary = phone.onSecondary,
    secondaryContainer = phone.secondaryContainer, onSecondaryContainer = phone.onSecondaryContainer,
    tertiary = phone.tertiary, onTertiary = phone.onTertiary,
    tertiaryContainer = phone.tertiaryContainer, onTertiaryContainer = phone.onTertiaryContainer,
    background = phone.background, onBackground = phone.onBackground,
    surface = phone.surface, onSurface = phone.onSurface,
    surfaceVariant = phone.surfaceVariant, onSurfaceVariant = phone.onSurfaceVariant,
    surfaceTint = Color.Transparent,
    inverseSurface = phone.inverseSurface, inverseOnSurface = phone.inverseOnSurface,
    error = phone.error, onError = phone.onError, errorContainer = phone.errorContainer, onErrorContainer = phone.onErrorContainer,
    border = phone.outline, borderVariant = phone.outlineVariant, scrim = phone.scrim,
)

private fun tvTypography(): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = BrinkGoogleSans), displayMedium = base.displayMedium.copy(fontFamily = BrinkGoogleSans),
        displaySmall = base.displaySmall.copy(fontFamily = BrinkGoogleSans), headlineLarge = base.headlineLarge.copy(fontFamily = BrinkGoogleSans),
        headlineMedium = base.headlineMedium.copy(fontFamily = BrinkGoogleSans), headlineSmall = base.headlineSmall.copy(fontFamily = BrinkGoogleSans),
        titleLarge = base.titleLarge.copy(fontFamily = BrinkGoogleSans), titleMedium = base.titleMedium.copy(fontFamily = BrinkGoogleSans),
        titleSmall = base.titleSmall.copy(fontFamily = BrinkGoogleSans), bodyLarge = base.bodyLarge.copy(fontFamily = BrinkGoogleSans),
        bodyMedium = base.bodyMedium.copy(fontFamily = BrinkGoogleSans), bodySmall = base.bodySmall.copy(fontFamily = BrinkGoogleSans),
        labelLarge = base.labelLarge.copy(fontFamily = BrinkGoogleSans), labelMedium = base.labelMedium.copy(fontFamily = BrinkGoogleSans),
        labelSmall = base.labelSmall.copy(fontFamily = BrinkGoogleSans),
    )
}

/**
 * TV chrome is the dark monochrome Brink canvas. Phone Material 3 is provided as well so any
 * shared phone composable (text fields, progress) inherits black/white/grey, never baseline purple.
 */
@Composable
internal fun BrinkTvTheme(state: BrinkState, content: @Composable () -> Unit) {
    val phone = remember { monochromeColors(dark = true) }
    val tv = remember(phone) { tvColors(phone) }
    val typography = remember { tvTypography() }
    CompositionLocalProvider(LocalBrinkFeedback provides {}) {
        PhoneMaterialTheme(colorScheme = phone, typography = brinkTypography()) {
            MaterialTheme(colorScheme = tv, typography = typography) {
                Surface(Modifier.fillMaxSize(), colors = androidx.tv.material3.SurfaceDefaults.colors(containerColor = tv.background)) { content() }
            }
        }
    }
}

/** Swap in an artwork-derived scheme for a full-colour show page or player surface. */
@Composable
internal fun ArtworkTheme(colors: PhoneColorScheme, content: @Composable () -> Unit) {
    val tv = remember(colors) { tvColors(colors) }
    PhoneMaterialTheme(colorScheme = colors, typography = PhoneMaterialTheme.typography) {
        MaterialTheme(colorScheme = tv, typography = MaterialTheme.typography) {
            Surface(Modifier.fillMaxSize(), colors = androidx.tv.material3.SurfaceDefaults.colors(containerColor = tv.background,
                contentColor = tv.onBackground)) { content() }
        }
    }
}

/**
 * Focusable D-pad tile. Focus is shown by scale plus an ink-coloured border and an inverted
 * fill, which stays legible on monochrome chrome and on any artwork surface.
 */
@Composable
internal fun TvTile(onClick: () -> Unit, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(16.dp),
    container: Color = MaterialTheme.colorScheme.surfaceVariant, focusedScale: Float = 1.04f,
    content: @Composable BoxScope.() -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    Surface(onClick = onClick, modifier = modifier,
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = container, contentColor = ink,
            focusedContainerColor = container, focusedContentColor = ink,
            pressedContainerColor = container, pressedContentColor = ink),
        scale = ClickableSurfaceDefaults.scale(focusedScale = focusedScale),
        border = ClickableSurfaceDefaults.border(focusedBorder = Border(BorderStroke(3.dp, ink), shape = shape)),
        content = content)
}

/** Pill action. The saturated primary is reserved for the main play action. */
@Composable
internal fun TvAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false,
    icon: (@Composable () -> Unit)? = null, minWidth: Dp = 0.dp) {
    val scheme = MaterialTheme.colorScheme
    val fill = if (primary) scheme.primary else scheme.primaryContainer
    val ink = if (primary) scheme.onPrimary else scheme.onPrimaryContainer
    val shape = RoundedCornerShape(50)
    Surface(onClick = onClick, modifier = modifier.heightIn(min = 48.dp).widthIn(min = minWidth),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = fill, contentColor = ink,
            focusedContainerColor = scheme.onSurface, focusedContentColor = scheme.surface,
            pressedContainerColor = scheme.onSurface, pressedContentColor = scheme.surface),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1.06f)) {
        Row(Modifier.padding(horizontal = 24.dp, vertical = 12.dp).align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            icon?.invoke()
            Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
