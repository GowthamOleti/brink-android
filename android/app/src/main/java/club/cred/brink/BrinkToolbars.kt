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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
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
import androidx.compose.ui.unit.dp

internal const val BRINK_PROFILE_TAB = 4
private val brinkNavigationDestinations = listOf(
    "Inbox" to Icons.Default.Inbox,
    "Up Next" to Icons.AutoMirrored.Filled.QueueMusic,
    "Library" to Icons.Default.LibraryMusic,
    "Search" to Icons.Default.Search,
    "Profile" to Icons.Default.AccountCircle,
)

@Composable
private fun brinkNavigationLabel(label: String): String =
    if (label == "Inbox") stringResource(R.string.brink_nav_inbox) else brinkUiLabel(label)

@Composable
internal fun BrinkSideNavigation(navigation: BrinkNavigation, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier) {
    val sidebar = navigation == BrinkNavigation.Sidebar
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start + WindowInsetsSides.Vertical))
            .verticalScroll(rememberScrollState()).selectableGroup().padding(horizontal = if (sidebar) 12.dp else 0.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (sidebar) Text(stringResource(R.string.app_name), style = MaterialTheme.typography.titleLargeEmphasized,
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, top = 8.dp, bottom = 16.dp))
            brinkNavigationDestinations.forEachIndexed { index, (label, icon) ->
                val title = brinkNavigationLabel(label)
                if (sidebar) NavigationDrawerItem(label = { Text(title) }, selected = selected == index,
                    onClick = { onSelect(index) }, icon = { Icon(icon, null) })
                else NavigationRailItem(selected = selected == index, onClick = { onSelect(index) }, icon = { Icon(icon, null) },
                    label = { Text(title, maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) })
            }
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
        val margin = if (maxWidth < 320.dp) BrinkSpacing.medium else BrinkSpacing.large
        val barWidth = (maxWidth - margin * 2).coerceIn(0.dp, 320.dp)
        val padding = BrinkSpacing.medium
        val gap = if (barWidth < 256.dp) BrinkSpacing.small else BrinkSpacing.medium
        val buttonSpace = barWidth - padding * 2 - gap * (destinations.size - 1)
        if (buttonSpace <= 0.dp) return@BoxWithConstraints
        // Give the selected tab about two slots. Use some of that width for 48dp targets on narrow screens.
        val buttonSize = (buttonSpace / (destinations.size + 1)).coerceAtLeast(48.dp)
            .coerceAtMost(buttonSpace / destinations.size)
        val extraWidth = buttonSpace - buttonSize * destinations.size
        val buttonHeight = buttonSize.coerceAtLeast(48.dp)
        Surface(
            modifier = Modifier.width(barWidth).padding(vertical = BrinkSpacing.medium)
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
                    val targetFill = if (active) colors.inverseSurface else colors.surfaceContainerHigh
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
    HorizontalFloatingToolbar(expanded = true, modifier = Modifier.size(48.dp)
        .shadow(BrinkElevation.level3, FloatingToolbarDefaults.ContainerShape, clip = false)
        .brinkFrostedSurface(FloatingToolbarDefaults.ContainerShape, MaterialTheme.colorScheme.surfaceContainer),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = brinkFloatingContainerColor(MaterialTheme.colorScheme.surfaceContainer)),
        expandedShadowElevation = 0.dp, contentPadding = PaddingValues(0.dp)) {
        IconButton(onClick = { feedback(BrinkHaptic.Selection); onExpand() }, enabled = enabled, modifier = Modifier.size(48.dp).semantics {
            contentDescription = "${destination.first} selected. Show all navigation destinations"
            customActions = destinations.mapIndexed { index, item ->
                CustomAccessibilityAction("Open ${item.first}") { if (enabled) { onSelect(index); true } else false }
            }
        }) { Icon(destination.second, null) }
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
    playLabel: String = "Play", showQueue: Boolean = true, height: androidx.compose.ui.unit.Dp = 56.dp,
    showDownload: Boolean = true, artworkSurface: BrinkArtworkSurface = BrinkArtworkSurface.Home) {
    val artwork = brinkEpisodeArtwork(episode, artworkSurface)
    BrinkEpisodeButtonsContent(episode, active = state.current?.id == episode.id && state.playing,
        current = state.current?.id == episode.id, queued = episode.id in state.queueSet, download = state.downloads[episode.id], connected = state.connected,
        model = model, play = play, playLabel = playLabel, showQueue = showQueue, height = height, showDownload = showDownload, artwork = artwork)
}

