@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.app.DownloadManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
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
    modifier: Modifier = Modifier) {
    val expanded = navigation == BrinkNavigation.Sidebar
    val colors = MaterialTheme.colorScheme
    // The M3E wide rail: collapsed (icon over label) beside a medium window, expanded (icon beside label) on a wide
    // one. Its own window insets keep the full width clear of a landscape display cutout, which used to take about half
    // of the 88 dp rail and break labels mid-word ("Libra/ry", "Searc/h").
    val railState = rememberWideNavigationRailState(
        if (expanded) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed)
    LaunchedEffect(expanded) { if (expanded) railState.expand() else railState.collapse() }
    WideNavigationRail(
        modifier = modifier.width(width),
        state = railState,
        colors = WideNavigationRailDefaults.colors(containerColor = colors.surfaceContainerLow),
        windowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical),
        header = if (expanded) ({
            Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLargeEmphasized,
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 8.dp, bottom = 8.dp))
        }) else null,
    ) {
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
                val weights = destinations.map { tab ->
                    animateFloatAsState(if (tab == activeTab) 1f else 0f, motion.fastSpatialSpec(), label = "${tab.label} tab width")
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
                            val radius by animateDpAsState(if (pressed) 16.dp else buttonHeight / 2,
                                motion.fastSpatialSpec(), label = "tab corners")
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
    showDownload: Boolean = true, artworkSurface: BrinkArtworkSurface = BrinkArtworkSurface.Home) {
    val artwork = brinkEpisodeArtwork(episode, artworkSurface)
    val download = state.downloads[episode.id]
    BrinkEpisodeButtonsContent(episode, active = state.current?.id == episode.id && state.playing,
        current = state.current?.id == episode.id, queued = episode.id in state.queueSet, downloadStatus = download?.status,
        connected = state.connected, model = model, play = play, playLabel = playLabel, showQueue = showQueue,
        height = height, showDownload = showDownload, artwork = artwork, initialDownloadProgress = download?.progress ?: 0f)
}

@Composable
internal fun BrinkEpisodeButtonsContent(episode: Episode, active: Boolean, current: Boolean, queued: Boolean, downloadStatus: Int?,
    connected: Boolean, model: BrinkViewModel, play: () -> Unit, playLabel: String, showQueue: Boolean,
    height: androidx.compose.ui.unit.Dp, showDownload: Boolean, artwork: String, initialDownloadProgress: Float = 0f,
    editable: Boolean = true, onQueue: (() -> Unit)? = null) {
    val feedback = LocalBrinkFeedback.current
    val sources = remember { List(3) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    val fill = rememberEpisodePlayTint(episode.artwork, artwork, MaterialTheme.colorScheme.surface)
        ?: MaterialTheme.colorScheme.primary
    val playColors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = BrinkArtworkTones.ink(fill))
    val pressed by sources[0].collectIsPressedAsState()
    val hasDownloadAction = showDownload && BrinkPublisherVideo.canDownload(episode)
    val shape = if (showQueue || hasDownloadAction) rememberBrinkConnectedPlayPauseShape(active, pressed, height)
        else rememberBrinkPlayPauseShape(active, pressed, height)
    val downloaded = downloadStatus == DownloadManager.STATUS_SUCCESSFUL
    val downloading = downloadStatus in BrinkDownloads.ACTIVE_PHASES
    val transferring = downloadStatus == DownloadManager.STATUS_RUNNING
    val playAction = { feedback(BrinkHaptic.Press); if (active) model.togglePlayback() else play() }
    // The playing episode can't be queued behind itself (the button did nothing); a queued one can be taken out.
    val queueAction = {
        feedback(BrinkHaptic.Confirm)
        if (onQueue != null) onQueue()
        else if (queued) model.removeQueued(episode.id)
        else if (!current) model.enqueue(episode)
    }
    // Playback keeps the playing and waiting episodes' copies; removing one was refused after the tap.
    val keptForPlayback = downloaded && (current || queued)
    val downloadAction = {
        feedback(BrinkHaptic.Confirm)
        if (downloadStatus == null || downloadStatus == DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
    }
    val downloadEnabled = editable && episode.audio.startsWith("https://") && !keptForPlayback
    // Let the neighbour compress while keeping a 48 dp touch target on the 56 dp cards.
    val compression = (height - 48.dp).coerceIn(0.dp, 8.dp)
    val animateWidths = rememberBrinkDeviceProfile().decorativeEffects && compression > 0.dp && (showQueue || hasDownloadAction)
    ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), verticalAlignment = Alignment.CenterVertically) {
        customItem(buttonGroupContent = {
            Button(onClick = playAction, enabled = connected, shape = shape, colors = playColors,
                interactionSource = sources[0], modifier = Modifier.weight(1f).height(height)
                    .then(if (animateWidths) Modifier.animateWidth(sources[0], compressionLimit = compression) else Modifier)) {
                BrinkPlaybackGlyph(active)
                Spacer(Modifier.width(BrinkSpacing.space100)); Text(if (active) stringResource(R.string.brink_ui_pause_858e4b) else playLabel, maxLines = 1)
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(if (active) stringResource(R.string.brink_ui_pause_858e4b) else playLabel) },
            leadingIcon = { Icon(if (active) BrinkSymbols.Pause else BrinkSymbols.PlayArrow, null) },
            enabled = connected, onClick = { menu.dismiss(); playAction() }) })
        if (showQueue) customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = queueAction, enabled = connected && !current,
                shapes = if (hasDownloadAction) IconButtonDefaults.shapes(shape = MaterialTheme.shapes.small, pressedShape = ButtonGroupDefaults.connectedMiddleButtonPressShape)
                    else IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                interactionSource = sources[1],
                modifier = Modifier.size(height)
                    .then(if (animateWidths) Modifier.animateWidth(sources[1], compressionLimit = compression) else Modifier)) {
                Icon(if (queued) BrinkSymbols.PlaylistAddCheck else BrinkSymbols.PlaylistAdd, stringResource(if (queued) R.string.brink_ui_in_up_next_remove_from_up_next_b8a5cc else R.string.brink_ui_add_to_queue_34b25c))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(if (queued) R.string.brink_ui_remove_from_up_next_357fcf else R.string.brink_ui_add_to_queue_34b25c)) },
            leadingIcon = { Icon(if (queued) BrinkSymbols.RemoveCircleOutline else BrinkSymbols.PlaylistAdd, null) },
            enabled = connected && !current, onClick = { menu.dismiss(); queueAction() }) })
        if (hasDownloadAction) customItem(buttonGroupContent = {
            // A copy kept for Up Next can't be removed, but it is downloaded: the disabled style (12% fill, 38% ink)
            // hid the check entirely on dark pages. Keep it non-interactive and drawn as a status.
            val tonal = IconButtonDefaults.filledTonalIconButtonColors()
            FilledTonalIconButton(onClick = downloadAction, enabled = downloadEnabled,
                colors = if (keptForPlayback) tonal.copy(disabledContainerColor = tonal.containerColor,
                    disabledContentColor = tonal.contentColor) else tonal,
                shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape, pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape), interactionSource = sources[2],
                modifier = Modifier.size(height)
                    .then(if (animateWidths) Modifier.animateWidth(sources[2], compressionLimit = compression) else Modifier)) {
                // Only a running transfer animates. Queued and paused-for-Wi-Fi downloads can wait for hours,
                // and an endless spinner on every visible row keeps a weak GPU redrawing at 60 fps.
                // The ring had no label, so TalkBack announced nothing and didn't say a tap cancels.
                val transferDescription = stringResource(R.string.brink_ui_downloading_cancel_download_452d6d)
                if (transferring) Box(Modifier.semantics { contentDescription = transferDescription }) {
                    BrinkDownloadRing(model, episode.id, initialDownloadProgress)
                }
                else if (downloading) Icon(BrinkSymbols.Schedule, stringResource(R.string.brink_ui_download_queued_cancel_download_390089))
                else Icon(if (downloaded) BrinkSymbols.Check else BrinkSymbols.Download,
                    stringResource(if (keptForPlayback) R.string.brink_ui_downloaded_c61970 else if (downloaded) R.string.brink_ui_downloaded_remove_download_adfb19
                        else R.string.brink_car_download_episode))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(when {
            downloading -> R.string.brink_ui_cancel_download_67bb11
            downloaded -> R.string.brink_ui_remove_download_147742
            else -> R.string.brink_ui_download_d6eafe
        })) }, leadingIcon = { Icon(when { downloaded -> BrinkSymbols.Check; downloading -> BrinkSymbols.Close; else -> BrinkSymbols.Download }, null) },
            enabled = downloadEnabled, onClick = { menu.dismiss(); downloadAction() }) })
    }
}
