package club.cred.brink.tv

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import androidx.tv.material3.Typography
import androidx.tv.material3.darkColorScheme
import club.cred.brink.BrinkGoogleSans
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkState
import club.cred.brink.LocalBrinkFeedback
import club.cred.brink.brinkTypography
import club.cred.brink.monochromeColors
import androidx.compose.material3.ColorScheme as PhoneColorScheme
import androidx.compose.material3.MaterialTheme as PhoneMaterialTheme

/** TV overscan-safe margins: at least the 5% of a 960×540dp canvas that Android TV layout guidance asks for. */
internal val TvHorizontalMargin = BrinkSpacing.space600
internal val TvVerticalMargin = BrinkSpacing.space400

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

private fun tvTypography(fontFamily: androidx.compose.ui.text.font.FontFamily): Typography {
    val base = Typography()
    return Typography(
        displayLarge = base.displayLarge.copy(fontFamily = fontFamily), displayMedium = base.displayMedium.copy(fontFamily = fontFamily),
        displaySmall = base.displaySmall.copy(fontFamily = fontFamily), headlineLarge = base.headlineLarge.copy(fontFamily = fontFamily),
        headlineMedium = base.headlineMedium.copy(fontFamily = fontFamily), headlineSmall = base.headlineSmall.copy(fontFamily = fontFamily),
        titleLarge = base.titleLarge.copy(fontFamily = fontFamily), titleMedium = base.titleMedium.copy(fontFamily = fontFamily),
        titleSmall = base.titleSmall.copy(fontFamily = fontFamily), bodyLarge = base.bodyLarge.copy(fontFamily = fontFamily),
        bodyMedium = base.bodyMedium.copy(fontFamily = fontFamily), bodySmall = base.bodySmall.copy(fontFamily = fontFamily),
        labelLarge = base.labelLarge.copy(fontFamily = fontFamily), labelMedium = base.labelMedium.copy(fontFamily = fontFamily),
        labelSmall = base.labelSmall.copy(fontFamily = fontFamily),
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
    val fontFamily = BrinkGoogleSans
    val typography = remember(fontFamily) { tvTypography(fontFamily) }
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
 * Focusable D-pad tile. Focus is shown by scale plus an ink-coloured border, which stays legible on
 * monochrome chrome and on any artwork surface. Like the pills, its focus look follows the focus system.
 */
@Composable
internal fun TvTile(onClick: () -> Unit, modifier: Modifier = Modifier, shape: Shape = RoundedCornerShape(16.dp),
    container: Color = MaterialTheme.colorScheme.surfaceVariant, focusedScale: Float = 1.05f,
    onLongClick: (() -> Unit)? = null, content: @Composable BoxScope.() -> Unit) {
    val ink = MaterialTheme.colorScheme.onSurface
    var focused by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (focused) focusedScale else 1f, label = "tv-tile-scale")
    Surface(onClick = onClick, onLongClick = onLongClick,
        modifier = modifier.onFocusChanged { focused = it.hasFocus }.graphicsLayer { scaleX = scale; scaleY = scale }
            .then(if (focused) Modifier.border(3.dp, ink, shape) else Modifier),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = container, contentColor = ink,
            focusedContainerColor = container, focusedContentColor = ink,
            pressedContainerColor = container, pressedContentColor = ink),
        scale = ClickableSurfaceDefaults.scale(scale = 1f, focusedScale = 1f, pressedScale = .97f),
        content = content)
}

/** Pill action. The saturated primary is reserved for the main play action; focus inverts to ink with a ring. */
@Composable
internal fun TvAction(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, primary: Boolean = false,
    icon: (@Composable () -> Unit)? = null, minWidth: Dp = 0.dp, enabled: Boolean = true) {
    val scheme = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(50)
    var focused by remember { mutableStateOf(false) }
    val fill = when {
        focused -> scheme.onSurface
        primary -> scheme.primary
        else -> scheme.primaryContainer
    }.let { if (enabled) it else it.copy(alpha = .4f) }
    val ink = when {
        focused -> scheme.surface
        primary -> scheme.onPrimary
        else -> scheme.onPrimaryContainer
    }.let { if (enabled) it else it.copy(alpha = .5f) }
    Surface(onClick = onClick, enabled = enabled,
        modifier = modifier.tvFocusIndication(focused, scheme.onSurface) { focused = it }
            .heightIn(min = TvControlHeight).widthIn(min = minWidth),
        shape = ClickableSurfaceDefaults.shape(shape),
        colors = ClickableSurfaceDefaults.colors(containerColor = fill, contentColor = ink, focusedContainerColor = fill,
            focusedContentColor = ink, pressedContainerColor = fill, pressedContentColor = ink,
            disabledContainerColor = fill, disabledContentColor = ink),
        scale = ClickableSurfaceDefaults.scale(scale = 1f, focusedScale = 1f, pressedScale = .96f)) {
        Row(Modifier.padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space150).align(Alignment.Center),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), verticalAlignment = Alignment.CenterVertically) {
            icon?.invoke()
            Text(label, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Round transport control. [primary] marks the play/pause control with the saturated accent. */
@Composable
internal fun TvRoundAction(icon: ImageVector, description: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    primary: Boolean = false, size: Dp = TvControlHeight) {
    val scheme = MaterialTheme.colorScheme
    var focused by remember { mutableStateOf(false) }
    val fill = if (focused) scheme.onSurface else if (primary) scheme.primary else scheme.primaryContainer
    val ink = if (focused) scheme.surface else if (primary) scheme.onPrimary else scheme.onPrimaryContainer
    Surface(onClick = onClick, modifier = modifier.tvFocusIndication(focused, scheme.onSurface) { focused = it }.size(size),
        shape = ClickableSurfaceDefaults.shape(CircleShape),
        colors = ClickableSurfaceDefaults.colors(containerColor = fill, contentColor = ink, focusedContainerColor = fill,
            focusedContentColor = ink, pressedContainerColor = fill, pressedContentColor = ink),
        scale = ClickableSurfaceDefaults.scale(scale = 1f, focusedScale = 1f, pressedScale = .94f)) {
        Icon(icon, description, Modifier.align(Alignment.Center).size(size * .45f))
    }
}

/**
 * Focus look driven by the focus system itself rather than the surface's interaction stream, which misses focus
 * requested while a page opens. Grows the pill slightly and draws a ring a few dp outside it, so focus shows on
 * any fill (a white pill on the black canvas included) without changing layout.
 */
@Composable
private fun Modifier.tvFocusIndication(focused: Boolean, ring: Color, onFocus: (Boolean) -> Unit): Modifier {
    val scale by animateFloatAsState(if (focused) 1.06f else 1f, label = "tv-focus-scale")
    val density = LocalDensity.current
    val gap = with(density) { BrinkSpacing.space50.toPx() }
    val stroke = with(density) { 3.dp.toPx() }
    return onFocusChanged { onFocus(it.hasFocus) }
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .drawBehind {
            if (!focused) return@drawBehind
            val outset = gap + stroke / 2
            val radius = size.height / 2 + outset
            drawRoundRect(ring, topLeft = Offset(-outset, -outset), size = Size(size.width + outset * 2, size.height + outset * 2),
                cornerRadius = CornerRadius(radius, radius), style = Stroke(stroke))
        }
}

/** Minimum height of D-pad buttons (Android TV recommends at least 48dp). */
internal val TvControlHeight = 48.dp

/** Row heading above a shelf of cards. */
@Composable
internal fun TvShelfTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = modifier.padding(start = TvHorizontalMargin))
}

