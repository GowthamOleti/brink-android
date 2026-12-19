@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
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
import androidx.compose.ui.unit.IntOffset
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
    if (actions.isEmpty()) return
    val tint = containerColor ?: MaterialTheme.colorScheme.secondaryContainer
    val labelContext = androidx.compose.ui.platform.LocalContext.current
    val groupWidth = (actions.size * 56 + if (primaryText != null) 56 else 0).dp
    // Fast path for single-button rows (Inbox, Up Next, History, Bookmarks): skip ButtonGroup overflow/animateWidth machinery.
    if (actions.size == 1) {
        val source = remember { MutableInteractionSource() }
        Box(modifier.width(groupWidth), contentAlignment = Alignment.Center) {
            BrinkIconActionSlot(
                action = actions[0], index = 0, count = 1, source = source, labelContext = labelContext,
                frosted = frosted, blurSource = blurSource, menuAnchor = menuAnchor, primaryColor = primaryColor,
                primaryText = primaryText, primaryPlaying = primaryPlaying, height = height, tint = tint,
                lastMenu = lastMenu,
            )
        }
        return
    }
    val sources = remember(actions.size) { List(actions.size) { MutableInteractionSource() } }
    val animateWidths = rememberBrinkDeviceProfile().decorativeEffects
    ButtonGroup(modifier = modifier.width(groupWidth),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), verticalAlignment = Alignment.CenterVertically) {
        actions.forEachIndexed { index, action ->
            customItem(buttonGroupContent = {
                val text = primaryText.takeIf { index == 0 }
                val source = sources[index]
                val widthMotion = if (animateWidths) Modifier.animateWidth(source, 4.dp) else Modifier
                Box(Modifier.weight(if (text == null) 1f else 2f).then(widthMotion)) {
                    BrinkIconActionSlot(
                        action = action, index = index, count = actions.size, source = source, labelContext = labelContext,
                        frosted = frosted, blurSource = blurSource, menuAnchor = menuAnchor, primaryColor = primaryColor,
                        primaryText = text, primaryPlaying = primaryPlaying, height = height, tint = tint,
                        lastMenu = lastMenu,
                    )
                }
            }, menuContent = { state ->
                DropdownMenuItem(text = { Text(brinkUiLabel(labelContext, action.label)) }, enabled = action.enabled,
                    leadingIcon = { Icon(action.icon, null) },
                    trailingIcon = if (action.checked == true) ({ Icon(BrinkSymbols.Check, null) }) else null,
                    onClick = { state.dismiss(); action.onClick() })
            })
        }
    }
}