@Composable
private fun BrinkEpisodeButtonsContent(episode: Episode, active: Boolean, current: Boolean, queued: Boolean, download: OfflineDownload?,
    connected: Boolean, model: BrinkViewModel, play: () -> Unit, playLabel: String, showQueue: Boolean,
    height: androidx.compose.ui.unit.Dp, showDownload: Boolean, artwork: String) {
    val feedback = LocalBrinkFeedback.current
    val sources = remember { List(3) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    val fill = rememberEpisodePlayTint(episode.artwork, artwork, MaterialTheme.colorScheme.surface)
        ?: MaterialTheme.colorScheme.primary
    val playColors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = BrinkArtworkTones.ink(fill))
    val pressed by sources[0].collectIsPressedAsState()
    val hasDownloadAction = showDownload && BrinkPublisherVideo.canDownload(episode)
    val shape = if (showQueue || hasDownloadAction) rememberBrinkConnectedPlayPauseShape(active, pressed, height)
        else rememberBrinkPlayPauseShape(active, pressed, height)
    val downloaded = download?.status == DownloadManager.STATUS_SUCCESSFUL
    val downloading = download?.status in BrinkDownloads.ACTIVE_PHASES
    val transferring = download?.status == DownloadManager.STATUS_RUNNING
    val playAction = { feedback(BrinkHaptic.Press); if (active) model.togglePlayback() else play() }
    // The playing episode can't be queued behind itself (the button did nothing); a queued one can be taken out.
    val queueAction = { feedback(BrinkHaptic.Confirm); if (queued) model.removeQueued(episode.id) else if (!current) model.enqueue(episode) }
    // Playback keeps the playing and waiting episodes' copies; removing one was refused after the tap.
    val keptForPlayback = downloaded && (current || queued)
    val downloadAction = {
        feedback(BrinkHaptic.Confirm)
        if (download == null || download.status == DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
    }
    ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        customItem(buttonGroupContent = {
            Button(onClick = playAction, enabled = connected, shape = shape, colors = playColors,
                interactionSource = sources[0], modifier = Modifier.weight(1f).height(height).animateWidth(sources[0], 4.dp)) {
                Icon(if (active) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(8.dp)); Text(if (active) "Pause" else playLabel, maxLines = 1)
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(if (active) "Pause" else playLabel) },
            enabled = connected, onClick = { menu.dismiss(); playAction() }) })
        if (showQueue) customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = queueAction, enabled = connected && !current,
                shapes = if (hasDownloadAction) IconButtonDefaults.shapes(shape = MaterialTheme.shapes.small, pressedShape = MaterialTheme.shapes.small)
                    else IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape),
                interactionSource = sources[1],
                modifier = Modifier.size(height).animateWidth(sources[1], 4.dp)) {
                Icon(if (queued) Icons.Default.PlaylistAddCheck else Icons.Default.PlaylistAdd, if (queued) "In Up Next. Remove from Up Next" else "Add to Up Next")
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(if (queued) "Remove from Up Next" else stringResource(R.string.brink_ui_add_to_queue_34b25c)) },
            enabled = connected && !current, onClick = { menu.dismiss(); queueAction() }) })
        if (hasDownloadAction) customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = downloadAction, enabled = episode.audio.startsWith("https://") && !keptForPlayback,
                shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape, pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape), interactionSource = sources[2],
                modifier = Modifier.size(height).animateWidth(sources[2], 4.dp)) {
                // Only a running transfer animates. Queued and paused-for-Wi-Fi downloads can wait for hours,
                // and an endless spinner on every visible row keeps a weak GPU redrawing at 60 fps.
                if (transferring) BrinkDownloadRing(model, episode.id, download?.progress ?: 0f)
                else if (downloading) Icon(Icons.Default.Schedule, "Download queued. Cancel download")
                else Icon(if (downloaded) Icons.Default.Check else Icons.Default.Download,
                    if (keptForPlayback) "Downloaded" else if (downloaded) "Downloaded. Remove download" else "Download episode")
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(when {
            downloading -> "Cancel download"
            downloaded -> "Remove download"
            else -> "Download"
        }) }, leadingIcon = if (downloaded) ({ Icon(Icons.Default.Check, null) }) else null,
            enabled = episode.audio.startsWith("https://") && !keptForPlayback, onClick = { menu.dismiss(); downloadAction() }) })
    }
}
