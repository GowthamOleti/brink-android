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
import kotlinx.coroutines.flow.map
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

internal const val BRINK_PROFILE_TAB = 4
internal val brinkNavigationDestinations = listOf(
    "Inbox" to BrinkSymbols.Inbox,
    "Up Next" to BrinkSymbols.QueueMusic,
    "Library" to BrinkSymbols.LibraryMusic,
    "Search" to BrinkSymbols.Search,
    "Profile" to BrinkSymbols.AccountCircle,
)

@Composable
internal fun brinkNavigationLabel(label: String): String =
    if (label == "Inbox") stringResource(R.string.brink_nav_inbox) else brinkUiLabel(label)

@Composable
internal fun BrinkSideNavigation(navigation: BrinkNavigation, selected: Int, onSelect: (Int) -> Unit, width: Dp,
    modifier: Modifier = Modifier, windowInsets: WindowInsets = WindowInsets.safeDrawing) {
    val expanded = navigation == BrinkNavigation.Sidebar
    val colors = MaterialTheme.colorScheme
    // A collapsed rail needs its full content width beside a landscape cutout or system navigation bar.
    // Keep the expanded sidebar's width owned by the adaptive shell, including its fold pane.
    val railModifier = if (expanded) modifier else modifier.background(colors.surfaceContainerLow)
        .windowInsetsPadding(windowInsets.only(WindowInsetsSides.Start))
    val railInsets = windowInsets.only(
        if (expanded) WindowInsetsSides.Start + WindowInsetsSides.Vertical else WindowInsetsSides.Vertical
    )
    val railState = rememberWideNavigationRailState(
        if (expanded) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed)
    LaunchedEffect(expanded) { if (expanded) railState.expand() else railState.collapse() }
    val items: @Composable () -> Unit = {
        brinkNavigationDestinations.forEachIndexed { index, (label, icon) ->
            val title = brinkNavigationLabel(label)
            // The selected tab takes the same pastel as in the floating bottom bar, with black ink; the baseline
            // secondary-container indicator was about 1.09:1 against the rail.
            val indicator = brinkPastelAccent(index)
            val ink = BrinkArtworkTones.ink(indicator)
            WideNavigationRailItem(
                selected = selected == index,
                onClick = { onSelect(index) },
                icon = { Icon(icon, null) },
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
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, top = 8.dp, bottom = 8.dp))
        }) else null,
    ) {
        if (expanded) items()
        else {
            // WideNavigationRail places items at fixed intervals. Give its collapsed items a bounded scroll
            // viewport so the last destination stays reachable on short landscape windows.
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) { items() }
        }
    }
}

