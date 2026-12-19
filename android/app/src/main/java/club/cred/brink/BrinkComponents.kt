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
import club.cred.brink.thirdparty.PocketCastsEpisodeRowAction
import club.cred.brink.thirdparty.PocketEpisodeRow
import androidx.compose.foundation.shape.RoundedCornerShape
import android.app.DownloadManager
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

@Composable
internal fun BrinkLoadingIndicator(modifier: Modifier = Modifier) {
    if (rememberBrinkDeviceProfile().calmMotion) {
        CircularProgressIndicator(modifier.size(32.dp), strokeWidth = 3.dp)
    } else LoadingIndicator(modifier)
}

/** A wait inside a row, button or list slot: the expressive indicator, or a thin spinner on low-RAM devices. */
@Composable
internal fun BrinkInlineLoadingIndicator(modifier: Modifier = Modifier, size: Dp = 24.dp) {
    if (rememberBrinkDeviceProfile().calmMotion) CircularProgressIndicator(modifier.size(size), strokeWidth = 2.dp)
    else LoadingIndicator(modifier.size(size))
}

/** Task progress: the expressive wavy track, or a flat one on low-RAM devices. A null [progress] is indeterminate. */
@Composable
internal fun BrinkLinearProgress(modifier: Modifier = Modifier, progress: (() -> Float)? = null) {
    val wavy = rememberBrinkDeviceProfile().decorativeEffects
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
    loading: Boolean = false, colors: ButtonColors = ButtonDefaults.buttonColors(), onClick: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    Button(onClick = { haptic(false); onClick() }, shapes = ButtonDefaults.shapes(),
        modifier = modifier.heightIn(min = 56.dp), enabled = enabled, colors = colors) {
        if (loading) BrinkInlineLoadingIndicator() else Icon(icon, null)
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(label)
    }
}

internal val BrinkPodcastTileCornerRadius = 12.dp

