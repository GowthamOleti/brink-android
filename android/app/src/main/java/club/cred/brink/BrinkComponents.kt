@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import club.cred.brink.thirdparty.PocketCastsQueueRowAction

import coil3.BitmapImage
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.network.HttpException
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.allowHardware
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
internal fun PrimaryAction(label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true,
    loading: Boolean = false, onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    Button(onClick = { haptic(false); onClick() }, shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 56.dp), enabled = enabled) {
        if (loading) BrinkInlineLoadingIndicator() else Icon(icon, null)
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(label)
    }
}

internal val BrinkPodcastTileCornerRadius = 12.dp

@Composable
internal fun Cover(artwork: Int, modifier: Modifier = Modifier, size: Dp = 64.dp, artworkUrl: String = "",
    elevation: Dp = 0.dp, contentScale: ContentScale = ContentScale.Crop, onClick: (() -> Unit)? = null, label: String = "Open podcast show", cornerRadius: Dp = 8.dp, fallbackArtworkUrl: String = "",
    blendInto: Color? = null, decodeSizePx: Int? = null, imageAlignment: Alignment = Alignment.Center,
    showPlaceholder: Boolean = false, sampleColorsFromImage: Boolean = false, holdPreviousArtwork: Boolean = false) {
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val artworkGeneration = LocalBrinkArtworkGeneration.current
    val sourceKey = remember(artwork, artworkUrl) { BrinkArtworkLoadSignals.key(artwork, artworkUrl) }
    // With [holdPreviousArtwork], the image this Cover last showed stays up while a replacement URL loads.
    // A show page swaps the directory cover for the feed's own once episodes arrive; without this the
    // header blanked to the placeholder and loaded again.
    val previousImage = remember { arrayOfNulls<coil3.memory.MemoryCache.Key>(1) }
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
    key(artwork, artworkUrl, fallbackArtworkUrl, artworkGeneration) {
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
            BrinkConnectivity.networkRestored.first()
            retries = 0; failed = false; retryDelay = null; request++
        }
        Box(modifier.size(size).shadow(elevation, RoundedCornerShape(cornerRadius)).clip(RoundedCornerShape(cornerRadius))
            .background(blendInto ?: if (showPlaceholder) Color(0xFF242424) else MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onClick != null) Modifier.semantics { contentDescription = label }.clickable(role = Role.Button) { feedback(BrinkHaptic.Press); onClick() } else Modifier), contentAlignment = Alignment.Center) {
            if (showPlaceholder && (artworkUrl.isBlank() || failed || loading && size < 128.dp)) {
                Icon(Icons.Default.Podcasts, null, Modifier.size(if (size < 80.dp) 22.dp else 40.dp), tint = Color(0xFFBDBDBD))
            }
            if (artworkUrl.isBlank() || showFallback) {
                val fallbackUrl = fallbackArtworkUrl.takeIf { showFallback && !fallbackFailed && it.isNotBlank() && it != artworkUrl }
                val fallbackData = fallbackUrl ?: artwork
                val fallbackModel = remember(context, fallbackData, decodeSizePx, sampleColorsFromImage) {
                    if (decodeSizePx == null && !sampleColorsFromImage) fallbackData
                    else ImageRequest.Builder(context).data(fallbackData).apply {
                        if (decodeSizePx != null) size(decodeSizePx)
                        if (sampleColorsFromImage) allowHardware(false)
                    }.build()
                }
                AsyncImage(model = fallbackModel, contentDescription = null, alignment = imageAlignment,
                    contentScale = contentScale, transform = transform,
                    modifier = Modifier.matchParentSize(), onState = { imageState ->
                        when (imageState) {
                            is AsyncImagePainter.State.Error -> fallbackFailed = true
                            is AsyncImagePainter.State.Success -> if (fallbackUrl != null || sampleColorsFromImage) {
                                val bitmap = if (sampleColorsFromImage) (imageState.result.image as? BitmapImage)?.bitmap else null
                                BrinkArtworkLoadSignals.loaded(BrinkArtworkLoadSignals.key(artwork, fallbackUrl.orEmpty()),
                                    imageState.result.memoryCacheKey, bitmap, artworkGeneration)
                                if (sampleColorsFromImage && fallbackUrl == null && artworkUrl.isNotBlank()) {
                                    BrinkArtworkLoadSignals.loaded(sourceKey)
                                }
                            }
                            else -> Unit
                        }
                    })
            }
            if (artworkUrl.isNotBlank()) {
                key(request) {
                    val model = remember(context, sourceKey, decodeSizePx, sampleColorsFromImage) {
                        ImageRequest.Builder(context).data(artworkUrl).apply {
                            if (decodeSizePx != null) size(decodeSizePx)
                            if (sampleColorsFromImage) allowHardware(false)
                            (BrinkArtworkLoadSignals.placeholder(sourceKey) ?: previousImage[0]?.takeIf { holdPreviousArtwork })
                                ?.let { placeholderMemoryCacheKey(it) }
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
                                    imageState.result.memoryCacheKey?.let { previousImage[0] = it }
                                    val bitmap = if (sampleColorsFromImage) (imageState.result.image as? BitmapImage)?.bitmap else null
                                    BrinkArtworkLoadSignals.loaded(sourceKey, imageState.result.memoryCacheKey, bitmap, artworkGeneration)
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
        if (action != null) ActionIcon(Icons.AutoMirrored.Filled.ArrowForward, stringResource(R.string.brink_see_all_named, title), onClick = action)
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
            { model.requestPlaylist(episode.id) }, model, selection, null, artworkUrl, openDetails = { openDetails(episode.id) }, showPage = true)
    }
}

@Composable
internal fun EpisodeRow(episode: Episode, state: BrinkState, onPlay: () -> Unit, onShow: () -> Unit, onQueue: () -> Unit, onLike: () -> Unit,
    onPlaylist: (() -> Unit)? = null, model: BrinkViewModel? = null, selection: BrinkEpisodeSelection? = null,
    durationLabel: String? = null, primaryPlayLabel: String? = null, showDivider: Boolean = true,
    openDetails: (() -> Unit)? = null, preferPlayback: Boolean = false, collectionCard: Boolean = false,
    collectionQueueButton: Boolean = false,
    statusLabel: String? = null, showDownloadMenuAction: Boolean = true,
    extraMenu: (@Composable (() -> Unit) -> Unit)? = null) {
    EpisodeRow(episode, BrinkEpisodeRowUi.from(episode, state, model != null), onPlay, onShow, onQueue, onLike,
        onPlaylist, model, selection, durationLabel, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists),
        openDetails = openDetails, preferPlayback = preferPlayback, collectionCard = collectionCard,
        collectionQueueButton = collectionQueueButton,
        primaryPlayLabel = primaryPlayLabel, showDivider = showDivider, statusLabel = statusLabel,
        showDownloadMenuAction = showDownloadMenuAction, extraMenu = extraMenu)
}

@Composable
private fun EpisodeRow(episode: Episode, ui: BrinkEpisodeRowUi, onPlay: () -> Unit, onShow: () -> Unit,
    onQueue: () -> Unit, onLike: () -> Unit, onPlaylist: (() -> Unit)?, model: BrinkViewModel?,
    selection: BrinkEpisodeSelection?, durationLabel: String?, artworkUrl: String, openDetails: (() -> Unit)? = null,
    primaryPlayLabel: String? = null, showDivider: Boolean = true, statusLabel: String? = null,
    showDownloadMenuAction: Boolean = true, extraMenu: (@Composable (() -> Unit) -> Unit)? = null,
    showPage: Boolean = false, preferPlayback: Boolean = false, collectionCard: Boolean = false,
    collectionQueueButton: Boolean = false) {
    var menu by remember { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    val active = ui.active
    val selectionMode = selection?.active == true
    val selected = selectionMode && episode.id in selection!!.ids
    val selectionEnabled = ui.editable
    val feedback = LocalBrinkFeedback.current
    fun selectEpisode() { if (selectionEnabled) { feedback(BrinkHaptic.Selection); selection?.toggle(episode.id) } }
    val primary = when {
        primaryPlayLabel != null -> PocketCastsEpisodeRowAction.Play
        preferPlayback && (ui.primary == PocketCastsEpisodeRowAction.Pause ||
            ui.primary == PocketCastsEpisodeRowAction.RetryPlayback) -> ui.primary
        preferPlayback -> PocketCastsEpisodeRowAction.Play
        else -> ui.primary
    }
    val primaryEnabled = if (primaryPlayLabel != null || preferPlayback) ui.loaded && ui.editable && ui.connected else ui.primaryEnabled
    val queueSwipe = ui.queueSwipe
    val queueSwipeLabel = queueSwipe?.let(BrinkEpisodeRowPolicy::queueLabel)
    // The playing episode can't be archived; the swipe offered it, then reported "0 episodes updated".
    val archiveSwipeLabel = if (episode.showId == "local-files" || active) null else if (ui.archived) "Unarchive" else "Archive"
    // One archive everywhere: "Episode archived" with Undo, as in the Inbox. This path used to confirm first, say
    // "1 episodes updated" and delete the offline copy at once with no way back.
    fun archiveEpisode() {
        if (!selectionEnabled || model == null) return
        feedback(BrinkHaptic.Confirm)
        if (ui.archived) model.setArchived(listOf(episode.id), false) else model.archiveFromInbox(listOf(episode.id))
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
        archiveSwipeLabel?.let { label -> add(BrinkSwipeAction(label, if (label == "Unarchive") Icons.Default.Unarchive else Icons.Default.Archive, run = ::archiveEpisode)) }
        if (episode.link.startsWith("https://") || episode.audio.startsWith("https://")) add(BrinkSwipeAction("Share", Icons.Default.Share) {
            context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, "${episode.title} — ${episode.showTitle}\n${episode.link.ifBlank { episode.audio }}")
            }, "Share episode"))
        })
    }
    val card = collectionCard && !selectionMode
    val footerActions = (card || preferPlayback) && !selectionMode
    val playControl = !selectionMode && when (primary) {
        PocketCastsEpisodeRowAction.Play, PocketCastsEpisodeRowAction.Pause, PocketCastsEpisodeRowAction.RetryPlayback -> true
        else -> false
    }
    val playing = primary == PocketCastsEpisodeRowAction.Pause
    val playTint = if (playControl) rememberEpisodePlayTint(episode.artwork, artworkUrl,
        if (card) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface) else null
    val playText = if (footerActions && playControl) primaryPlayLabel ?: when (primary) {
        PocketCastsEpisodeRowAction.Pause -> stringResource(R.string.brink_ui_pause_858e4b)
        PocketCastsEpisodeRowAction.RetryPlayback -> stringResource(R.string.brink_ui_retry_942087)
        else -> stringResource(R.string.brink_ui_play_436e61)
    } else null
    val actions: @Composable () -> Unit = {
        if (selectionMode) Checkbox(checked = selected, onCheckedChange = { selectEpisode() }, enabled = selectionEnabled)
        else BrinkIconActionGroup(listOfNotNull(
            BrinkIconAction(when (primary) {
                PocketCastsEpisodeRowAction.Play -> Icons.Default.PlayArrow
                PocketCastsEpisodeRowAction.Pause -> Icons.Default.Pause
                PocketCastsEpisodeRowAction.RetryPlayback -> Icons.Default.Refresh
                PocketCastsEpisodeRowAction.MarkUnplayed -> Icons.Default.CheckCircle
                PocketCastsEpisodeRowAction.Download -> Icons.Default.Download
                PocketCastsEpisodeRowAction.CancelDownload -> Icons.Default.Close
            }, primaryPlayLabel ?: "${BrinkEpisodeRowPolicy.label(primary)} ${episode.title}", primaryEnabled) {
                haptic(false)
                when {
                    preferPlayback && primary == PocketCastsEpisodeRowAction.Pause -> model?.togglePlayback()
                    model == null || primaryPlayLabel != null || preferPlayback -> onPlay()
                    else -> model.episodeRowAction(episode, onPlay)
                }
            },
            if (card && collectionQueueButton && queueSwipe != null && queueSwipeLabel != null)
                BrinkIconAction(if (ui.queued) Icons.Default.RemoveCircleOutline else Icons.AutoMirrored.Filled.QueueMusic,
                    queueSwipeLabel, ui.connected && selectionEnabled) { model?.episodeQueueSwipe(episode) }
            else null,
            BrinkIconAction(Icons.Default.MoreVert, "Options for ${episode.title}", selectionEnabled) { haptic(false); menu = true }
        ), primaryColor = playTint, primaryText = playText, primaryPlaying = playing.takeIf { playControl }) {
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                if (extraMenu != null) {
                    extraMenu { menu = false }
                    HorizontalDivider()
                }
                if (selection != null) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_select_episode_1060cc)) }, enabled = selectionEnabled,
                    onClick = { feedback(BrinkHaptic.Selection); menu = false; selection.start(episode.id) })
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_episode_b717b4)) }, enabled = ui.connected && selectionEnabled,
                    onClick = { haptic(false); menu = false; onPlay() })
                // Up Next and archive actions cannot apply to the playing episode; they used to be offered and do nothing.
                if (model != null && !ui.active) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) }, enabled = ui.connected && selectionEnabled,
                    onClick = { haptic(true); menu = false; model.enqueue(episode, true) })
                if (model != null && !ui.active) DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) }, enabled = ui.connected && selectionEnabled,
                    onClick = { haptic(true); menu = false; model.enqueue(episode, false) })
                // Play last already adds to the end of Up Next; a second "Add to Up Next" did the same thing.
                if (!ui.active && (ui.queued || model == null)) DropdownMenuItem(text = { Text(if (ui.queued) "Remove from Up Next" else "Add to Up Next") }, enabled = ui.connected && selectionEnabled,
                    onClick = { haptic(true); menu = false; if (ui.queued && model != null) model.removeQueued(episode.id) else onQueue() })
                DropdownMenuItem(text = { Text(if (ui.liked) "Unlike episode" else "Like episode") }, enabled = selectionEnabled,
                    onClick = { haptic(true); menu = false; onLike() })
                if (model != null) {
                    if (episode.showId != "local-files" && !ui.active) DropdownMenuItem(text = { Text(if (ui.archived) "Unarchive episode" else "Archive episode") }, enabled = selectionEnabled, onClick = {
                        menu = false
                        archiveEpisode()
                    })
                    val download = ui.downloadStatus
                    // Playback keeps the copies of the playing and waiting episodes; offering Remove there only
                    // led to a refusal. The playing one hides it, a waiting one says why it can't.
                    val keptForPlayback = download == DownloadManager.STATUS_SUCCESSFUL && (ui.active || ui.queued)
                    if (showDownloadMenuAction && episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode) &&
                        !(keptForPlayback && ui.active)) DropdownMenuItem(text = {
                        val label = stringResource(when (download) {
                            DownloadManager.STATUS_SUCCESSFUL -> R.string.brink_download_remove
                            DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> R.string.brink_download_cancel
                            DownloadManager.STATUS_FAILED -> R.string.brink_download_retry
                            else -> R.string.brink_car_download_episode
                        })
                        if (keptForPlayback) Column { Text(label); Text(stringResource(R.string.brink_download_kept_for_up_next), style = MaterialTheme.typography.labelSmall) }
                        else Text(label)
                    }, enabled = selectionEnabled && !keptForPlayback, onClick = {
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
    }
    BrinkEpisodeSwipe(enabled = model != null && !selectionMode && ui.loaded && selectionEnabled && ui.connected,
        episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(), leading = leadingTray, trailing = trailingTray,
        containerColor = if (card) MaterialTheme.colorScheme.surfaceContainerLow else MaterialTheme.colorScheme.surface) {
        Column {
            PocketEpisodeRow(
                title = episode.title, header = episode.showTitle,
                status = statusLabel ?: when {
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
                completed = ui.completed, enabled = selectionEnabled && (selectionMode || openDetails != null || ui.connected),
                selected = selected,
                statusLines = if (showPage) 3 else if (statusLabel != null) 2 else 1,
                showDivider = showDivider && !footerActions,
                onLongClick = selection?.let { { if (selectionEnabled) { feedback(BrinkHaptic.Selection); it.start(episode.id) } } },
                onClick = { if (selectionMode) selectEpisode() else { haptic(false); (openDetails ?: onPlay)() } },
                artwork = {
                    val decodeSize = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.roundToPx().coerceIn(1, 224) }
                    // Show-page rows follow the show's cover, which swaps once the feed loads: keep the old one up meanwhile.
                    Cover(episode.artwork, size = 56.dp, artworkUrl = artworkUrl, decodeSizePx = decodeSize,
                        showPlaceholder = showPage, holdPreviousArtwork = showPage, sampleColorsFromImage = playControl,
                        onClick = if (selectionMode) ::selectEpisode else onShow.takeUnless { showPage },
                        label = if (selectionMode) "Select ${episode.title}" else "Open ${episode.showTitle}") },
                footer = if (showPage) ({
                    BrinkShowListeningProgress(ui, Modifier.padding(start = BrinkSpacing.large, end = BrinkSpacing.large,
                        bottom = BrinkSpacing.large))
                }) else null,
                trailing = { if (!footerActions) actions() })
            if (!showPage) EpisodeListeningProgress(ui.active, ui.completed, ui.durationMs, ui.resumePositionMs,
                Modifier.padding(start = if (card) 16.dp else 88.dp, end = 24.dp, bottom = 8.dp))
            if (footerActions) {
                Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp)) { actions() }
                if (showDivider) HorizontalDivider(Modifier.padding(start = 16.dp, end = 16.dp))
            }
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
                    TextButton(onClick = { haptic(false); onPlay(episode) }, enabled = state.connected, contentPadding = PaddingValues(0.dp)) { Icon(Icons.Default.PlayCircleOutline, null); Spacer(Modifier.width(6.dp)); Text(stringResource(R.string.brink_label_min, episode.durationSeconds / 60)) }
                }
            }
        }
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