@Composable
internal fun BrinkNavigationToolbar(selected: Int, onSelect: (Int) -> Unit, enabled: Boolean = true) {
    val colors = monochromeColors(LocalBrinkDarkTheme.current)
    val motion = MaterialTheme.motionScheme
    val animateColor = rememberBrinkDeviceProfile().decorativeEffects
    val destinations = brinkNavigationDestinations.take(BRINK_PROFILE_TAB)
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val margin = if (maxWidth < 320.dp) BrinkSpacing.space100 else BrinkSpacing.space200
        val barWidth = (maxWidth - margin * 2).coerceIn(0.dp, 320.dp)
        val padding = BrinkSpacing.space100
        val gap = if (barWidth < 256.dp) BrinkSpacing.space50 else BrinkSpacing.space100
        val buttonSpace = barWidth - padding * 2 - gap * (destinations.size - 1)
        if (buttonSpace <= 0.dp) return@BoxWithConstraints
        // Give the selected tab about two slots. Use some of that width for 48dp targets on narrow screens.
        val buttonSize = (buttonSpace / (destinations.size + 1)).coerceAtLeast(48.dp)
            .coerceAtMost(buttonSpace / destinations.size)
        val extraWidth = buttonSpace - buttonSize * destinations.size
        val buttonHeight = buttonSize.coerceAtLeast(48.dp)
        Surface(
            modifier = Modifier.width(barWidth).padding(vertical = BrinkSpacing.space100)
                .shadow(BrinkElevation.level3, CircleShape, clip = false)
                .brinkFrostedSurface(CircleShape, colors.surfaceContainerLow),
            shape = CircleShape, color = Color.Transparent, contentColor = colors.onSurface,
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().selectableGroup().padding(padding),
                horizontalArrangement = Arrangement.spacedBy(gap),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                destinations.forEachIndexed { index, (label, icon) ->
                    val active = selected == index
                    val target = if (active) 1f else 0f
                    val expansion by animateFloatAsState(target, motion.fastSpatialSpec(), label = "$label tab width")
                    val interactions = remember { MutableInteractionSource() }
                    val pressed by interactions.collectIsPressedAsState()
                    val radius by animateDpAsState(if (pressed) 16.dp else buttonHeight / 2,
                        motion.fastSpatialSpec(), label = "$label tab corners")
                    // Each tab has its own pastel once selected (Inbox lavender, Up Next peach, Library sky, Search
                    // blush), with black ink; the others stay neutral.
                    val targetFill = if (active) brinkPastelAccent(index) else colors.surfaceContainerHigh
                    val fill = if (animateColor) animateColorAsState(targetFill, motion.fastEffectsSpec(),
                        label = "$label tab color").value else targetFill
                    val ink = BrinkArtworkTones.ink(fill)
                    Box(
                        modifier = Modifier.weight((buttonSize + extraWidth * expansion.coerceIn(0f, 1f)).value)
                            .height(buttonHeight).clip(RoundedCornerShape(radius.coerceIn(0.dp, buttonHeight / 2))).background(fill)
                            .selectable(active, enabled = enabled, role = Role.Tab, interactionSource = interactions,
                                indication = ripple(color = ink), onClick = { onSelect(index) }),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(icon, brinkNavigationLabel(label), Modifier.size(24.dp), tint = ink)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkCompactNavigationToolbar(selected: Int, onExpand: () -> Unit, onSelect: (Int) -> Unit, enabled: Boolean) {
    val feedback = LocalBrinkFeedback.current
    val destinations = brinkNavigationDestinations.take(BRINK_PROFILE_TAB)
    val destination = destinations.getOrElse(selected) { destinations.first() }
    val selectedDescription = stringResource(R.string.brink_ui_selected_show_all_navigation_destination_92fe23,
        brinkNavigationLabel(destination.first))
    val openLabels = destinations.map { stringResource(R.string.brink_ui_open_416b51, brinkNavigationLabel(it.first)) }
    HorizontalFloatingToolbar(expanded = true, modifier = Modifier.size(48.dp)
        .shadow(BrinkElevation.level3, FloatingToolbarDefaults.ContainerShape, clip = false)
        .brinkFrostedSurface(FloatingToolbarDefaults.ContainerShape, MaterialTheme.colorScheme.surfaceContainer),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = brinkFloatingContainerColor(MaterialTheme.colorScheme.surfaceContainer)),
        expandedShadowElevation = 0.dp, contentPadding = PaddingValues(0.dp)) {
        IconButton(onClick = { feedback(BrinkHaptic.Selection); onExpand() }, enabled = enabled, modifier = Modifier.size(48.dp).semantics {
            contentDescription = selectedDescription
            customActions = destinations.indices.map { index ->
                CustomAccessibilityAction(openLabels[index]) { if (enabled) { onSelect(index); true } else false }
            }
        }, shapes = IconButtonDefaults.shapes()) { Icon(destination.second, null) }
    }
}

/** Determinate ring fed by live byte progress; indeterminate only while bytes flow with an unknown size. */
@Composable
private fun BrinkDownloadRing(model: BrinkViewModel, episodeId: String, initial: Float) {
    val live by remember(model, episodeId) {
        model.downloadProgress.map { downloads -> downloads[episodeId]?.takeIf { it.totalBytes > 0 }?.progress ?: -1f }
            .distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = if (initial > 0f) initial else -1f)
    if (live >= 0f) CircularProgressIndicator(progress = { live.coerceIn(0f, 1f) }, modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
    else CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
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
    ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), verticalAlignment = Alignment.CenterVertically) {
        customItem(buttonGroupContent = {
            Button(onClick = playAction, enabled = connected, shape = shape, colors = playColors,
                interactionSource = sources[0], modifier = Modifier.weight(1f).height(height).animateWidth(sources[0], 4.dp)) {
                BrinkPlaybackGlyph(active)
                Spacer(Modifier.width(BrinkSpacing.space100)); Text(if (active) stringResource(R.string.brink_ui_pause_858e4b) else playLabel, maxLines = 1)
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(if (active) stringResource(R.string.brink_ui_pause_858e4b) else playLabel) },
            enabled = connected, onClick = { menu.dismiss(); playAction() }) })
        if (showQueue) customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = queueAction, enabled = connected && !current,
                shapes = if (hasDownloadAction) IconButtonDefaults.shapes(shape = MaterialTheme.shapes.small, pressedShape = MaterialTheme.shapes.small)
                    else IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                interactionSource = sources[1],
                modifier = Modifier.size(height).animateWidth(sources[1], 4.dp)) {
                Icon(if (queued) BrinkSymbols.PlaylistAddCheck else BrinkSymbols.PlaylistAdd, stringResource(if (queued) R.string.brink_ui_in_up_next_remove_from_up_next_b8a5cc else R.string.brink_ui_add_to_queue_34b25c))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(stringResource(if (queued) R.string.brink_ui_remove_from_up_next_357fcf else R.string.brink_ui_add_to_queue_34b25c)) },
            enabled = connected && !current, onClick = { menu.dismiss(); queueAction() }) })
        if (hasDownloadAction) customItem(buttonGroupContent = {
            // A copy kept for Up Next can't be removed, but it is downloaded: the disabled style (12% fill, 38% ink)
            // hid the check entirely on dark pages. Keep it non-interactive and drawn as a status.
            val tonal = IconButtonDefaults.filledTonalIconButtonColors()
            FilledTonalIconButton(onClick = downloadAction, enabled = downloadEnabled,
                colors = if (keptForPlayback) tonal.copy(disabledContainerColor = tonal.containerColor,
                    disabledContentColor = tonal.contentColor) else tonal,
                shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape, pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape), interactionSource = sources[2],
                modifier = Modifier.size(height).animateWidth(sources[2], 4.dp)) {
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
        })) }, leadingIcon = if (downloaded) ({ Icon(BrinkSymbols.Check, null) }) else null,
            enabled = downloadEnabled, onClick = { menu.dismiss(); downloadAction() }) })
    }
}
