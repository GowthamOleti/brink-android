@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

internal data class BrinkIconAction(val icon: ImageVector, val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** A shared native group for adjacent icon actions; chips deliberately keep their own layout. */
@Composable
internal fun BrinkIconActionGroup(actions: List<BrinkIconAction>, modifier: Modifier = Modifier, frosted: Boolean = false,
    lastMenu: @Composable () -> Unit = {}) {
    val sources = remember(actions.size) { List(actions.size) { MutableInteractionSource() } }
    val tint = MaterialTheme.colorScheme.secondaryContainer
    val labelContext = androidx.compose.ui.platform.LocalContext.current
    ButtonGroup(modifier = modifier.width((actions.size * 56).dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        actions.forEachIndexed { index, action ->
            customItem(buttonGroupContent = {
                Box(Modifier.weight(1f).animateWidth(sources[index], 4.dp)) {
                    val shape = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShape
                        actions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShape
                        else -> MaterialTheme.shapes.small
                    }
                    val pressedShape = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonPressShape
                        actions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonPressShape
                        else -> MaterialTheme.shapes.small
                    }
                    FilledTonalIconButton(onClick = action.onClick, enabled = action.enabled,
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = if (frosted) brinkFloatingContainerColor(tint) else tint,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                        shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = pressedShape), interactionSource = sources[index],
                        modifier = Modifier.fillMaxWidth().height(48.dp)
                            .then(if (frosted) Modifier.brinkFrostedSurface(shape, tint) else Modifier)) { Icon(action.icon, brinkUiLabel(labelContext, action.label)) }
                    if (index == actions.lastIndex) lastMenu()
                }
            }, menuContent = { state ->
                DropdownMenuItem(text = { Text(brinkUiLabel(labelContext, action.label)) }, enabled = action.enabled,
                    onClick = { state.dismiss(); action.onClick() })
            })
        }
    }
}
