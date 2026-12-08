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
import dev.chrisbanes.haze.HazeState

/** [checked] makes the action an on/off toggle: an M3E icon toggle button that fills and changes shape while on. */
internal data class BrinkIconAction(val icon: ImageVector, val label: String, val enabled: Boolean = true,
    val checked: Boolean? = null, val iconContent: (@Composable () -> Unit)? = null, val onClick: () -> Unit)

/** A shared native group for adjacent icon actions; chips deliberately keep their own layout. */
@Composable
internal fun BrinkIconActionGroup(actions: List<BrinkIconAction>, modifier: Modifier = Modifier, frosted: Boolean = false,
    blurSource: HazeState? = null,
    menuAnchor: Int = actions.lastIndex, primaryColor: Color? = null, primaryText: String? = null,
    primaryPlaying: Boolean? = null, height: Dp = 48.dp, containerColor: Color? = null, lastMenu: @Composable () -> Unit = {}) {
    val sources = remember(actions.size) { List(actions.size) { MutableInteractionSource() } }
    val animateWidths = rememberBrinkDeviceProfile().decorativeEffects && actions.size > 1
    val tint = containerColor ?: MaterialTheme.colorScheme.secondaryContainer
    val labelContext = androidx.compose.ui.platform.LocalContext.current
    ButtonGroup(modifier = modifier.width((actions.size * 56 + if (primaryText != null) 56 else 0).dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), verticalAlignment = Alignment.CenterVertically) {
        actions.forEachIndexed { index, action ->
            customItem(buttonGroupContent = {
                val text = primaryText.takeIf { index == 0 }
                val source = sources[index]
                val widthMotion = if (animateWidths) Modifier.animateWidth(source, 4.dp) else Modifier
                Box(Modifier.weight(if (text == null) 1f else 2f).then(widthMotion)) {
                    val playback = primaryPlaying.takeIf { index == 0 }
                    val playShape = if (playback != null) {
                        val pressed by source.collectIsPressedAsState()
                        if (actions.size == 1) rememberBrinkPlayPauseShape(playback, pressed, height)
                        else rememberBrinkConnectedPlayPauseShape(playback, pressed, height)
                    } else null
                    val (resting, pressed) = brinkPlayerGroupShapes(index, actions.size)
                    val shape = playShape ?: resting
                    val pressedShape = playShape ?: pressed
                    val accent = primaryColor?.takeIf { index == 0 }
                    val container = accent ?: if (playback != null) MaterialTheme.colorScheme.primary else tint
                    val ink = if (accent != null || playback != null) BrinkArtworkTones.ink(container)
                        else MaterialTheme.colorScheme.onSecondaryContainer
                    val button = Modifier.fillMaxWidth().height(height)
                        .then(when {
                            frosted && blurSource != null -> Modifier.brinkFrostedSurface(shape, container, blurSource)
                            frosted -> Modifier.brinkFrostedSurface(shape, container)
                            else -> Modifier
                        })
                    val label = brinkUiLabel(labelContext, action.label)
                    if (text != null) {
                        Button(onClick = action.onClick, enabled = action.enabled,
                            colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = ink),
                            shapes = ButtonDefaults.shapes(shape = shape, pressedShape = pressedShape), interactionSource = source,
                            contentPadding = PaddingValues(horizontal = BrinkSpacing.space150),
                            modifier = button.semantics { contentDescription = label }) {
                            Icon(action.icon, null, Modifier.size(20.dp))
                            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                            Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    } else if (action.checked != null) {
                        // On reads as inverted monochrome ink (no saturated accent outside the player), and the
                        // connected press shape holds while on, so the state shows in the shape as well as the colour.
                        FilledTonalIconToggleButton(checked = action.checked, onCheckedChange = { action.onClick() },
                            enabled = action.enabled,
                            shapes = IconButtonDefaults.toggleableShapes(shape = shape, pressedShape = pressedShape, checkedShape = pressedShape),
                            colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
                                containerColor = if (frosted) brinkFloatingContainerColor(container) else container,
                                contentColor = ink,
                                checkedContainerColor = MaterialTheme.colorScheme.onSurface,
                                checkedContentColor = MaterialTheme.colorScheme.surface),
                            interactionSource = source, modifier = button) { Icon(action.icon, label) }
                    } else {
                        FilledTonalIconButton(onClick = action.onClick, enabled = action.enabled,
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = if (frosted) brinkFloatingContainerColor(container) else container,
                                contentColor = ink),
                            shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = pressedShape),
                            interactionSource = source, modifier = button) {
                            val iconContent = action.iconContent
                            if (iconContent == null) Icon(action.icon, label)
                            else Box(Modifier.semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
                                iconContent()
                            }
                        }
                    }
                    if (index == menuAnchor) lastMenu()
                }
            }, menuContent = { state ->
                DropdownMenuItem(text = { Text(brinkUiLabel(labelContext, action.label)) }, enabled = action.enabled,
                    trailingIcon = if (action.checked == true) ({ Icon(BrinkSymbols.Check, null) }) else null,
                    onClick = { state.dismiss(); action.onClick() })
            })
        }
    }
}
