@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import club.cred.brink.thirdparty.PocketCastsQueueRowAction

import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.network.HttpException
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import club.cred.brink.thirdparty.PocketEpisodeRow
import club.cred.brink.thirdparty.PocketCastsEpisodeRowAction
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.text.font.FontWeight
import android.app.DownloadManager
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
internal fun BrinkLoadingIndicator(modifier: Modifier = Modifier) {
    if (rememberBrinkDeviceProfile().constrained) {
        CircularProgressIndicator(modifier.size(32.dp), strokeWidth = 3.dp)
    } else LoadingIndicator(modifier)
}

/** A wait inside a row, button or list slot: the expressive indicator, or a thin spinner on low-RAM devices. */
@Composable
internal fun BrinkInlineLoadingIndicator(modifier: Modifier = Modifier, size: Dp = 24.dp) {
    if (rememberBrinkDeviceProfile().constrained) CircularProgressIndicator(modifier.size(size), strokeWidth = 2.dp)
    else LoadingIndicator(modifier.size(size))
}

/** Task progress: the expressive wavy track, or a flat one on low-RAM devices. A null [progress] is indeterminate. */
@Composable
internal fun BrinkLinearProgress(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    val wavy = !rememberBrinkDeviceProfile().constrained
    when {
        progress == null -> if (wavy) LinearWavyProgressIndicator(modifier) else LinearProgressIndicator(modifier)
        wavy -> LinearWavyProgressIndicator(progress = progress, modifier = modifier)
        else -> LinearProgressIndicator(progress = progress, modifier = modifier)
    }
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
    elevation: Dp = 0.dp, contentScale: ContentScale = ContentScale.Crop, onClick: (() -> Unit)? = null, label: String = "Open podcast show", cornerRadius: Dp = 8.dp, fallbackArtworkUrl: String = "",
    blendInto: Color? = null, decodeSizePx: Int? = null, imageAlignment: Alignment = Alignment.Center,
    showPlaceholder: Boolean = false) {
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val transform = if (blendInto == null) AsyncImagePainter.DefaultTransform else {
        val blend = remember(blendInto) { CoverBlend(blendInto) }
        val currentBlend = rememberUpdatedState(blend)
        remember {
            { state: AsyncImagePainter.State ->
                when (state) {
                    is AsyncImagePainter.State.Success -> state.copy(painter = BlendedCoverPainter(state.painter, currentBlend))
                    is AsyncImagePainter.State.Loading -> state.copy(painter = state.painter?.let { BlendedCoverPainter(it, currentBlend) })
                    else -> state
                }
            }
        }
    }
    key(artwork, artworkUrl, fallbackArtworkUrl, LocalBrinkArtworkGeneration.current) {
        var showFallback by remember { mutableStateOf(false) }
        var fallbackFailed by remember { mutableStateOf(false) }
        var loading by remember { mutableStateOf(true) }
        var failed by remember { mutableStateOf(false) }
        var recoverOnReconnect by remember { mutableStateOf(false) }
        var request by remember { mutableIntStateOf(0) }
        var retries by remember { mutableIntStateOf(0) }
        var retryDelay by remember { mutableStateOf<Long?>(null) }
        val scheduledRetry = retryDelay
        if (scheduledRetry != null) LaunchedEffect(request, scheduledRetry) {
            delay(scheduledRetry)
            retries++; failed = false; retryDelay = null; request++
        }
        if (failed && recoverOnReconnect && scheduledRetry == null) LaunchedEffect(Unit) {
            BrinkArtworkLoadSignals.networkRestored.first()
            retries = 0; failed = false; retryDelay = null; request++
        }
        Box(modifier.size(size).shadow(elevation, RoundedCornerShape(cornerRadius)).clip(RoundedCornerShape(cornerRadius))
            .background(blendInto ?: if (showPlaceholder) Color(0xFF242424) else MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onClick != null) Modifier.semantics { contentDescription = label }.clickable(role = Role.Button) { feedback(BrinkHaptic.Press); onClick() } else Modifier), contentAlignment = Alignment.Center) {
            if (showPlaceholder && (artworkUrl.isBlank() || loading || failed)) {
                Icon(Icons.Default.Podcasts, null, Modifier.size(if (size < 80.dp) 22.dp else 40.dp), tint = Color(0xFFBDBDBD))
            }
            if (artworkUrl.isBlank() || showFallback) {
                val fallbackUrl = fallbackArtworkUrl.takeIf { showFallback && !fallbackFailed && it.isNotBlank() && it != artworkUrl }
                val fallbackData = fallbackUrl ?: artwork
                val fallbackModel = remember(context, fallbackData, decodeSizePx) {
                    if (decodeSizePx == null) fallbackData
                    else ImageRequest.Builder(context).data(fallbackData).size(decodeSizePx).build()
                }
                AsyncImage(model = fallbackModel, contentDescription = null, alignment = imageAlignment,
                    contentScale = contentScale, transform = transform,
                    modifier = Modifier.matchParentSize(), onState = { imageState ->
                        when (imageState) {
                            is AsyncImagePainter.State.Error -> fallbackFailed = true
                            is AsyncImagePainter.State.Success -> if (fallbackUrl != null) {
                                BrinkArtworkLoadSignals.loaded(BrinkArtworkLoadSignals.key(artwork, fallbackUrl), imageState.result.memoryCacheKey)
                            }
                            else -> Unit
                        }
                    })
            }
            if (artworkUrl.isNotBlank()) {
                val sourceKey = BrinkArtworkLoadSignals.key(artwork, artworkUrl)
                key(request) {
                    val model = remember(context, sourceKey, decodeSizePx) {
                        ImageRequest.Builder(context).data(artworkUrl).apply {
                            if (decodeSizePx != null) size(decodeSizePx)
                            BrinkArtworkLoadSignals.placeholder(sourceKey)?.let { placeholderMemoryCacheKey(it) }
                            if (request != 0) diskCachePolicy(CachePolicy.WRITE_ONLY)
                        }.build()
                    }
                    // The fallback stays visible beneath the original while it retries.
                    AsyncImage(model = model, contentDescription = null, alignment = imageAlignment,
                        contentScale = contentScale, transform = transform,
                        modifier = Modifier.matchParentSize(), onState = { imageState ->
                            when (imageState) {
                                AsyncImagePainter.State.Empty -> Unit
                                is AsyncImagePainter.State.Loading -> loading = true
                                is AsyncImagePainter.State.Success -> {
                                    loading = false; failed = false; showFallback = false
                                    BrinkArtworkLoadSignals.loaded(sourceKey, imageState.result.memoryCacheKey)
                                }
                                is AsyncImagePainter.State.Error -> {
                                    loading = false; failed = true; showFallback = true
                                    recoverOnReconnect = isTransientArtworkFailure(imageState.result.throwable)
                                    retryDelay = if (recoverOnReconnect) when (retries) {
                                        0 -> 900L
                                        1 -> 3_000L
                                        else -> null
                                    } else null
                                }
                            }
                        })
                }
                if (size >= 128.dp && loading && !showFallback) {
                    var showLoading by remember { mutableStateOf(false) }
                    LaunchedEffect(Unit) { delay(250); showLoading = true }
                    if (showLoading) BrinkInlineLoadingIndicator(size = 20.dp)
                }
                if (size >= 128.dp && failed && retryDelay == null) {
                    FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); retries = 0; failed = false; request++ },
                        modifier = Modifier.align(Alignment.BottomEnd).padding(8.dp), shapes = IconButtonDefaults.shapes()) {
                        Icon(Icons.Default.Refresh, stringResource(R.string.brink_design_retry_artwork))
                    }
                }
            }
        }
    }
}

