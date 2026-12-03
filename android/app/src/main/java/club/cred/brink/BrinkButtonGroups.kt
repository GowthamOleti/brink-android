@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal data class BrinkIconAction(val icon: ImageVector, val label: String, val enabled: Boolean = true, val onClick: () -> Unit)

/** A shared native group for adjacent icon actions; chips deliberately keep their own layout. */
@Composable
internal fun BrinkIconActionGroup(actions: List<BrinkIconAction>, modifier: Modifier = Modifier, frosted: Boolean = false,
    menuAnchor: Int = actions.lastIndex, primaryColor: Color? = null, primaryText: String? = null,
    primaryPlaying: Boolean? = null, height: Dp = 48.dp, lastMenu: @Composable () -> Unit = {}) {
    val sources = remember(actions.size) { List(actions.size) { MutableInteractionSource() } }
    val tint = MaterialTheme.colorScheme.secondaryContainer
    val labelContext = androidx.compose.ui.platform.LocalContext.current
    ButtonGroup(modifier = modifier.width((actions.size * 56 + if (primaryText != null) 56 else 0).dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        actions.forEachIndexed { index, action ->
            customItem(buttonGroupContent = {
                val text = primaryText.takeIf { index == 0 }
                val source = sources[index]
                Box(Modifier.weight(if (text == null) 1f else 2f).animateWidth(source, 4.dp)) {
                    val playback = primaryPlaying.takeIf { index == 0 }
                    val playShape = if (playback != null) {
                        val pressed by source.collectIsPressedAsState()
                        rememberBrinkConnectedPlayPauseShape(playback, pressed, height)
                    } else null
                    val shape = playShape ?: when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShape
                        actions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShape
                        else -> MaterialTheme.shapes.small
                    }
                    val pressedShape = playShape ?: when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonPressShape
                        actions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonPressShape
                        else -> MaterialTheme.shapes.small
                    }
                    val accent = primaryColor?.takeIf { index == 0 }
                    val container = accent ?: if (playback != null) MaterialTheme.colorScheme.primary else tint
                    val ink = if (accent != null || playback != null) BrinkArtworkTones.ink(container)
                        else MaterialTheme.colorScheme.onSecondaryContainer
                    val button = Modifier.fillMaxWidth().height(height)
                        .then(if (frosted) Modifier.brinkFrostedSurface(shape, container) else Modifier)
                    val label = brinkUiLabel(labelContext, action.label)
                    if (text != null) {
                        Button(onClick = action.onClick, enabled = action.enabled,
                            colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = ink),
                            shape = shape, interactionSource = source,
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            modifier = button.semantics { contentDescription = label }) {
                            Icon(action.icon, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else {
                        FilledTonalIconButton(onClick = action.onClick, enabled = action.enabled,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (frosted) brinkFloatingContainerColor(container) else container,
                                contentColor = ink),
                            shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = pressedShape),
                            interactionSource = source, modifier = button) { Icon(action.icon, label) }
                    }
                    if (index == menuAnchor) lastMenu()
                }
            }, menuContent = { state ->
                DropdownMenuItem(text = { Text(brinkUiLabel(labelContext, action.label)) }, enabled = action.enabled,
                    onClick = { state.dismiss(); action.onClick() })
            })
        }
    }
}
