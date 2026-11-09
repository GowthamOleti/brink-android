@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.app.DownloadManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkNavigationToolbar(selected: Int, onSelect: (Int) -> Unit, enabled: Boolean = true) {
    HorizontalFloatingToolbar(expanded = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium)
            .shadow(BrinkElevation.level3, FloatingToolbarDefaults.ContainerShape, clip = false)
            .brinkFrostedSurface(FloatingToolbarDefaults.ContainerShape, MaterialTheme.colorScheme.surfaceContainer),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = brinkFloatingContainerColor(MaterialTheme.colorScheme.surfaceContainer)),
        expandedShadowElevation = 0.dp,
        contentPadding = PaddingValues(BrinkSpacing.small)) {
        listOf("Home" to Icons.Default.Home, "Up Next" to Icons.AutoMirrored.Filled.QueueMusic,
            "Library" to Icons.Default.LibraryMusic, "Search" to Icons.Default.Search).forEachIndexed { index, (label, icon) ->
            IconToggleButton(checked = selected == index, onCheckedChange = { onSelect(index) }, enabled = enabled,
                shapes = IconButtonDefaults.toggleableShapes(shape = CircleShape, pressedShape = CircleShape, checkedShape = CircleShape),
                modifier = Modifier.weight(1f).height(64.dp).semantics { role = Role.Tab; contentDescription = label },
                colors = IconButtonDefaults.iconToggleButtonColors(
                    checkedContainerColor = MaterialTheme.colorScheme.inverseSurface,
                    checkedContentColor = MaterialTheme.colorScheme.inverseOnSurface)) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                    Icon(icon, null, Modifier.size(24.dp))
                    Text(label, style = MaterialTheme.typography.labelSmall, maxLines = 1)
                }
            }
        }
    }
}

@Composable
internal fun BrinkCompactNavigationToolbar(selected: Int, onExpand: () -> Unit, onSelect: (Int) -> Unit, enabled: Boolean) {
    val feedback = LocalBrinkFeedback.current
    val destinations = listOf("Home" to Icons.Default.Home, "Up Next" to Icons.AutoMirrored.Filled.QueueMusic,
        "Library" to Icons.Default.LibraryMusic, "Search" to Icons.Default.Search)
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

@Composable
internal fun BrinkEpisodeToolbar(episode: Episode, state: BrinkState, model: BrinkViewModel, play: () -> Unit) {
    HorizontalFloatingToolbar(expanded = true,
        modifier = Modifier.fillMaxWidth().padding(BrinkSpacing.large)
            .shadow(BrinkElevation.level3, FloatingToolbarDefaults.ContainerShape, clip = false)
            .brinkFrostedSurface(FloatingToolbarDefaults.ContainerShape, MaterialTheme.colorScheme.surfaceContainer),
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(toolbarContainerColor = brinkFloatingContainerColor(MaterialTheme.colorScheme.surfaceContainer)),
        expandedShadowElevation = 0.dp, contentPadding = PaddingValues(BrinkSpacing.medium)) {
        BrinkEpisodeButtons(episode, state, model, play)
    }
}

@Composable
internal fun BrinkEpisodeButtons(episode: Episode, state: BrinkState, model: BrinkViewModel, play: () -> Unit,
    playLabel: String = "Play", showQueue: Boolean = true, height: androidx.compose.ui.unit.Dp = 56.dp) {
    val feedback = LocalBrinkFeedback.current
    val sources = remember { List(3) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    val active = state.current?.id == episode.id && state.playing
    val queued = episode.id in state.queueSet
    val download = state.downloads[episode.id]
    val downloading = download?.status in listOf(DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED)
    val playAction = { feedback(BrinkHaptic.Press); if (active) model.togglePlayback() else play() }
    val queueAction = { feedback(BrinkHaptic.Confirm); if (!queued) model.enqueue(episode) }
    val downloadAction = {
        feedback(BrinkHaptic.Confirm)
        if (download == null || download.status == DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
    }
    ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        customItem(buttonGroupContent = {
            Button(onClick = playAction, enabled = state.connected, shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape, pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape),
                interactionSource = sources[0], modifier = Modifier.weight(1f).height(height).animateWidth(sources[0], 4.dp)) {
                Icon(if (active) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(8.dp)); Text(if (active) "Pause" else playLabel, maxLines = 1)
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(if (active) "Pause" else playLabel) },
            enabled = state.connected, onClick = { menu.dismiss(); playAction() }) })
        if (showQueue) customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = queueAction, enabled = state.connected && !queued,
                shapes = IconButtonDefaults.shapes(shape = MaterialTheme.shapes.small, pressedShape = MaterialTheme.shapes.small), interactionSource = sources[1],
                modifier = Modifier.size(height).animateWidth(sources[1], 4.dp)) {
                Icon(if (queued) Icons.Default.PlaylistAddCheck else Icons.Default.PlaylistAdd, if (queued) "Already in queue" else "Add to queue")
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text("Add to queue") }, enabled = state.connected && !queued,
            onClick = { menu.dismiss(); queueAction() }) })
        customItem(buttonGroupContent = {
            FilledTonalIconButton(onClick = downloadAction, enabled = episode.audio.startsWith("https://"),
                shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape, pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape), interactionSource = sources[2],
                modifier = Modifier.size(height).animateWidth(sources[2], 4.dp)) {
                if (downloading) CircularProgressIndicator(Modifier.size(24.dp), strokeWidth = 2.dp)
                else Icon(if (download?.status == DownloadManager.STATUS_SUCCESSFUL) Icons.Default.DownloadDone else Icons.Default.Download,
                    if (download?.status == DownloadManager.STATUS_SUCCESSFUL) "Remove download" else "Download episode")
            }
        }, menuContent = { menu -> DropdownMenuItem(text = { Text(if (downloading) "Cancel download" else "Download") },
            enabled = episode.audio.startsWith("https://"), onClick = { menu.dismiss(); downloadAction() }) })
    }
}