private class CoverBlend(surface: Color) {
    private val clear = surface.copy(alpha = 0f)
    val bottom = Brush.verticalGradient(.68f to clear, .88f to surface.copy(alpha = .46f), 1f to surface)
    val sides = Brush.horizontalGradient(0f to surface, .07f to clear, .93f to clear, 1f to surface)
}

/** Sampled colors can change after Coil has already installed this painter. */
private class BlendedCoverPainter(private val artwork: Painter, private val currentBlend: State<CoverBlend>) : Painter() {
    override val intrinsicSize get() = artwork.intrinsicSize

    override fun DrawScope.onDraw() {
        with(artwork) { draw(size) }
        val blend = currentBlend.value
        drawRect(blend.bottom)
        if (size.width < size.height) drawRect(blend.sides)
    }
}

private fun isTransientArtworkFailure(failure: Throwable): Boolean = when (failure) {
    is HttpException -> failure.response.code == 408 || failure.response.code in 500..599
    is IOException -> true
    else -> false
}

@Composable
internal fun SectionHeading(title: String, subtitle: String? = null, action: (() -> Unit)? = null,
    topSpacing: Dp = BrinkSpacing.large, horizontal: Dp = BrinkSpacing.large) {
    Row(Modifier.fillMaxWidth().padding(start = horizontal, end = horizontal, top = topSpacing, bottom = BrinkSpacing.medium),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
            Text(title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLargeEmphasized)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) ActionIcon(Icons.AutoMirrored.Filled.ArrowForward, "See all $title", onClick = action)
    }
}

