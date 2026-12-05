@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val BrinkPillToggleShapes = ToggleButtonShapes(CircleShape, CircleShape, CircleShape)

/** Expressive action pill with optional leading and trailing icons. */
@Composable
internal fun BrinkActionPill(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) {
    val feedback = LocalBrinkFeedback.current
    FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); onClick() }, enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = containerColor,
            contentColor = BrinkArtworkTones.ink(containerColor)),
        shapes = ButtonDefaults.shapes(), modifier = modifier.heightIn(min = 40.dp), contentPadding = PaddingValues(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) {
        leadingIcon?.let { it(); Spacer(Modifier.width(BrinkSpacing.space100)) }
        label()
        trailingIcon?.let { Spacer(Modifier.width(BrinkSpacing.space100)); it() }
    }
}

@Composable
/**
 * Filter pill. Monochrome by default; [artwork] keeps the surrounding artwork scheme (show pages) so the soft
 * container and saturated accent come from the cover, and uses the native toggle shapes, which morph from a
 * pill to a rounded square when selected.
 */
internal fun BrinkFilterPill(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    leadingIcon: (@Composable () -> Unit)? = null, modifier: Modifier = Modifier, artwork: Boolean = false) {
    val nativeShapes = FilledTonalToggleButtonDefaults.shapesFor(40.dp)
    // Constrained phones skip decorative morphs; the pill keeps the artwork colours either way.
    val morph = rememberBrinkDeviceProfile().decorativeEffects
    if (artwork) BrinkSelectionChip(selected, onClick, label, modifier = modifier, leadingIcon = leadingIcon,
        colorScheme = MaterialTheme.colorScheme, shapes = if (morph) nativeShapes else BrinkPillToggleShapes)
    else BrinkSelectionChip(selected, onClick, label, modifier = modifier, leadingIcon = leadingIcon,
        colorScheme = monochromeColors(dark = MaterialTheme.colorScheme.onSurface == Color.White),
        shapes = nativeShapes.copy(checkedShape = CircleShape))
}

@Composable
internal fun BrinkSelectionChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    shapes: ToggleButtonShapes = BrinkPillToggleShapes, colorScheme: ColorScheme = MaterialTheme.colorScheme) {
    val feedback = LocalBrinkFeedback.current
    FilledTonalToggleButton(checked = selected,
        onCheckedChange = { feedback(if (selected) BrinkHaptic.ToggleOff else BrinkHaptic.ToggleOn); onClick() },
        enabled = enabled, modifier = modifier.heightIn(min = 40.dp),
        shapes = shapes,
        colors = FilledTonalToggleButtonDefaults.colors(containerColor = colorScheme.secondaryContainer,
            contentColor = BrinkArtworkTones.ink(colorScheme.secondaryContainer),
            checkedContainerColor = colorScheme.primary,
            checkedContentColor = BrinkArtworkTones.ink(colorScheme.primary)),
        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) {
        leadingIcon?.let { it(); Spacer(Modifier.width(BrinkSpacing.space100)) }
        label()
        trailingIcon?.let { Spacer(Modifier.width(BrinkSpacing.space100)); it() }
    }
}
