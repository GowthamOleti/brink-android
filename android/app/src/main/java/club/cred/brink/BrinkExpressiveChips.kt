@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** Expressive action and selection buttons retain full pill shapes in every state. */
@Composable
internal fun BrinkActionPill(onClick: () -> Unit, label: @Composable () -> Unit, modifier: Modifier = Modifier,
    enabled: Boolean = true, containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    leadingIcon: (@Composable () -> Unit)? = null, trailingIcon: (@Composable () -> Unit)? = null) {
    val feedback = LocalBrinkFeedback.current
    FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); onClick() }, enabled = enabled,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = containerColor,
            contentColor = BrinkArtworkTones.ink(containerColor)),
        shapes = ButtonDefaults.shapes(), modifier = modifier.heightIn(min = 40.dp), contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
        leadingIcon?.let { it(); Spacer(Modifier.width(8.dp)) }
        label()
        trailingIcon?.let { Spacer(Modifier.width(8.dp)); it() }
    }
}

@Composable
internal fun BrinkSelectionChip(selected: Boolean, onClick: () -> Unit, label: @Composable () -> Unit,
    modifier: Modifier = Modifier, enabled: Boolean = true, leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null) {
    val feedback = LocalBrinkFeedback.current
    FilledTonalToggleButton(checked = selected,
        onCheckedChange = { feedback(if (selected) BrinkHaptic.ToggleOff else BrinkHaptic.ToggleOn); onClick() },
        enabled = enabled, modifier = modifier.heightIn(min = 40.dp),
        shapes = FilledTonalToggleButtonDefaults.shapesFor(40.dp).copy(shape = CircleShape, pressedShape = CircleShape, checkedShape = CircleShape),
        colors = FilledTonalToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = BrinkArtworkTones.ink(MaterialTheme.colorScheme.secondaryContainer),
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = BrinkArtworkTones.ink(MaterialTheme.colorScheme.primary)),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
        leadingIcon?.let { it(); Spacer(Modifier.width(8.dp)) }
        label()
        trailingIcon?.let { Spacer(Modifier.width(8.dp)); it() }
    }
}