@Composable
private fun BrinkIconActionSlot(action: BrinkIconAction, index: Int, count: Int, source: MutableInteractionSource,
    labelContext: android.content.Context, frosted: Boolean, blurSource: HazeState?, menuAnchor: Int,
    primaryColor: Color?, primaryText: String?, primaryPlaying: Boolean?, height: Dp, tint: Color,
    lastMenu: @Composable () -> Unit) {
    val playback = primaryPlaying.takeIf { index == 0 }
    val playShape = if (playback != null) {
        val pressed by source.collectIsPressedAsState()
        if (count == 1) rememberBrinkPlayPauseShape(playback, pressed, height)
        else rememberBrinkConnectedPlayPauseShape(playback, pressed, height)
    } else null
    val (resting, pressed) = brinkPlayerGroupShapes(index, count)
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
    if (primaryText != null) {
        Button(onClick = action.onClick, enabled = action.enabled,
            colors = ButtonDefaults.buttonColors(containerColor = container, contentColor = ink),
            shapes = ButtonDefaults.shapes(shape = shape, pressedShape = pressedShape), interactionSource = source,
            contentPadding = PaddingValues(horizontal = BrinkSpacing.space150),
            modifier = button.semantics { contentDescription = label }) {
            Icon(action.icon, null, Modifier.size(20.dp))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
            Text(primaryText, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

/** Keep the row's own long press for selection. Holding the transport opens episode options. */
@Composable
internal fun BrinkCompactEpisodeAction(episode: Episode, playing: Boolean, enabled: Boolean,
    tint: Color?, onClick: () -> Unit, onOptions: (() -> Unit)?,
    icon: ImageVector = if (playing) BrinkSymbols.Pause else BrinkSymbols.PlayArrow,
    label: String = stringResource(if (playing) R.string.brink_ui_pause_48f9cd else R.string.brink_ui_play_9507b9, episode.title)) {
    val source = remember { MutableInteractionSource() }
    val pressed by source.collectIsPressedAsState()
    val shape = rememberBrinkPlayPauseShape(playing, pressed, 48.dp)
    val fill = tint ?: MaterialTheme.colorScheme.primary
    Surface(shape = shape, color = if (enabled) fill else MaterialTheme.colorScheme.surfaceContainerHighest,
        contentColor = if (enabled) BrinkArtworkTones.ink(fill) else MaterialTheme.colorScheme.onSurfaceVariant) {
        Box(Modifier.size(48.dp).combinedClickable(
            interactionSource = source, role = Role.Button, enabled = enabled,
            onLongClickLabel = stringResource(R.string.brink_ui_options_for_b3ccb2, episode.title),
            onLongClick = onOptions, onClick = onClick),
            contentAlignment = Alignment.Center) {
            Icon(icon, label)
        }
    }
}

private val BrinkCreateButtonSize = 56.dp
internal val BrinkCreateButtonClearance = BrinkCreateButtonSize + BrinkSpacing.space200

@Composable
internal fun BoxScope.brinkCreateButtonPlacement(): Modifier {
    val drop = LocalBrinkCreateButtonDrop.current
    return Modifier.align(Alignment.BottomEnd)
        .padding(bottom = LocalBrinkPageBottomInset.current)
        .offset { IntOffset(0, drop().roundToPx()) }
}

@Composable
internal fun BoxScope.BrinkCreateButton(label: String, onCreate: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    // Match the end and bottom insets that Material's FloatingActionButtonMenu adds internally.
    val placement = brinkCreateButtonPlacement().padding(end = BrinkSpacing.space200, bottom = BrinkSpacing.space200)
    BrinkCreateFab(label, modifier = placement, onClick = { feedback(BrinkHaptic.Press); onCreate() })
}

@Composable
internal fun BrinkCreateFab(label: String, modifier: Modifier = Modifier, expanded: Boolean = false, onClick: () -> Unit) {
    val symbol = if (expanded) BrinkSymbols.Close else BrinkSymbols.Add
    val colors = MaterialTheme.colorScheme
    if (brinkWindowSizeDp().width >= 600) {
        ExtendedFloatingActionButton(
            onClick = onClick, modifier = modifier,
            containerColor = colors.primary, contentColor = colors.onPrimary,
            icon = { Icon(symbol, null) },
            text = { Text(label, style = MaterialTheme.typography.labelLargeEmphasized, maxLines = 1, overflow = TextOverflow.Ellipsis) },
        )
    } else {
        FloatingActionButton(
            onClick = onClick, modifier = modifier.size(BrinkCreateButtonSize),
            containerColor = colors.primary, contentColor = colors.onPrimary,
        ) { Icon(symbol, label) }
    }
}

/** The button and its group slot must observe the same press, including when a menu wraps the button. */
internal class BrinkSegment(
    val modifier: Modifier,
    val source: MutableInteractionSource,
    val shapes: ToggleButtonShapes,
) {
    val buttonShapes @Composable get() = ButtonDefaults.shapes(shape = shapes.shape, pressedShape = shapes.pressedShape)
    val iconShapes @Composable get() = IconButtonDefaults.shapes(shape = shapes.shape, pressedShape = shapes.pressedShape)
}

/** Small, bounded action sets. Equal weights by default, zero for a naturally sized icon beside a label. */
@Composable
internal fun BrinkConnectedRow(
    count: Int,
    modifier: Modifier = Modifier,
    scrollable: Boolean = false,
    compression: Dp = 4.dp,
    weight: (Int) -> Float = { 1f },
    content: @Composable (Int, BrinkSegment) -> Unit,
) {
    if (count == 0) return
    val sources = remember(count) { List(count) { MutableInteractionSource() } }
    val animate = rememberBrinkDeviceProfile().decorativeEffects && count > 1 && compression > 0.dp
    val row = if (scrollable) modifier.horizontalScroll(rememberScrollState()) else modifier.fillMaxWidth()
    ButtonGroup(modifier = row, overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        verticalAlignment = Alignment.CenterVertically) {
        repeat(count) { index ->
            customItem(buttonGroupContent = {
                val source = sources[index]
                val share = weight(index)
                val slot = if (scrollable || share == 0f) Modifier else Modifier.weight(share)
                val motion = if (animate) Modifier.animateWidth(source, compressionLimit = compression) else Modifier
                val shapes = when {
                    count == 1 -> FilledTonalToggleButtonDefaults.shapesFor(ButtonDefaults.MinHeight)
                    index == 0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    index == count - 1 -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                }
                content(index, BrinkSegment(slot.then(motion), source, shapes))
            }, menuContent = {
                content(index, BrinkSegment(Modifier, sources[index], FilledTonalToggleButtonDefaults.shapesFor(ButtonDefaults.MinHeight)))
            })
        }
    }
}
