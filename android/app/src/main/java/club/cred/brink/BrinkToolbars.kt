@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map as mapFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.clearAndSetSemantics
import kotlin.math.roundToInt
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal val BrinkTab.navigationIcon: ImageVector get() = when (this) {
    BrinkTab.Inbox -> BrinkSymbols.Inbox
    BrinkTab.UpNext -> BrinkSymbols.UpNext
    BrinkTab.Playlists -> BrinkSymbols.Playlists
    BrinkTab.Library -> BrinkSymbols.LibraryMusic
    BrinkTab.Search -> BrinkSymbols.Search
    BrinkTab.Profile -> BrinkSymbols.AccountCircle
}

@Composable
internal fun brinkNavigationLabel(label: String): String =
    if (label == "Inbox") stringResource(R.string.brink_nav_inbox) else brinkUiLabel(label)

/** Short windows keep a single content pane. Reserve the cutout outside the icon targets. */
@Composable
internal fun BrinkLandscapeNavigation(selected: Int, onSelect: (Int) -> Unit, width: Dp) {
    Column(Modifier.fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow)
        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
        .width(width).verticalScroll(rememberScrollState()).selectableGroup(),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        BrinkTab.entries.forEach { destination ->
            val active = selected == destination.id
            val color = if (active) brinkPastelAccent(destination.id) else Color.Transparent
            val title = brinkNavigationLabel(destination.label)
            Box(Modifier.size(48.dp).clip(CircleShape).background(color)
                .selectable(active, role = Role.Tab, onClick = { onSelect(destination.id) }),
                contentAlignment = Alignment.Center) {
                Icon(destination.navigationIcon, title,
                    tint = if (active) BrinkArtworkTones.ink(color) else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun BrinkSideNavigation(navigation: BrinkNavigation, selected: Int, onSelect: (Int) -> Unit, width: Dp,
    modifier: Modifier = Modifier, windowInsets: WindowInsets = WindowInsets.safeDrawing) {
    val expanded = navigation == BrinkNavigation.Sidebar
    val colors = MaterialTheme.colorScheme
    // Give the collapsed rail its full content width beside a cutout or system navigation bar.
    val railModifier = if (expanded) modifier else modifier.background(colors.surfaceContainerLow)
        .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Start))
    val railInsets = windowInsets.only(
        if (expanded) WindowInsetsSides.Start + WindowInsetsSides.Vertical else WindowInsetsSides.Vertical
    )
    val railState = rememberWideNavigationRailState(
        if (expanded) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed)
    LaunchedEffect(expanded) { if (expanded) railState.expand() else railState.collapse() }
    val items: @Composable () -> Unit = {
        BrinkTab.entries.forEach { destination ->
            val title = brinkNavigationLabel(destination.label)
            // The selected tab takes the same pastel as in the floating bottom bar, with black ink; the baseline
            // secondary-container indicator was about 1.09:1 against the rail.
            val indicator = brinkPastelAccent(destination.id)
            val ink = BrinkArtworkTones.ink(indicator)
            WideNavigationRailItem(
                selected = selected == destination.id,
                onClick = { onSelect(destination.id) },
                icon = { Icon(destination.navigationIcon, null) },
                label = { Text(title, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                railExpanded = expanded,
                modifier = if (expanded) Modifier else Modifier.fillMaxWidth().heightIn(min = 64.dp),
                colors = WideNavigationRailItemDefaults.colors(
                    selectedIconColor = ink,
                    // Under the icon the label sits on the canvas; beside it, inside the pastel indicator.
                    selectedTextColorTopIconPosition = colors.onSurface,
                    selectedTextColorStartIconPosition = ink,
                    selectedIndicatorColor = indicator,
                    unselectedIconColor = colors.onSurfaceVariant,
                    unselectedTextColor = colors.onSurfaceVariant,
                ),
            )
        }
    }
    WideNavigationRail(
        modifier = railModifier.width(width),
        state = railState,
        colors = WideNavigationRailDefaults.colors(containerColor = colors.surfaceContainerLow),
        windowInsets = railInsets,
        header = if (expanded) ({
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLargeEmphasized,
                modifier = Modifier.fillMaxWidth().padding(start = BrinkSpacing.space250, top = BrinkSpacing.space100, bottom = BrinkSpacing.space100))
        }) else null,
    ) {
        if (expanded) items()
        else Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) { items() }
    }
}

@Composable
internal fun BrinkNavigationToolbar(selected: Int, onSelect: (Int) -> Unit, onExpand: () -> Unit,
    compact: Boolean, dockedToPlayerStrip: Boolean, fraction: () -> Float) {
    val colors = monochromeColors(LocalBrinkDarkTheme.current)
    val motion = MaterialTheme.motionScheme
    val animateColor = rememberBrinkDeviceProfile().decorativeEffects
    val destinations = BrinkTab.primary
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val targetWidth = 48.dp * destinations.size
        val barWidth = maxWidth
        val gaps = destinations.size - 1
        val padding = when {
            !dockedToPlayerStrip && barWidth >= targetWidth + BrinkSpacing.space100 * 2 + BrinkSpacing.space50 * gaps -> BrinkSpacing.space100
            barWidth >= targetWidth + BrinkSpacing.space50 * 2 -> BrinkSpacing.space50
            else -> BrinkSpacing.space0
        }
        val spaceForGaps = barWidth - targetWidth - padding * 2
        val gap = when {
            !dockedToPlayerStrip && spaceForGaps >= BrinkSpacing.space100 * gaps -> BrinkSpacing.space100
            spaceForGaps >= BrinkSpacing.space50 * gaps -> BrinkSpacing.space50
            else -> BrinkSpacing.space0
        }
        val buttonSpace = barWidth - padding * 2 - gap * (destinations.size - 1)
        if (buttonSpace <= 0.dp) return@BoxWithConstraints
        // Give the selected tab about two slots. Use some of that width for 48dp targets on narrow screens.
        val buttonSize = (buttonSpace / (destinations.size + 1)).coerceAtLeast(48.dp)
            .coerceAtMost(buttonSpace / destinations.size)
        val extraWidth = buttonSpace - buttonSize * destinations.size
        val buttonHeight = BrinkChromeHeight - BrinkSpacing.space100 * 2
        // Keep a clear gap above the docked Player Strip while preserving the frosted pill treatment.
        val surface = (if (dockedToPlayerStrip) Modifier.padding(top = BrinkSpacing.space50, bottom = BrinkSpacing.space150)
            else Modifier.padding(vertical = BrinkSpacing.space100))
            // Resize one surface and its shadow together. Keep the tab row at its natural
            // width inside it, so the buttons never squash or reflow into a different layout.
            .layout { measurable, constraints ->
                val diameter = BrinkChromeHeight.roundToPx().coerceAtMost(constraints.maxWidth)
                val width = diameter + ((constraints.maxWidth - diameter) * fraction()).roundToInt()
                val child = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
                layout(constraints.maxWidth, child.height) { child.placeRelative(0, 0) }
            }
            .shadow(BrinkElevation.level3, CircleShape, clip = false)
            .brinkFrostedSurface(CircleShape, colors.surfaceContainerLow)
        Surface(
            modifier = Modifier.width(barWidth).then(surface),
            shape = CircleShape, color = Color.Transparent,
            contentColor = colors.onSurface,
        ) {
            Box(Modifier.fillMaxWidth().height(BrinkChromeHeight), contentAlignment = Alignment.CenterStart) {
                val activeTab = destinations.firstOrNull { it.id == selected } ?: BrinkTab.Inbox
                val calm = rememberBrinkDeviceProfile().calmMotion
                val widthSpec = if (calm) snap<Float>() else motion.fastSpatialSpec()
                val weights = destinations.map { tab ->
                    animateFloatAsState(if (tab == activeTab) 1f else 0f, widthSpec, label = "${tab.label} tab width")
                }
                // A single selected glyph rides the shrinking pill all the way into the shortcut.
                // The full-width layout stays measured while only placement and layers change.
                Layout(
                    modifier = Modifier.wrapContentWidth(Alignment.Start, unbounded = true).width(barWidth)
                        .then(if (compact) Modifier.clearAndSetSemantics { } else Modifier.selectableGroup()),
                    content = {
                        destinations.forEach { destination ->
                            val active = destination == activeTab
                            val interactions = remember { MutableInteractionSource() }
                            val pressed by interactions.collectIsPressedAsState()
                            val targetRadius = if (pressed) 16.dp else buttonHeight / 2
                            val radius = if (calm) targetRadius else animateDpAsState(targetRadius,
                                motion.fastSpatialSpec(), label = "tab corners").value
                            val targetFill = if (active) brinkPastelAccent(destination.id) else colors.surfaceContainerHigh
                            val fill = if (animateColor) animateColorAsState(targetFill, motion.fastEffectsSpec(),
                                label = "tab color").value else targetFill
                            val ink = BrinkArtworkTones.ink(fill)
                            Box(Modifier.clip(RoundedCornerShape(radius.coerceIn(0.dp, buttonHeight / 2)))
                                .selectable(active, enabled = !compact, role = Role.Tab, interactionSource = interactions,
                                    indication = ripple(color = ink), onClick = { onSelect(destination.id) }),
                                contentAlignment = Alignment.Center) {
                                Spacer(Modifier.matchParentSize().graphicsLayer {
                                    if (active) alpha = (fraction() * 2f).coerceAtMost(1f)
                                }.background(fill))
                                Icon(painter = rememberVectorPainter(destination.navigationIcon),
                                    tint = { if (active) lerp(colors.onSurface, ink, (fraction() * 2f).coerceAtMost(1f)) else ink },
                                    contentDescription = brinkNavigationLabel(destination.label), modifier = Modifier.size(24.dp))
                            }
                        }
                    },
                ) { measurables, constraints ->
                    val inset = padding.roundToPx()
                    val spacing = gap.roundToPx()
                    val available = constraints.maxWidth - 2 * inset - gaps * spacing
                    val height = buttonHeight.roundToPx()
                    val widths = FloatArray(weights.size) { buttonSize.value + extraWidth.value * weights[it].value.coerceIn(0f, 1f) }
                    val unit = available / widths.sum()
                    var used = 0
                    var cumulative = 0f
                    val tabs = measurables.mapIndexed { index, measurable ->
                        cumulative += widths[index]
                        val end = (cumulative * unit).roundToInt()
                        val child = measurable.measure(Constraints.fixed((end - used).coerceAtLeast(0), height))
                        used = end
                        child
                    }
                    val diameter = BrinkChromeHeight.toPx()
                    val direction = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
                    layout(constraints.maxWidth, height) {
                        val remaining = fraction()
                        var start = inset
                        tabs.forEachIndexed { index, tab ->
                            val active = destinations[index] == activeTab
                            val center = brinkChromeTabCenter(start + tab.width / 2f, diameter, remaining)
                            val x = center - tab.width / 2f
                            val pixel = x.roundToInt()
                            val visibility = ((remaining - .45f) / .55f).coerceIn(0f, 1f)
                            if (active || visibility > 0f) tab.placeRelativeWithLayer(pixel, 0, zIndex = if (active) 1f else 0f) {
                                translationX = direction * (x - pixel)
                                if (!active) {
                                    alpha = visibility
                                    scaleX = .68f + .32f * visibility
                                    scaleY = scaleX
                                }
                            }
                            start += tab.width + spacing
                        }
                    }
                }
                if (compact) BrinkCompactNavigationTarget(activeTab, onExpand, onSelect)
            }
        }
    }
}

@Composable
private fun BrinkCompactNavigationTarget(destination: BrinkTab, onExpand: () -> Unit, onSelect: (Int) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val selectedDescription = stringResource(R.string.brink_ui_selected_show_all_navigation_destination_92fe23,
        brinkNavigationLabel(destination.label))
    val actions = BrinkTab.primary.map { tab ->
        CustomAccessibilityAction(stringResource(R.string.brink_ui_open_416b51, brinkNavigationLabel(tab.label))) {
            onSelect(tab.id)
            true
        }
    }
    Box(Modifier.size(BrinkChromeHeight).clip(CircleShape)
        .clickable(role = Role.Button) { feedback(BrinkHaptic.Selection); onExpand() }
        .semantics { contentDescription = selectedDescription; customActions = actions })
}

/** Determinate ring fed by live byte progress; indeterminate only while bytes flow with an unknown size. */
@Composable
internal fun BrinkDownloadRing(model: BrinkViewModel, episodeId: String, initial: Float,
    size: Dp = 24.dp, color: Color = MaterialTheme.colorScheme.primary) {
    val live by remember(model, episodeId) {
        model.downloadProgress.mapFlow { downloads -> downloads[episodeId]?.takeIf { it.totalBytes > 0 }?.progress ?: -1f }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = if (initial > 0f) initial else -1f)
    if (live >= 0f) CircularProgressIndicator(progress = { live.coerceIn(0f, 1f) }, modifier = Modifier.size(size),
        color = color, strokeWidth = 2.dp)
    else CircularProgressIndicator(Modifier.size(size), color = color, strokeWidth = 2.dp)
}

/**
 * Reads only this episode's facts from [state]. Every list row hosts one of these, and any app state
 * change recomposes the rows; the connected button group below then skips unless its own facts changed.
 */
@Composable
internal fun BrinkEpisodeButtons(episode: Episode, state: BrinkState, model: BrinkViewModel, play: () -> Unit,
    playLabel: String = stringResource(R.string.brink_ui_play_436e61), showQueue: Boolean = true, height: androidx.compose.ui.unit.Dp = 56.dp,
    artworkSurface: BrinkArtworkSurface = BrinkArtworkSurface.Home, onMore: () -> Unit) {
    val current = state.current?.id == episode.id
    val queued = episode.id in state.queueSet
    val active = current && state.playing
    BrinkEpisodeButtonsContent(episode, active = active, queued = queued, primaryEnabled = state.connected,
        play = { if (active) model.togglePlayback() else play() }, playLabel = playLabel, showQueue = showQueue && !current,
        height = height, artwork = brinkEpisodeArtwork(episode, artworkSurface), queueEnabled = state.connected,
        onQueue = { if (queued) model.removeQueued(episode.id) else model.enqueue(episode) }, onMore = onMore)
}

@Composable
internal fun BrinkEpisodeButtonsContent(episode: Episode, active: Boolean, queued: Boolean,
    primaryEnabled: Boolean, play: () -> Unit, playLabel: String, showQueue: Boolean,
    height: androidx.compose.ui.unit.Dp, artwork: String, queueEnabled: Boolean,
    onQueue: () -> Unit, onMore: () -> Unit, editable: Boolean = true, primaryIcon: ImageVector? = null) {
    val feedback = LocalBrinkFeedback.current
    val sources = remember { List(3) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    val fill = rememberEpisodePlayTint(episode.artwork, artwork, MaterialTheme.colorScheme.surface)
        ?: MaterialTheme.colorScheme.primary
    val playColors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = BrinkArtworkTones.ink(fill))
    val pressed by sources[0].collectIsPressedAsState()
    val shape = rememberBrinkConnectedPlayPauseShape(active, pressed, height)
    val playAction = { feedback(BrinkHaptic.Press); play() }
    val queueAction = { feedback(BrinkHaptic.Confirm); onQueue() }
    // Let the neighbour compress while keeping a 48 dp touch target on the 56 dp cards.
    val compression = (height - 48.dp).coerceIn(0.dp, 8.dp)
    val animateWidths = rememberBrinkDeviceProfile().decorativeEffects && compression > 0.dp
    if (!animateWidths) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Button(onClick = playAction, enabled = primaryEnabled, shape = shape, colors = playColors,
                interactionSource = sources[0], modifier = Modifier.weight(1f).height(height)) {
                if (primaryIcon == null) BrinkPlaybackGlyph(active) else Icon(primaryIcon, null)
                Spacer(Modifier.width(BrinkSpacing.space100)); Text(if (active) stringResource(R.string.brink_ui_pause_858e4b) else playLabel, maxLines = 1)
            }
            if (showQueue) {
                FilledTonalIconButton(onClick = queueAction, enabled = queueEnabled,
                    shapes = IconButtonDefaults.shapes(shape = MaterialTheme.shapes.small, pressedShape = ButtonGroupDefaults.connectedMiddleButtonPressShape),
                    interactionSource = sources[1], modifier = Modifier.size(height)) {
                    Icon(if (queued) BrinkSymbols.PlaylistAddCheck else BrinkSymbols.PlaylistAdd, stringResource(if (queued) R.string.brink_ui_in_up_next_remove_from_up_next_b8a5cc else R.string.brink_ui_add_to_queue_34b25c))
                }
            }
            FilledTonalIconButton(onClick = onMore, enabled = editable, interactionSource = sources[2],
                shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                modifier = Modifier.size(height)) {
                Icon(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_ui_options_for_b3ccb2, episode.title))
            }
        }
        return
    }
    ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), verticalAlignment = Alignment.CenterVertically) {
        customItem(buttonGroupContent = {
            Button(onClick = playAction, enabled = primaryEnabled, shape = shape, colors = playColors,
                interactionSource = sources[0], modifier = Modifier.weight(1f).height(height)
                    .animateWidth(sources[0], compressionLimit = compression)) {
                if (primaryIcon == null) BrinkPlaybackGlyph(active) else Icon(primaryIcon, null)
                Spacer(Modifier.width(BrinkSpacing.space100)); Text(if (active) stringResource(R.string.brink_ui_pause_858e4b) else playLabel, maxLines = 1)
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(if (active) stringResource(R.string.brink_ui_pause_858e4b) else playLabel) },
            leadingIcon = { Icon(primaryIcon ?: if (active) BrinkSymbols.Pause else BrinkSymbols.PlayArrow, null) },
            enabled = primaryEnabled, onClick = { menu.dismiss(); playAction() }) })
        if (showQueue) customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = queueAction, enabled = queueEnabled,
                shapes = IconButtonDefaults.shapes(shape = MaterialTheme.shapes.small, pressedShape = ButtonGroupDefaults.connectedMiddleButtonPressShape),
                interactionSource = sources[1],
                modifier = Modifier.size(height).animateWidth(sources[1], compressionLimit = compression)) {
                Icon(if (queued) BrinkSymbols.PlaylistAddCheck else BrinkSymbols.PlaylistAdd, stringResource(if (queued) R.string.brink_ui_in_up_next_remove_from_up_next_b8a5cc else R.string.brink_ui_add_to_queue_34b25c))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(if (queued) R.string.brink_ui_remove_from_up_next_357fcf else R.string.brink_ui_add_to_queue_34b25c)) },
            leadingIcon = { Icon(if (queued) BrinkSymbols.RemoveCircleOutline else BrinkSymbols.PlaylistAdd, null) },
            enabled = queueEnabled, onClick = { menu.dismiss(); queueAction() }) })
        customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = onMore, enabled = editable, interactionSource = sources[2],
                shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                modifier = Modifier.size(height).animateWidth(sources[2], compressionLimit = compression)) {
                Icon(BrinkSymbols.MoreHoriz, stringResource(R.string.brink_ui_options_for_b3ccb2, episode.title))
            }
        }, menuContent = { menu -> DropdownMenuItem(
            text = { Text(stringResource(R.string.brink_ui_options_for_b3ccb2, episode.title)) },
            leadingIcon = { Icon(BrinkSymbols.MoreHoriz, null) }, enabled = editable,
            onClick = { menu.dismiss(); onMore() }) })
    }
}