@Composable
internal fun BrinkShowEpisodeItem(episode: Episode, state: State<BrinkState>, model: BrinkViewModel,
    selection: BrinkEpisodeSelection, artworkUrl: String, openDetails: (String) -> Unit, play: (Episode) -> Unit) {
    val presentation by remember(episode, state) {
        derivedStateOf(structuralEqualityPolicy()) { BrinkEpisodeRowUi.from(episode, state.value, true) }
    }
    Surface(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.small),
        shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
        EpisodeRow(episode, presentation, { play(episode) }, {}, { model.enqueue(episode) }, { model.like(episode.id) },
            { model.requestPlaylist(episode.id) }, model, selection, null, artworkUrl, openDetails = { openDetails(episode.id) })
    }
}

@Composable
internal fun EpisodeRow(episode: Episode, state: BrinkState, onPlay: () -> Unit, onShow: () -> Unit, onQueue: () -> Unit, onLike: () -> Unit,
    onPlaylist: (() -> Unit)? = null, model: BrinkViewModel? = null, selection: BrinkEpisodeSelection? = null,
    durationLabel: String? = null, primaryPlayLabel: String? = null) {
    EpisodeRow(episode, BrinkEpisodeRowUi.from(episode, state, model != null), onPlay, onShow, onQueue, onLike,
        onPlaylist, model, selection, durationLabel, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists),
        primaryPlayLabel = primaryPlayLabel)
}

