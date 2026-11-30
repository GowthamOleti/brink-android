@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.app.DownloadManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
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
    HorizontalFloatingToolbar(expanded = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium)
            .shadow(BrinkElevation.level3, FloatingToolbarDefaults.ContainerShape, clip = false)
            .brinkFrostedSurface(FloatingToolbarDefaults.ContainerShape, MaterialTheme.colorScheme.surfaceContainer),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = brinkFloatingContainerColor(MaterialTheme.colorScheme.surfaceContainer)),
        expandedShadowElevation = 0.dp,
        contentPadding = PaddingValues(BrinkSpacing.small)) {
        brinkNavigationDestinations.take(BRINK_PROFILE_TAB).forEachIndexed { index, (label, icon) ->
            val displayLabel = brinkNavigationLabel(label)
            val capsule = RoundedCornerShape(percent = 50)
            IconToggleButton(checked = selected == index, onCheckedChange = { onSelect(index) }, enabled = enabled,
                shapes = IconButtonDefaults.toggleableShapes(shape = capsule, pressedShape = MaterialTheme.shapes.large, checkedShape = capsule),
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).semantics { role = Role.Tab; contentDescription = displayLabel },
                colors = IconButtonDefaults.iconToggleButtonColors(
                    checkedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    checkedContentColor = MaterialTheme.colorScheme.onSurface,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val iconSize = Modifier.size(22.dp)
                    val selectedMotion = if (rememberBrinkDeviceProfile().decorativeEffects) {
                        val lift by animateFloatAsState(if (selected == index) 1f else 0f,
                            MaterialTheme.motionScheme.fastSpatialSpec(), label = "Tab selection")
                        Modifier.graphicsLayer {
                            scaleX = 1f + .08f * lift
                            scaleY = scaleX
                            translationY = -1.5.dp.toPx() * lift
                        }
                    } else Modifier
                    Icon(icon, null, iconSize.then(selectedMotion))
                    Text(displayLabel, style = if (selected == index) MaterialTheme.typography.labelSmallEmphasized else MaterialTheme.typography.labelSmall,
                        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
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
                else if (downloading) Icon(Icons.Default.Schedule, stringResource(R.string.brink_download_queued_cancel))
                else Icon(if (downloaded) Icons.Default.Check else Icons.Default.Download,
                    stringResource(if (keptForPlayback) R.string.brink_download_downloaded else if (downloaded) R.string.brink_download_downloaded_remove
                        else R.string.brink_car_download_episode))
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(when {
            downloading -> "Cancel download"
            downloaded -> "Remove download"
            else -> "Download"
        }) }, leadingIcon = if (downloaded) ({ Icon(Icons.Default.Check, null) }) else null,
            enabled = episode.audio.startsWith("https://") && !keptForPlayback, onClick = { menu.dismiss(); downloadAction() }) })
    }
}
