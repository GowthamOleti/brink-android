@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import club.cred.brink.thirdparty.PocketCastsQueueRowAction

import coil3.compose.AsyncImage
import club.cred.brink.thirdparty.PocketEpisodeRow
import club.cred.brink.thirdparty.PocketCastsEpisodeRowAction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import android.app.DownloadManager
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkLoadingIndicator(modifier: Modifier = Modifier) {
    if (rememberBrinkDeviceProfile().constrained) {
        CircularProgressIndicator(modifier.size(32.dp), strokeWidth = 3.dp)
    } else LoadingIndicator(modifier)
}

@Composable
internal fun ActionIcon(icon: ImageVector, label: String, modifier: Modifier = Modifier, enabled: Boolean = true, event: BrinkHaptic = BrinkHaptic.Press, onClick: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    IconButton(onClick = { feedback(event); onClick() }, shapes = IconButtonDefaults.shapes(), modifier = modifier, enabled = enabled) {
        Icon(icon, label)
    }
}

@Composable
internal fun PrimaryAction(label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    Button(onClick = { haptic(false); onClick() }, shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 56.dp), enabled = enabled) {
        Icon(icon, null); Spacer(Modifier.width(ButtonDefaults.IconSpacing)); Text(label)
    }
}

@Composable
internal fun Cover(artwork: Int, modifier: Modifier = Modifier, size: Dp = 64.dp, artworkUrl: String = "",
    elevation: Dp = 0.dp, contentScale: ContentScale = ContentScale.Crop, onClick: (() -> Unit)? = null, label: String = "Open podcast show", cornerRadius: Dp = 8.dp, fallbackArtworkUrl: String = "") {
    val feedback = LocalBrinkFeedback.current
    key(artwork, artworkUrl, fallbackArtworkUrl, LocalBrinkArtworkGeneration.current) {
        var fallback by remember { mutableIntStateOf(0) }
        var loading by remember { mutableStateOf(true) }
        Box(modifier.size(size).shadow(elevation, RoundedCornerShape(cornerRadius)).clip(RoundedCornerShape(cornerRadius))
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onClick != null) Modifier.semantics { contentDescription = label }.clickable(role = Role.Button) { feedback(BrinkHaptic.Press); onClick() } else Modifier), contentAlignment = Alignment.Center) {
            // Both remote covers and bundled fallbacks are decoded/downsampled by Coil off-main.
            // painterResource here used to synchronously decode 1400–3000px JPEGs per visible row.
            AsyncImage(model = when {
                fallback == 2 || artworkUrl.isBlank() -> artwork
                fallback == 1 -> fallbackArtworkUrl
                else -> artworkUrl
            },
                contentDescription = null, contentScale = contentScale, modifier = Modifier.fillMaxSize(),
                onLoading = { loading = true }, onSuccess = {
                    loading = false
                    if (fallback == 0) BrinkArtworkLoadSignals.loaded(BrinkArtworkLoadSignals.key(artwork, artworkUrl))
                },
                onError = {
                    if (fallback == 0 && artworkUrl.isNotBlank()) fallback = if (fallbackArtworkUrl.isNotBlank() && fallbackArtworkUrl != artworkUrl) 1 else 2
                    else if (fallback == 1) fallback = 2
                    else loading = false
                })
            if (loading && size >= 128.dp) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
        }
    }
}

@Composable
internal fun SectionHeading(title: String, subtitle: String? = null, action: (() -> Unit)? = null, topSpacing: Dp = 24.dp) {
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = topSpacing, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) ActionIcon(Icons.AutoMirrored.Filled.ArrowForward, "See all $title", onClick = action)
    }
}