@Composable
internal fun Cover(artwork: Int, modifier: Modifier = Modifier, size: Dp = 64.dp, artworkUrl: String = "",
    elevation: Dp = 0.dp, contentScale: ContentScale = ContentScale.Crop, onClick: (() -> Unit)? = null, label: String = stringResource(R.string.brink_ui_open_podcast_show_de0ada), cornerRadius: Dp = 8.dp, fallbackArtworkUrl: String = "",
    blendInto: Color? = null, decodeSizePx: Int? = null, imageAlignment: Alignment = Alignment.Center,
    showPlaceholder: Boolean = false, sampleColorsFromImage: Boolean = false, holdPreviousArtwork: Boolean = false,
    cachedPreviewUrl: String = "", onSampledCover: ((android.graphics.Bitmap?) -> Unit)? = null) {
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val density = androidx.compose.ui.platform.LocalDensity.current
    val effectiveDecodeSizePx = decodeSizePx ?: if (modifier === Modifier) with(density) { size.roundToPx().coerceAtLeast(1) } else null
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
            .background(blendInto ?: if (showPlaceholder) MaterialTheme.colorScheme.surfaceContainerHighest else MaterialTheme.colorScheme.surfaceContainerHigh)
            .then(if (onClick != null) Modifier.semantics { contentDescription = label }.clickable(role = Role.Button) { feedback(BrinkHaptic.Press); onClick() } else Modifier), contentAlignment = Alignment.Center) {
            if (showPlaceholder && (artworkUrl.isBlank() || failed || loading && size < 128.dp)) {
                Icon(BrinkSymbols.Podcasts, null, Modifier.size(if (size < 80.dp) 22.dp else 40.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (artworkUrl.isBlank() || showFallback) {
                val fallbackUrl = fallbackArtworkUrl.takeIf { showFallback && !fallbackFailed && it.isNotBlank() && it != artworkUrl }
                val fallbackData = fallbackUrl ?: artwork
                val fallbackModel = remember(context, fallbackData, effectiveDecodeSizePx, sampleColorsFromImage) {
                    if (effectiveDecodeSizePx == null && !sampleColorsFromImage) fallbackData
                    else ImageRequest.Builder(context).data(fallbackData).apply {
                        if (effectiveDecodeSizePx != null) size(effectiveDecodeSizePx)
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
                                onSampledCover?.invoke(if (fallbackUrl != null) bitmap else null)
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
            // Give memory hits the first frame. A slow header can use the smaller Library
            // copy, and episode rows can use the show cover without another network request.
            if (cachedPreviewUrl.isNotBlank() && (loading || failed) && !(showFallback && fallbackArtworkUrl.isNotBlank())) {
                var preview by remember(cachedPreviewUrl) { mutableStateOf(false) }
                LaunchedEffect(cachedPreviewUrl) { delay(32L); preview = true }
                if (preview) {
                    val previewModel = remember(context, cachedPreviewUrl, effectiveDecodeSizePx) {
                        ImageRequest.Builder(context).data(cachedPreviewUrl)
                            .size(minOf(effectiveDecodeSizePx ?: BrinkArtworkSizing.LIBRARY_BUCKET, BrinkArtworkSizing.LIBRARY_BUCKET))
                            .networkCachePolicy(CachePolicy.DISABLED).diskCachePolicy(CachePolicy.READ_ONLY)
                            .memoryCachePolicy(CachePolicy.READ_ONLY).build()
                    }
                    AsyncImage(model = previewModel, contentDescription = null, alignment = imageAlignment,
                        contentScale = contentScale, modifier = Modifier.matchParentSize())
                }
            }
            if (artworkUrl.isNotBlank()) {
                key(request) {
                    val model = remember(context, sourceKey, effectiveDecodeSizePx, sampleColorsFromImage) {
                        ImageRequest.Builder(context).data(artworkUrl).apply {
                            if (effectiveDecodeSizePx != null) size(effectiveDecodeSizePx)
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
                                    val loadedBitmap = (imageState.result.image as? BitmapImage)?.bitmap
                                    onSampledCover?.invoke(loadedBitmap)
                                    val bitmap = loadedBitmap.takeIf { sampleColorsFromImage }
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
                        modifier = Modifier.align(Alignment.BottomEnd).padding(BrinkSpacing.space100), shapes = IconButtonDefaults.shapes()) {
                        Icon(BrinkSymbols.Refresh, stringResource(R.string.brink_design_retry_artwork))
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

/** The height a [SectionHeading]'s action button takes: an icon button's minimum touch target. */
internal val BrinkSectionActionHeight = 48.dp

/** [minHeight] keeps the heading as tall with or without its action, for sections whose action arrives later. */
@Composable
internal fun SectionHeading(title: String, subtitle: String? = null, action: (() -> Unit)? = null,
    topSpacing: Dp = BrinkSpacing.space200, horizontal: Dp = BrinkSpacing.space200, minHeight: Dp = 0.dp) {
    Row(Modifier.fillMaxWidth().padding(start = horizontal, end = horizontal, top = topSpacing, bottom = BrinkSpacing.space100)
        .heightIn(min = minHeight),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
            Text(title, Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLargeEmphasized)
            if (!subtitle.isNullOrBlank()) Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (action != null) ActionIcon(BrinkSymbols.ArrowForward, stringResource(R.string.brink_ui_see_all_93d021, title), onClick = action)
    }
}

internal fun brinkShowRowArtwork(show: String, episode: String, preferEpisode: Boolean): String =
    if (preferEpisode) episode.ifBlank { show } else show.ifBlank { episode }

@Composable
internal fun BrinkShowEpisodeItem(episode: Episode, state: State<BrinkState>, model: BrinkViewModel,
    selection: BrinkEpisodeSelection, showArtworkUrl: String, episodeArtwork: Boolean, openDetails: (String) -> Unit, play: (Episode) -> Unit) {
    val presentation by remember(episode, state) {
        derivedStateOf(structuralEqualityPolicy()) { BrinkEpisodeRowUi.from(episode, state.value, true) }
    }
    val artworkUrl = brinkShowRowArtwork(showArtworkUrl, episode.artworkUrl, episodeArtwork)
    EpisodeRow(episode, presentation, { play(episode) }, {}, { model.enqueue(episode) }, { model.like(episode.id) },
        { model.requestPlaylist(episode.id) }, model, selection, null, artworkUrl, openDetails = { openDetails(episode.id) },
        showPage = true, showFallbackUrl = showArtworkUrl.takeUnless { it == artworkUrl }.orEmpty())
}

@Composable
internal fun EpisodeRow(episode: Episode, state: BrinkState, onPlay: () -> Unit, onShow: () -> Unit, onQueue: () -> Unit, onLike: () -> Unit,
    modifier: Modifier = Modifier, horizontalPadding: Dp = BrinkSpacing.space200,
    onPlaylist: (() -> Unit)? = null, model: BrinkViewModel? = null, selection: BrinkEpisodeSelection? = null,
    durationLabel: String? = null, primaryPlayLabel: String? = null,
    openDetails: (() -> Unit)? = null, preferPlayback: Boolean = false,
    showPlayedLabel: Boolean = true,
    statusLabel: String? = null, showDownloadMenuAction: Boolean = true,
    extraFooter: @Composable () -> Unit = {},
    extraMenu: (@Composable (() -> Unit) -> Unit)? = null,
    tapSurface: BrinkEpisodeTapSurface = BrinkEpisodeTapSurface.Other, compactRow: Boolean = false) {
    EpisodeRow(episode, BrinkEpisodeRowUi.from(episode, state, model != null), onPlay, onShow, onQueue, onLike,
        onPlaylist, model, selection, durationLabel, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists),
        openDetails = openDetails, preferPlayback = preferPlayback, modifier = modifier, horizontalPadding = horizontalPadding,
        primaryPlayLabel = primaryPlayLabel, statusLabel = statusLabel, showPlayedLabel = showPlayedLabel,
        showDownloadMenuAction = showDownloadMenuAction, extraFooter = extraFooter, extraMenu = extraMenu,
        tapSurface = tapSurface, compactRow = compactRow)
}

@Composable
private fun EpisodeRow(episode: Episode, ui: BrinkEpisodeRowUi, onPlay: () -> Unit, onShow: () -> Unit,
    onQueue: () -> Unit, onLike: () -> Unit, onPlaylist: (() -> Unit)?, model: BrinkViewModel?,
    selection: BrinkEpisodeSelection?, durationLabel: String?, artworkUrl: String,
    modifier: Modifier = Modifier, horizontalPadding: Dp = BrinkSpacing.space200, openDetails: (() -> Unit)? = null,
    primaryPlayLabel: String? = null, statusLabel: String? = null,
    showPlayedLabel: Boolean = true,
    showDownloadMenuAction: Boolean = true, extraMenu: (@Composable (() -> Unit) -> Unit)? = null,
    showPage: Boolean = false, showFallbackUrl: String = "", preferPlayback: Boolean = false,
    extraFooter: @Composable () -> Unit = {}, tapSurface: BrinkEpisodeTapSurface = BrinkEpisodeTapSurface.Other, compactRow: Boolean = false) {
    val compact = showPage || compactRow
    // Settings › General › Tap an episode title. Details keeps the existing open-details behaviour.
    val titleTap = rememberBrinkEpisodeTap(episode, tapSurface, ui.downloadStatus, model, onPlay)
    var menu by remember { mutableStateOf(false) }
    var rangeMenu by remember { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    val active = ui.active
    val selectionMode = selection?.active == true
    val selected = selectionMode && episode.id in selection!!.ids
    val selectionEnabled = ui.editable
    val draggable = model != null && !selectionMode && selectionEnabled && !ui.archived && canDragToQueue(episode)
    val origin = rememberEpisodeOrigin()
    val activate: () -> Unit = titleTap ?: openDetails?.let { details -> { origin.open(details) } } ?: onPlay
    val rowModifier = modifier.padding(horizontal = horizontalPadding, vertical = BrinkSpacing.space50).then(origin.modifier)
        .then(if (!draggable) Modifier else Modifier.dragToQueue(episode, selection?.let { owner -> { owner.start(episode.id) } }))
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
    val duration = durationLabel ?: ui.durationMs.takeIf { it > 0 }?.let(::brinkDuration) ?: stringResource(R.string.brink_ui_duration_unavailable_507978)
    val releaseMetadata = if (compact) {
        val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
        remember(episode.date, episode.publishedAt, duration, locale, episode.seasonNumber, episode.episodeNumber) {
            val date = episode.publishedAt.takeIf { it > 0 }?.let { published ->
                brinkReleaseDateFormat(locale).format(java.time.Instant.ofEpochMilli(published))
            } ?: episode.date.takeIf { it.isNotBlank() }
            val timing = if (date == null) duration else if (ui.durationMs <= 0) date else "$duration · $date"
            // iPhone show pages lead with the feed's numbering: "S2 E14 · 42 min · 3 Dec".
            brinkSeasonEpisodeLabel(episode.seasonNumber, episode.episodeNumber)?.let { "$it · $timing" } ?: timing
        }
    } else duration
    // Like iOS FeedPublishTime: YouTube-hosted episodes say where they come from. A companion video does not count.
    val fromYouTube = if (BrinkYouTubeFeedUrl.isWatch(episode)) stringResource(R.string.brink_p12_from_youtube) else null
    val sourcedMetadata = if (fromYouTube == null) releaseMetadata else "$releaseMetadata · $fromYouTube"
    val rowResources = androidx.compose.ui.platform.LocalResources.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val shareEpisodeTitle = stringResource(R.string.brink_ui_share_episode_5a0321)
    val leadingTray = remember(episode, model, queueSwipe, queueSwipeLabel) {
        buildList {
            if (queueSwipe != null && queueSwipeLabel != null) {
                val icon = when (queueSwipe) {
                    PocketCastsQueueRowAction.Remove -> BrinkSymbols.RemoveCircleOutline
                    PocketCastsQueueRowAction.Next -> BrinkSymbols.PlaylistPlay
                    PocketCastsQueueRowAction.Last -> BrinkSymbols.PlaylistAdd
                }
                add(BrinkSwipeAction(queueSwipeLabel, icon) { model?.episodeQueueSwipe(episode) })
            }
            when (queueSwipe) {
                PocketCastsQueueRowAction.Next -> add(BrinkSwipeAction("Play last", BrinkSymbols.PlaylistAdd) { model?.enqueue(episode, next = false) })
                PocketCastsQueueRowAction.Last -> add(BrinkSwipeAction("Play next", BrinkSymbols.PlaylistPlay) { model?.enqueue(episode, next = true) })
                else -> Unit
            }
        }
    }
    // iPhone order: the list's own action (Archive) and Mark played, whichever Settings › Up Next puts at the edge, then
    // Download innermost while nothing is on disk. Share stays as the Android extra only while the tray has room; the
    // row menu always has it.
    val trailingTray = remember(episode, model, active, ui.completed, ui.archived, ui.edgeMarksPlayed,
        selectionEnabled, downloadStatus, showDownloadMenuAction, archiveSwipeLabel, shareEpisodeTitle, context) {
        val mark = if (model != null && !active) BrinkSwipeAction(if (ui.completed) "Mark unplayed" else "Mark played",
            if (ui.completed) BrinkSymbols.RemoveDone else BrinkSymbols.DoneAll) { model.markCompleted(episode.id) } else null
        val archive = archiveSwipeLabel?.let { label -> BrinkSwipeAction(label, if (label == "Unarchive") BrinkSymbols.Unarchive else BrinkSymbols.Archive, run = ::archiveEpisode) }
        val download = if (model != null && downloadStatus == null && showDownloadMenuAction && episode.audio.startsWith("https://") &&
            BrinkPublisherVideo.canDownload(episode)) BrinkSwipeAction("Download", BrinkSymbols.Download, allowFullSwipe = false) { model.download(episode) } else null
        val share = if (episode.link.startsWith("https://") || episode.audio.startsWith("https://")) BrinkSwipeAction("Share", BrinkSymbols.Share) {
            if (model != null) model.shareEpisode(episode, null)
            else context.startActivity(android.content.Intent.createChooser(android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(android.content.Intent.EXTRA_TEXT, BrinkShareLinks.shareText(context, episode))
            }, shareEpisodeTitle))
        } else null
        (if (ui.edgeMarksPlayed) listOfNotNull(mark, archive) else listOfNotNull(archive, mark))
            .plus(listOfNotNull(download, share)).take(TRAILING_SWIPE_ACTIONS)
    }
    // Show pages keep the compact row and don't sample a pastel per row; the feed cards elsewhere do.
    val colors = if (compact) MaterialTheme.colorScheme else {
        rememberEpisodeCardColors(episode.artwork, artworkUrl)
    }
    val height = 56.dp
    val playToggle = primary == PocketCastsEpisodeRowAction.Play || primary == PocketCastsEpisodeRowAction.Pause
    val primaryLabel = primaryPlayLabel ?: brinkUiLabel(BrinkEpisodeRowPolicy.label(primary))
    val onPrimary: () -> Unit = {
        when {
            preferPlayback && primary == PocketCastsEpisodeRowAction.Pause -> model?.togglePlayback()
            model == null || primaryPlayLabel != null || preferPlayback -> onPlay()
            else -> model.episodeRowAction(episode, onPlay)
        }
    }
    val rerun = possibleRerun(episode, ui, model)
    val baseStatus = statusLabel ?: when {
        ui.archived -> stringResource(R.string.brink_ui_archived_eddc81) + " · $sourcedMetadata"
        active && ui.playing -> stringResource(R.string.brink_ui_playing_298c39) + " · $sourcedMetadata"
        downloadStatus == DownloadManager.STATUS_RUNNING -> stringResource(R.string.brink_ui_downloading_9b4592) + " · $sourcedMetadata"
        downloadStatus == DownloadManager.STATUS_PENDING -> stringResource(R.string.brink_ui_waiting_to_download_8bcf1d) + " · $sourcedMetadata"
        downloadStatus == DownloadManager.STATUS_PAUSED -> stringResource(R.string.brink_ui_download_paused_6860f2) + " · $sourcedMetadata"
        downloadStatus == DownloadManager.STATUS_FAILED -> stringResource(R.string.brink_ui_download_failed_01125e) + " · $sourcedMetadata"
        downloadStatus == DownloadManager.STATUS_SUCCESSFUL -> stringResource(R.string.brink_collection_ready_offline) + " · $sourcedMetadata"
        ui.queued -> stringResource(R.string.brink_ui_up_next_f9730e) + " · $sourcedMetadata"
        else -> sourcedMetadata
    }
    val status = if (rerun) stringResource(R.string.brink_possible_rerun) + " · " + baseStatus else baseStatus
    val menuContent: @Composable () -> Unit = {
        val download = ui.downloadStatus
        // Playback keeps the copies of the playing and waiting episodes; offering Remove there only
        // led to a refusal. The playing one hides it, a waiting one says why it can't.
        val keptForPlayback = download == DownloadManager.STATUS_SUCCESSFUL && (ui.active || ui.queued)
        val downloadLabel = stringResource(when (download) {
            DownloadManager.STATUS_SUCCESSFUL -> R.string.brink_ui_remove_download_147742
            DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> R.string.brink_ui_cancel_download_67bb11
            DownloadManager.STATUS_FAILED -> R.string.brink_ui_retry_download_255673
            else -> R.string.brink_car_download_episode
        })
        val keptLabel = stringResource(R.string.brink_ui_kept_while_it_s_in_up_next_4d0b96)
        // Three groups: listening now or later, this episode's state, and going elsewhere.
        val listen = buildList {
            if (selection != null) add(BrinkMenuEntry(stringResource(R.string.brink_ui_select_episode_1060cc), selectionEnabled, icon = BrinkSymbols.Checklist) {
                feedback(BrinkHaptic.Selection); menu = false; selection.start(episode.id) })
            add(BrinkMenuEntry(stringResource(R.string.brink_ui_play_episode_b717b4), ui.connected && selectionEnabled, icon = BrinkSymbols.PlayArrow) {
                haptic(false); menu = false; onPlay() })
            // Up Next and archive actions cannot apply to the playing episode; they used to be offered and do nothing.
            if (model != null && !ui.active) {
                // iPhone: a waiting episode moves within Up Next instead, and the move that would do nothing is hidden.
                val queue = if (ui.queued && menu) model.state.collectAsStateWithLifecycle().value.queue else emptyList()
                val position = queue.indexOf(episode.id)
                if (position >= 0) {
                    if (position > 0) add(BrinkMenuEntry(stringResource(R.string.brink_label_move_to_top), selectionEnabled, icon = BrinkSymbols.VerticalAlignTop) {
                        haptic(true); menu = false; model.moveQueuedTo(episode.id, 0) })
                    if (position < queue.lastIndex) add(BrinkMenuEntry(stringResource(R.string.brink_label_move_to_bottom), selectionEnabled, icon = BrinkSymbols.VerticalAlignBottom) {
                        haptic(true); menu = false; model.moveQueuedTo(episode.id, queue.lastIndex) })
                } else {
                    add(BrinkMenuEntry(stringResource(R.string.brink_ui_play_next_994ffa), ui.connected && selectionEnabled, icon = BrinkSymbols.PlaylistPlay) {
                        haptic(true); menu = false; model.enqueue(episode, true) })
                    add(BrinkMenuEntry(stringResource(R.string.brink_ui_play_last_2b8d5b), ui.connected && selectionEnabled, icon = BrinkSymbols.PlaylistAdd) {
                        haptic(true); menu = false; model.enqueue(episode, false) })
                }
            }
            // Play last already adds to the end of Up Next; a second "Add to Up Next" did the same thing.
            if (!ui.active && (ui.queued || model == null)) add(BrinkMenuEntry(stringResource(if (ui.queued)
                R.string.brink_ui_remove_from_up_next_357fcf else R.string.brink_ui_add_to_queue_34b25c), ui.connected && selectionEnabled, icon = if (ui.queued) BrinkSymbols.RemoveCircleOutline else BrinkSymbols.PlaylistAdd) {
                haptic(true); menu = false; if (ui.queued && model != null) model.removeQueued(episode.id) else onQueue() })
        }
        val status = buildList {
            add(BrinkMenuEntry(stringResource(if (ui.liked) R.string.brink_ui_unlike_episode_562aaf else R.string.brink_ui_like_episode_fb634f),
                selectionEnabled, icon = if (ui.liked) BrinkSymbols.Favorite else BrinkSymbols.FavoriteBorder) { haptic(true); menu = false; onLike() })
            if (model != null) {
                if (episode.showId != "local-files" && !ui.active) add(BrinkMenuEntry(stringResource(if (ui.archived)
                    R.string.brink_ui_unarchive_episode_82ff2b else R.string.brink_ui_archive_episode_73f3d8), selectionEnabled, icon = if (ui.archived) BrinkSymbols.Unarchive else BrinkSymbols.Archive) {
                    menu = false
                    archiveEpisode()
                })
                if (showDownloadMenuAction && episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode) &&
                    !(keptForPlayback && ui.active)) add(BrinkMenuEntry(downloadLabel, selectionEnabled && !keptForPlayback,
                    content = if (keptForPlayback) ({ Column { Text(downloadLabel); Text(keptLabel, style = MaterialTheme.typography.labelSmall) } }) else null,
                    icon = when (download) {
                        DownloadManager.STATUS_SUCCESSFUL -> BrinkSymbols.Check
                        DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING, DownloadManager.STATUS_PAUSED -> BrinkSymbols.Close
                        else -> BrinkSymbols.Download
                    }) {
                    haptic(true); menu = false
                    if (download == null || download == DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
                })
                if (rerun) add(BrinkMenuEntry(stringResource(R.string.brink_not_rerun), selectionEnabled, icon = BrinkSymbols.Close) {
                    menu = false
                    model.reruns.dismiss(episode.id)
                })
                add(BrinkMenuEntry(stringResource(if (ui.completed) R.string.brink_ui_mark_unplayed_03a2dc else R.string.brink_ui_mark_played_ec3643),
                    selectionEnabled, icon = if (ui.completed) BrinkSymbols.RemoveDone else BrinkSymbols.DoneAll) { haptic(true); menu = false; model.markCompleted(episode.id) })
            }
        }
        val elsewhere = buildList {
            // Built only while the menu is open, so the membership scan never runs per row.
            val inPlaylist = remember(model, episode.id) { model?.state?.value?.playlists?.any { episode.id in it.episodeIds } == true }
            if (onPlaylist != null) add(BrinkMenuEntry(stringResource(if (inPlaylist) R.string.brink_p12_manage_playlists
                else R.string.brink_ui_add_to_playlist_5d0200), selectionEnabled, icon = if (inPlaylist) BrinkSymbols.PlaylistAddCheck else BrinkSymbols.PlaylistAdd) {
                haptic(false); menu = false; onPlaylist() })
            if (openDetails != null && !selectionMode) add(BrinkMenuEntry(stringResource(R.string.brink_ui_episode_info_fe6624), icon = BrinkSymbols.Info) {
                haptic(false); menu = false; origin.open(openDetails) })
            if (model != null && (episode.link.startsWith("https://") || episode.audio.startsWith("https://")))
                add(BrinkMenuEntry(stringResource(R.string.brink_ui_share_episode_5a0321), icon = BrinkSymbols.Share) { haptic(false); menu = false; model.shareEpisode(episode, null) })
            if (!showPage) add(BrinkMenuEntry(stringResource(R.string.brink_ui_go_to_show_7a36ae), icon = BrinkSymbols.Podcasts) { haptic(false); menu = false; onShow() })
        }
        BrinkEpisodeMenuTheme(episode.artwork, artworkUrl) {
            BrinkGroupedMenu(menu, { menu = false }, listOf(listen, status, elsewhere),
                header = extraMenu?.let { extra -> { extra { menu = false } } })
        }
    }
    val showPrimaryLabel = primaryPlayLabel ?: stringResource(when (primary) {
        PocketCastsEpisodeRowAction.Play -> R.string.brink_ui_play_9507b9
        PocketCastsEpisodeRowAction.Pause -> R.string.brink_ui_pause_48f9cd
        PocketCastsEpisodeRowAction.RetryPlayback -> R.string.brink_ui_retry_playback_dfd701
        PocketCastsEpisodeRowAction.MarkUnplayed -> R.string.brink_ui_mark_unplayed_471737
        PocketCastsEpisodeRowAction.Download -> R.string.brink_ui_download_77eb17
        PocketCastsEpisodeRowAction.CancelDownload -> R.string.brink_ui_cancel_download_929897
    }, episode.title)
    val primaryIcon = when (primary) {
        PocketCastsEpisodeRowAction.Play -> BrinkSymbols.PlayArrow
        PocketCastsEpisodeRowAction.Pause -> BrinkSymbols.Pause
        PocketCastsEpisodeRowAction.RetryPlayback -> BrinkSymbols.Refresh
        PocketCastsEpisodeRowAction.MarkUnplayed -> BrinkSymbols.CheckCircle
        PocketCastsEpisodeRowAction.Download -> BrinkSymbols.Download
        PocketCastsEpisodeRowAction.CancelDownload -> BrinkSymbols.Close
    }
    val compactAction: @Composable () -> Unit = {
        val tint = rememberEpisodePlayTint(episode.artwork, artworkUrl, MaterialTheme.colorScheme.surface)
        Box {
            BrinkCompactEpisodeAction(episode, primary == PocketCastsEpisodeRowAction.Pause, primaryEnabled,
                tint, onClick = { haptic(false); onPrimary() },
                onOptions = if (selectionEnabled) ({ haptic(true); menu = true }) else null,
                icon = primaryIcon, label = showPrimaryLabel)
            if (menu) menuContent()
        }
    }
    if (compact) {
        // The compact show-page row: cover, title, a three-line status and one trailing playback control, with the
        // listening progress underneath. A long episode list stays scannable, unlike the taller feed cards.
        val playControl = !selectionMode && when (primary) {
            PocketCastsEpisodeRowAction.Play, PocketCastsEpisodeRowAction.Pause, PocketCastsEpisodeRowAction.RetryPlayback -> true
            else -> false
        }
        val shape = RoundedCornerShape(28.dp)
        val swipeEnabled = model != null && !selectionMode && ui.loaded && selectionEnabled && ui.connected
        val rowEnabled = selectionEnabled && (selectionMode || openDetails != null || ui.connected)
        val optionsLabel = stringResource(R.string.brink_ui_options_for_b3ccb2, episode.title)
        val rowLabel = brinkShowEpisodeRowLabel(episode.title, status, ui, downloadStatus == DownloadManager.STATUS_SUCCESSFUL)
            .let { label -> if (showPage || episode.showTitle.isBlank()) label else "${episode.showTitle}, $label" }
        val selectLabel = stringResource(R.string.brink_ui_select_episode_1060cc)
        // One accessibility node per row. A row used to expose about ten (title, status, flag icons, cover, play, more,
        // progress, swipe actions), and an accessibility service or the system's content capture walked every one of
        // them on each scrolled frame: about a quarter of the main thread while flinging a long show. Everything the
        // children offered is here as the row's label, click, long click and custom actions.
        val rowSemantics = Modifier.clearAndSetSemantics {
            contentDescription = rowLabel
            role = if (selectionMode) Role.Checkbox else Role.Button
            if (selectionMode) toggleableState = ToggleableState(selected)
            if (!rowEnabled) disabled()
            onClick { if (!rowEnabled) false else { if (selectionMode) selectEpisode() else { haptic(false); activate() }; true } }
            selection?.takeIf { selectionEnabled && !selectionMode }?.let { owner ->
                onLongClick(selectLabel) { feedback(BrinkHaptic.Selection); owner.start(episode.id); true }
            }
            if (selectionMode && selection != null && selectionEnabled && episode.id in selection.order) customActions = listOf(true, false).map { above ->
                val all = selection.rangeSelected(episode.id, above)
                CustomAccessibilityAction(brinkSelectionRangeLabel(rowResources, above, all)) {
                    feedback(BrinkHaptic.Selection); selection.selectRange(episode.id, above, !all); true
                }
            }
            if (!selectionMode) customActions = buildList {
                if (primaryEnabled) add(CustomAccessibilityAction(showPrimaryLabel) { haptic(false); onPrimary(); true })
                if (selectionEnabled) add(CustomAccessibilityAction(optionsLabel) { haptic(false); menu = true; true })
                if (swipeEnabled) (leadingTray + trailingTray).forEach { action ->
                    add(CustomAccessibilityAction(brinkUiLabel(context, action.label)) { feedback(BrinkHaptic.Confirm); action.run(); true })
                }
            }
        }
        Surface(rowModifier.fillMaxWidth().then(rowSemantics).brinkContextClick(!selectionMode && selectionEnabled) { haptic(false); menu = true },
            shape = shape, color = Color.Transparent) {
            BrinkEpisodeSwipe(enabled = swipeEnabled,
                episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(), leading = leadingTray, trailing = trailingTray,
                shape = shape, containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                // The row's own node already offers the swipe actions; a second, cleared copy only cost work.
                announceActions = false) {
                PocketEpisodeRow(
                    // Every row on a show page is that show's: its name above each title only repeated the page heading.
                    title = episode.title, header = if (showPage) "" else episode.showTitle, status = status,
                    active = active, inQueue = ui.queued, downloaded = downloadStatus == DownloadManager.STATUS_SUCCESSFUL,
                    completed = ui.completed, enabled = rowEnabled,
                    selected = selected, statusLines = if (showPage) 3 else 1, showDivider = false,
                    onLongClick = selection?.takeUnless { draggable }?.let { owner -> {
                        if (selectionEnabled) {
                            feedback(BrinkHaptic.Selection)
                            // While selecting, a long press offers iPhone's Select All Above / Below for this row.
                            if (selectionMode && episode.id in owner.order) rangeMenu = true else owner.start(episode.id)
                        }
                    } },
                    onClick = { if (selectionMode) selectEpisode() else { haptic(false); activate() } },
                    artwork = {
                        val decodeSize = with(androidx.compose.ui.platform.LocalDensity.current) { 56.dp.roundToPx().coerceIn(1, 224) }
                        // Show-page rows follow the show's cover, which swaps once the feed loads: keep the old one up meanwhile.
                        Cover(episode.artwork, size = 56.dp, artworkUrl = artworkUrl, decodeSizePx = decodeSize,
                            fallbackArtworkUrl = showFallbackUrl, cachedPreviewUrl = showFallbackUrl,
                            showPlaceholder = true, holdPreviousArtwork = showPage, sampleColorsFromImage = playControl,
                            onClick = if (selectionMode) ::selectEpisode else null,
                            label = if (selectionMode) stringResource(R.string.brink_ui_select_0fc8ec, episode.title)
                                else stringResource(R.string.brink_ui_open_416b51, episode.showTitle))
                    },
                    footer = {
                        BrinkShowListeningProgress(ui, Modifier.padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                            bottom = BrinkSpacing.space200))
                    },
                    trailing = {
                        if (selectionMode) Checkbox(checked = selected, onCheckedChange = { selectEpisode() }, enabled = selectionEnabled)
                        else compactAction()
                    })
            }
            if (selection != null && rangeMenu && selectionMode) BrinkMoreMenu(true, { rangeMenu = false }) {
                listOf(true, false).forEach { above ->
                    val all = selection.rangeSelected(episode.id, above)
                    BrinkMoreItem(text = { Text(brinkSelectionRangeLabel(rowResources, above, all)) }, onClick = {
                        feedback(BrinkHaptic.Selection); rangeMenu = false; selection.selectRange(episode.id, above, !all)
                    })
                }
            }
        }
        return
    }
    val selectLabel = stringResource(R.string.brink_ui_select_episode_1060cc)
    val holdAction = if (draggable && selection != null) Modifier.semantics {
        onLongClick(selectLabel) { feedback(BrinkHaptic.Selection); selection.start(episode.id); true }
    } else Modifier
    Box(rowModifier.fillMaxWidth().then(holdAction)) {
        BrinkEpisodeSwipe(enabled = model != null && !selectionMode && ui.loaded && selectionEnabled && ui.connected,
            episodeId = episode.id, epoch = BrinkStorage.restoreEpoch(), leading = leadingTray, trailing = trailingTray,
            shape = MaterialTheme.shapes.extraLarge) {
            BrinkFeedEpisodeCard(episode.title, episode.showTitle, episode.artwork, artworkUrl,
                onOpen = { if (selectionMode) selectEpisode() else { haptic(false); activate() } },
                onShow = onShow.takeUnless { selectionMode || showPage },
                description = episode.description, publishedAt = episode.publishedAt, fallbackDate = episode.date,
                compact = ui.compact, metadata = status,
                enabled = selectionEnabled && (selectionMode || openDetails != null || ui.connected),
                palette = colors, holdArtwork = showPage,
                onLongPress = selection?.takeUnless { draggable }?.let { { if (selectionEnabled) { feedback(BrinkHaptic.Selection); it.start(episode.id) } } },
                onContextMenu = if (selectionMode || !selectionEnabled) null else ({ haptic(false); menu = true }),
                trailing = {
                    if (selectionMode) Checkbox(checked = selected, onCheckedChange = { selectEpisode() }, enabled = selectionEnabled)
                    else if (ui.compact) MaterialTheme(colorScheme = colors) { compactAction() }
                },
                progress = { EpisodeListeningProgress(ui.active, ui.completed, ui.durationMs, ui.resumePositionMs) },
            ) {
                if (!selectionMode) {
                    if (!ui.compact) MaterialTheme(colorScheme = colors) {
                        BrinkEpisodeButtonsContent(episode, active = primary == PocketCastsEpisodeRowAction.Pause,
                            queued = ui.queued, primaryEnabled = primaryEnabled, play = onPrimary,
                            playLabel = primaryLabel, showQueue = !active, height = height, artwork = artworkUrl,
                            editable = selectionEnabled, queueEnabled = selectionEnabled && ui.connected,
                            onQueue = { if (model != null) model.episodeQueueSwipe(episode) else onQueue() },
                            onMore = { feedback(BrinkHaptic.Press); menu = true },
                            primaryIcon = if (playToggle) null else primaryIcon)
                    }
                    if (showPlayedLabel && ui.completed) Text(stringResource(R.string.brink_ui_played_900b1e),
                        style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    extraFooter()
                }
            }
        }
        if (menu && !selectionMode && !ui.compact) Box(Modifier.align(Alignment.BottomEnd)) { menuContent() }
    }
}

internal fun brinkSelectionRangeLabel(resources: android.content.res.Resources, above: Boolean, selected: Boolean): String =
    resources.getString(when {
        above && selected -> R.string.brink_p15_deselect_above
        above -> R.string.brink_p15_select_above
        selected -> R.string.brink_p15_deselect_below
        else -> R.string.brink_p15_select_below
    })

/** A swipe tray wider than three actions leaves each one too narrow to hit on a small phone. */
private const val TRAILING_SWIPE_ACTIONS = 3

/** Show-page rows bind on every fling; build each locale/zone's formatter once (formatters are immutable). */
private val releaseDateFormats = java.util.concurrent.ConcurrentHashMap<Pair<java.util.Locale, java.time.ZoneId>, java.time.format.DateTimeFormatter>()
internal fun brinkReleaseDateFormat(locale: java.util.Locale): java.time.format.DateTimeFormatter {
    val zone = java.time.ZoneId.systemDefault()
    return releaseDateFormats.getOrPut(locale to zone) {
        java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM).withLocale(locale).withZone(zone)
    }
}

/**
 * What a show-page row says as one accessibility node: title, status, the flags its icons show, and saved progress.
 * The playing row leaves progress out, so its label does not change every second.
 */
@Composable
private fun brinkShowEpisodeRowLabel(title: String, status: String, ui: BrinkEpisodeRowUi, downloaded: Boolean): String {
    val parts = mutableListOf(title, status)
    if (ui.queued) parts += stringResource(R.string.brink_ui_in_up_next_102205)
    if (downloaded) parts += stringResource(R.string.brink_ui_downloaded_c61970)
    if (ui.completed) parts += stringResource(R.string.brink_ui_played_900b1e)
    else if (!ui.active && ui.resumePositionMs > 0) {
        val listened = brinkDuration(if (ui.durationMs > 0) minOf(ui.resumePositionMs, ui.durationMs) else ui.resumePositionMs)
        parts += if (ui.durationMs > 0) stringResource(R.string.brink_show_listened, listened, brinkDuration(ui.durationMs))
            else stringResource(R.string.brink_show_listened_unknown_duration, listened)
    }
    return parts.distinct().joinToString(", ")
}