@Composable
private fun EpisodeRow(episode: Episode, ui: BrinkEpisodeRowUi, onPlay: () -> Unit, onShow: () -> Unit,
    onQueue: () -> Unit, onLike: () -> Unit, onPlaylist: (() -> Unit)?, model: BrinkViewModel?,
    selection: BrinkEpisodeSelection?, durationLabel: String?, artworkUrl: String, openDetails: (() -> Unit)? = null,
    primaryPlayLabel: String? = null) {
    val showPage = openDetails != null
    var archiveConfirmation by remember(episode.id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    val active = ui.active
    val selectionMode = selection?.active == true
    val selected = selectionMode && episode.id in selection!!.ids
    val selectionEnabled = ui.editable
    val feedback = LocalBrinkFeedback.current
    fun selectEpisode() { if (selectionEnabled) { feedback(BrinkHaptic.Selection); selection?.toggle(episode.id) } }
    val primary = if (primaryPlayLabel != null) PocketCastsEpisodeRowAction.Play else ui.primary
    val primaryEnabled = if (primaryPlayLabel != null) ui.loaded && ui.editable && ui.connected else ui.primaryEnabled
    val queueSwipe = ui.queueSwipe
    val queueSwipeLabel = queueSwipe?.let(BrinkEpisodeRowPolicy::queueLabel)
    val archiveSwipeLabel = if (episode.showId == "local-files") null else if (ui.archived) "Unarchive" else "Archive"
    fun archiveEpisode() {
        if (!selectionEnabled || model == null) return
        if (ui.archived) model.setArchived(listOf(episode.id), false) else archiveConfirmation = true
    }
    val downloadStatus = ui.downloadStatus
    val duration = durationLabel ?: ui.durationMs.takeIf { it > 0 }?.let(::brinkDuration) ?: "Duration unavailable"
    val releaseMetadata = if (showPage) {
        val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
        remember(episode.date, episode.publishedAt, duration, locale) {
            val date = episode.publishedAt.takeIf { it > 0 }?.let { published ->
                brinkReleaseDateFormat(locale).format(java.time.Instant.ofEpochMilli(published))
            } ?: episode.date.takeIf { it.isNotBlank() }
            if (date == null) duration else if (ui.durationMs <= 0) date else "$duration · $date"
        }
    } else duration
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
    BrinkEpisodeSwipe(enabled = model != null && !selectionMode && ui.loaded && selectionEnabled && ui.connected,
        episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(), leading = leadingTray, trailing = trailingTray) {
    Column {
    PocketEpisodeRow(
        title = episode.title, header = episode.showTitle,
        status = when {
            ui.archived -> "Archived · $releaseMetadata"
            active && ui.playing -> "Playing · $releaseMetadata"
            downloadStatus == DownloadManager.STATUS_RUNNING -> "Downloading · $releaseMetadata"
            downloadStatus == DownloadManager.STATUS_PENDING -> "Waiting to download · $releaseMetadata"
            downloadStatus == DownloadManager.STATUS_PAUSED -> "Download paused · $releaseMetadata"
            downloadStatus == DownloadManager.STATUS_FAILED -> "Download failed · $releaseMetadata"
            else -> releaseMetadata
        },
        active = active, inQueue = ui.queued,
        downloaded = ui.downloadStatus == DownloadManager.STATUS_SUCCESSFUL,
        completed = ui.completed, enabled = selectionEnabled && (selectionMode || showPage || ui.connected),
        selected = selected,
        statusLines = if (showPage) 3 else 1,
        onLongClick = selection?.let { { if (selectionEnabled) { feedback(BrinkHaptic.Selection); it.start(episode.id) } } },
        onClick = { if (selectionMode) selectEpisode() else { haptic(false); (openDetails ?: onPlay)() } },
        artwork = {
            val decodeSize = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.roundToPx().coerceIn(1, 224) }
            Cover(episode.artwork, size = 56.dp, artworkUrl = artworkUrl, decodeSizePx = decodeSize, showPlaceholder = showPage,
            onClick = if (selectionMode) ::selectEpisode else onShow.takeUnless { showPage },
            label = if (selectionMode) "Select ${episode.title}" else "Open ${episode.showTitle}") },
        footer = if (showPage) ({
            BrinkShowListeningProgress(ui, Modifier.padding(start = BrinkSpacing.large, end = BrinkSpacing.large,
                bottom = BrinkSpacing.large))
        }) else null,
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
                }, primaryPlayLabel ?: "${BrinkEpisodeRowPolicy.label(primary)} ${episode.title}", primaryEnabled) {
                    haptic(false)
                    if (model == null || primaryPlayLabel != null) onPlay() else model.episodeRowAction(episode, onPlay)
                },
                BrinkIconAction(Icons.Default.MoreVert, "Options for ${episode.title}", selectionEnabled) { haptic(false); menu = true }
            )) {
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    if (selection != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_select_episode_1060cc)) }, enabled = selectionEnabled,
                        onClick = { feedback(BrinkHaptic.Selection); menu = false; selection.start(episode.id) })
                    DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_episode_b717b4)) }, enabled = ui.connected && selectionEnabled,
                        onClick = { haptic(false); menu = false; onPlay() })
                    if (model != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) }, enabled = ui.connected && selectionEnabled,
                        onClick = { haptic(true); menu = false; model.enqueue(episode, true) })
                    if (model != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) }, enabled = ui.connected && selectionEnabled,
                        onClick = { haptic(true); menu = false; model.enqueue(episode, false) })
                    DropdownMenuItem(text = { Text(if (ui.queued) "Remove from Up Next" else "Add to Up Next") }, enabled = ui.connected && selectionEnabled,
                        onClick = { haptic(true); menu = false; if (ui.queued && model != null) model.removeQueued(episode.id) else onQueue() })
                    DropdownMenuItem(text = { Text(if (ui.liked) "Unlike episode" else "Like episode") }, enabled = selectionEnabled,
                        onClick = { haptic(true); menu = false; onLike() })
                    if (model != null) {
                        if (episode.showId != "local-files") DropdownMenuItem(text = { Text(if (ui.archived) "Unarchive episode" else "Archive episode…") }, enabled = selectionEnabled, onClick = {
                            menu = false
                            if (ui.archived) model.setArchived(listOf(episode.id), false) else archiveConfirmation = true
                        })
                        val download = ui.downloadStatus
                        if (episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode)) DropdownMenuItem(text = { Text(when (download) {
                            DownloadManager.STATUS_SUCCESSFUL -> "Remove download"
                            DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> "Cancel download"
                            DownloadManager.STATUS_FAILED -> "Retry download"
                            else -> "Download episode"
                        }) }, enabled = selectionEnabled, onClick = {
                            haptic(true); menu = false
                            if (download == null || download == DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
                        })
                        DropdownMenuItem(text = { Text(if (ui.completed) "Mark unplayed" else "Mark played") }, enabled = selectionEnabled,
                            onClick = { haptic(true); menu = false; model.markCompleted(episode.id) })
                    }
                    if (onPlaylist != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_add_to_playlist_5d0200)) }, enabled = selectionEnabled,
                        onClick = { haptic(false); menu = false; onPlaylist() })
                    if (!showPage) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) },
                        onClick = { haptic(false); menu = false; onShow() })
                }
            }
        })
        if (archiveConfirmation && model != null) BrinkAlertDialog(onDismissRequest = { archiveConfirmation = false },
            title = { Text(stringResource(R.string.brink_ui_archive_episode_c9b729)) },
            text = { Text(stringResource(R.string.brink_ui_hide_this_episode_remove_its_offline_copy_and_remo_c9622d)) },
            confirmButton = { TextButton(enabled = selectionEnabled, onClick = { archiveConfirmation = false; feedback(BrinkHaptic.Confirm); model.setArchived(listOf(episode.id), true) }) { Text(stringResource(R.string.brink_ui_archive_66f480)) } },
            dismissButton = { TextButton(onClick = { archiveConfirmation = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
        if (!showPage) EpisodeListeningProgress(ui.active, ui.completed, ui.durationMs, ui.resumePositionMs,
            Modifier.padding(start = 88.dp, end = 24.dp, bottom = 8.dp))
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
    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.gutter, vertical = BrinkSpacing.gutter),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large)) {
        BrinkShapedIcon(icon, BrinkShapes.EmptyState, containerColor = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer, size = 72.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
            Text(title, style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            if (message.isNotBlank()) Text(message, style = MaterialTheme.typography.bodyMedium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action?.invoke()
    }
}

/** Show-page rows bind on every fling; build each locale/zone's formatter once (formatters are immutable). */
private val releaseDateFormats = java.util.concurrent.ConcurrentHashMap<Pair<java.util.Locale, java.time.ZoneId>, java.time.format.DateTimeFormatter>()
internal fun brinkReleaseDateFormat(locale: java.util.Locale): java.time.format.DateTimeFormatter {
    val zone = java.time.ZoneId.systemDefault()
    return releaseDateFormats.getOrPut(locale to zone) {
        java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale).withZone(zone)
    }
}