@Composable
internal fun EpisodeRow(episode: Episode, state: BrinkState, onPlay: () -> Unit, onShow: () -> Unit, onQueue: () -> Unit, onLike: () -> Unit, onPlaylist: (() -> Unit)? = null, model: BrinkViewModel? = null, selection: BrinkEpisodeSelection? = null, durationLabel: String? = null) {
    var archiveConfirmation by remember(episode.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    val active = state.current?.id == episode.id
    val selectionMode = selection?.active == true
    val selected = selectionMode && episode.id in selection!!.ids
    val selectionEnabled = !state.bulkWorking && !state.restoring && !state.loadFailed
    val feedback = LocalBrinkFeedback.current
    fun selectEpisode() { if (selectionEnabled) { feedback(BrinkHaptic.Selection); selection?.toggle(episode.id) } }
    val primary = if (model != null) BrinkEpisodeRowPolicy.primary(state, episode)
        else if (active && state.playing) PocketCastsEpisodeRowAction.Pause else PocketCastsEpisodeRowAction.Play
    val queueSwipe = BrinkEpisodeRowPolicy.queue(state, episode.id)
    val queueSwipeLabel = queueSwipe?.let(BrinkEpisodeRowPolicy::queueLabel)
    val archiveSwipeLabel = if (episode.showId == "local-files") null else if (episode.id in state.archived) "Unarchive" else "Archive"
    fun archiveEpisode() {
        if (!selectionEnabled || model == null) return
        if (episode.id in state.archived) model.setArchived(listOf(episode.id), false) else archiveConfirmation = true
    }
    val downloadStatus = state.downloads[episode.id]?.status
    val duration = durationLabel ?: if (episode.durationSeconds > 0) "${episode.durationSeconds / 60} min" else "Duration unavailable"
    val context = androidx.compose.ui.platform.LocalContext.current
    val leadingTray = buildList {
        if (queueSwipe != null && queueSwipeLabel != null) add(BrinkSwipeAction(queueSwipeLabel,
            if (queueSwipe == PocketCastsQueueRowAction.Remove) Icons.Default.RemoveCircleOutline else Icons.AutoMirrored.Filled.QueueMusic) { model?.episodeQueueSwipe(episode) })
        when (queueSwipe) {
            PocketCastsQueueRowAction.Next -> add(BrinkSwipeAction("Play last", Icons.Default.PlaylistAdd) { model?.enqueue(episode, next = false) })
            PocketCastsQueueRowAction.Last -> add(BrinkSwipeAction("Play next", Icons.Default.PlaylistPlay) { model?.enqueue(episode, next = true) })
            else -> Unit
        }
    }
    val trailingTray = buildList {
        archiveSwipeLabel?.let { label -> add(BrinkSwipeAction(label, if (label == "Unarchive") Icons.Default.Unarchive else Icons.Default.Archive, ::archiveEpisode)) }
        if (episode.link.startsWith("https://") || episode.audio.startsWith("https://")) add(BrinkSwipeAction("Share", Icons.Default.Share) {
            context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, "${episode.title} — ${episode.showTitle}\n${episode.link.ifBlank { episode.audio }}")
            }, "Share episode"))
        })
    }
    BrinkEpisodeSwipe(enabled = model != null && !selectionMode && state.loaded && selectionEnabled && state.connected,
        episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(), leading = leadingTray, trailing = trailingTray) {
    Column {
    PocketEpisodeRow(
        title = episode.title, header = episode.showTitle,
        status = when {
            episode.id in state.archived -> "Archived · $duration"
            active && state.playing -> "Playing · $duration"
            downloadStatus == DownloadManager.STATUS_RUNNING -> "Downloading · $duration"
            downloadStatus == DownloadManager.STATUS_PENDING -> "Waiting to download · $duration"
            downloadStatus == DownloadManager.STATUS_PAUSED -> "Download paused · $duration"
            downloadStatus == DownloadManager.STATUS_FAILED -> "Download failed · $duration"
            else -> duration
        },
        active = active, inQueue = episode.id in state.queueSet,
        downloaded = state.downloads[episode.id]?.status == DownloadManager.STATUS_SUCCESSFUL,
        completed = episode.id in state.completed, enabled = if (selectionMode) selectionEnabled else state.connected && selectionEnabled,
        selected = selected,
        onLongClick = selection?.let { { if (selectionEnabled) { feedback(BrinkHaptic.Selection); it.start(episode.id) } } },
        onClick = { if (selectionMode) selectEpisode() else { haptic(false); onPlay() } },
        artwork = { Cover(episode.artwork, size = 56.dp, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists),
            onClick = if (selectionMode) ::selectEpisode else onShow,
            label = if (selectionMode) "Select ${episode.title}" else "Open ${episode.showTitle}") },
        trailing = {
            if (selectionMode) Checkbox(checked = selected, onCheckedChange = { selectEpisode() }, enabled = selectionEnabled)
            else BrinkIconActionGroup(listOf(
                BrinkIconAction(when (primary) {
                    PocketCastsEpisodeRowAction.Play -> Icons.Default.PlayArrow
                    PocketCastsEpisodeRowAction.Pause -> Icons.Default.Pause
                    PocketCastsEpisodeRowAction.RetryPlayback -> Icons.Default.Refresh
                    PocketCastsEpisodeRowAction.MarkUnplayed -> Icons.Default.CheckCircle
                    PocketCastsEpisodeRowAction.Download -> Icons.Default.Download
                    PocketCastsEpisodeRowAction.CancelDownload -> Icons.Default.Close
                }, "${BrinkEpisodeRowPolicy.label(primary)} ${episode.title}",
                    if (model != null) BrinkEpisodeRowPolicy.enabled(primary, state) else state.connected && selectionEnabled) {
                    haptic(false); if (model != null) model.episodeRowAction(episode, onPlay) else onPlay()
                },
                BrinkIconAction(Icons.Default.MoreVert, "Options for ${episode.title}", selectionEnabled) { haptic(false); menu = true }
            )) {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (selection != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_select_episode_1060cc)) }, enabled = selectionEnabled,
                        onClick = { feedback(BrinkHaptic.Selection); menu = false; selection.start(episode.id) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_episode_b717b4)) }, enabled = state.connected && selectionEnabled,
                        onClick = { haptic(false); menu = false; onPlay() })
                    if (model != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) }, enabled = state.connected && selectionEnabled,
                        onClick = { haptic(true); menu = false; model.enqueue(episode, true) })
                    if (model != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) }, enabled = state.connected && selectionEnabled,
                        onClick = { haptic(true); menu = false; model.enqueue(episode, false) })
                    DropdownMenuItem(text = { Text(if (episode.id in state.queueSet) "Remove from Up Next" else "Add to Up Next") }, enabled = state.connected && selectionEnabled,
                        onClick = { haptic(true); menu = false; if (episode.id in state.queueSet && model != null) model.removeQueued(episode.id) else onQueue() })
                    DropdownMenuItem(text = { Text(if (episode.id in state.liked) "Unlike episode" else "Like episode") }, enabled = selectionEnabled,
                        onClick = { haptic(true); menu = false; onLike() })
                    if (model != null) {
                        if (episode.showId != "local-files") DropdownMenuItem(text = { Text(if (episode.id in state.archived) "Unarchive episode" else "Archive episode…") }, enabled = selectionEnabled, onClick = {
                            menu = false
                            if (episode.id in state.archived) model.setArchived(listOf(episode.id), false) else archiveConfirmation = true
                        })
                        val download = state.downloads[episode.id]
                        if (episode.audio.startsWith("https://")) DropdownMenuItem(text = { Text(when (download?.status) {
                            DownloadManager.STATUS_SUCCESSFUL -> "Remove download"
                            DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> "Cancel download"
                            DownloadManager.STATUS_FAILED -> "Retry download"
                            else -> "Download episode"
                        }) }, enabled = selectionEnabled, onClick = {
                            haptic(true); menu = false
                            if (download == null || download.status == DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
                        })
                        DropdownMenuItem(text = { Text(if (episode.id in state.completed) "Mark unplayed" else "Mark played") }, enabled = selectionEnabled,
                            onClick = { haptic(true); menu = false; model.markCompleted(episode.id) })
                    }
                    if (onPlaylist != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_add_to_playlist_5d0200)) }, enabled = selectionEnabled,
                        onClick = { haptic(false); menu = false; onPlaylist() })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) }, onClick = { haptic(false); menu = false; onShow() })
                }
            }
        })
        if (archiveConfirmation && model != null) BrinkAlertDialog(onDismissRequest = { archiveConfirmation = false },
            title = { Text(stringResource(R.string.brink_ui_archive_episode_c9b729)) },
            text = { Text(stringResource(R.string.brink_ui_hide_this_episode_remove_its_offline_copy_and_remo_c9622d)) },
            confirmButton = { TextButton(enabled = selectionEnabled, onClick = { archiveConfirmation = false; feedback(BrinkHaptic.Confirm); model.setArchived(listOf(episode.id), true) }) { Text(stringResource(R.string.brink_ui_archive_66f480)) } },
            dismissButton = { TextButton(onClick = { archiveConfirmation = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
        EpisodeListeningProgress(episode, state, Modifier.padding(start = 88.dp, end = 24.dp, bottom = 8.dp))
    }
    }
}

@Composable
internal fun EpisodeRail(episodes: List<Episode>, state: BrinkState, onPlay: (Episode) -> Unit, onShow: (String) -> Unit) {
    val haptic = LocalBrinkHaptic.current
    LazyRow(contentPadding = PaddingValues(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(episodes, key = { it.id }) { episode ->
            Card(onClick = { haptic(false); onShow(episode.showId) }, modifier = Modifier.width(176.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Cover(episode.artwork, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists),
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f), size = 176.dp, onClick = { onShow(episode.showId) })
                Column(Modifier.padding(top = 10.dp, bottom = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(episode.showTitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(episode.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 2, minLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(episode.date, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { haptic(false); onPlay(episode) }, enabled = state.connected, contentPadding = PaddingValues(0.dp)) { Icon(Icons.Default.PlayCircleOutline, null); Spacer(Modifier.width(6.dp)); Text("${episode.durationSeconds / 60} min") }
                }
            }
        }
    }
}

@Composable
internal fun EmptyCollection(title: String, message: String, icon: ImageVector = Icons.Default.Headphones,
    action: (@Composable () -> Unit)? = null) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        BrinkShapedIcon(icon, BrinkShapes.EmptyState, containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer, size = 72.dp)
        Text(title, style = MaterialTheme.typography.titleLarge)
        Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        action?.invoke()
    }
}
