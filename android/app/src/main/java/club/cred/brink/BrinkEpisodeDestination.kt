@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.app.DownloadManager
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One targeted browse record, never a full-library lookup or a publisher network request. */
internal object BrinkEpisodeDestinationLookup {
    fun load(id: String, checkCurrent: () -> Unit, readPreview: (String) -> Episode?): Episode? {
        require(BrinkEpisodeLaunchIntents.validId(id))
        checkCurrent()
        val episode = readPreview(id)
        checkCurrent()
        require(episode == null || episode.id == id) { "Episode lookup returned another destination" }
        return episode
    }
}

private sealed interface EpisodeDestinationState {
    data object Loading : EpisodeDestinationState
    data object Unavailable : EpisodeDestinationState
    data object Failed : EpisodeDestinationState
    data class Ready(val episode: Episode) : EpisodeDestinationState
}
private data class EpisodeDestinationRead(val id: String, val epoch: Long, val result: EpisodeDestinationState)

/** Both Home and notifications use this saved ID destination. Opening it never requests playback. */
@Composable
internal fun BrinkEpisodeDestination(id: String, state: BrinkState, model: BrinkViewModel,
    onClose: () -> Unit, onShow: (String) -> Unit, onLibrary: () -> Unit, play: (Episode) -> Unit, playAt: (Episode, Long) -> Unit,
    handoffPosition: Long? = null, poster: androidx.compose.ui.geometry.Rect? = null, snackbar: androidx.compose.material3.SnackbarHostState? = null) {
    val context = LocalContext.current.applicationContext
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    var retry by remember(id) { mutableIntStateOf(0) }
    val read by produceState<EpisodeDestinationRead?>(null, id, epoch, readable, retry, state.catalogVersion) {
        // Keep the visible preview while refreshing the same episode after edits to the catalog.
        if (!readable || value?.takeIf { it.id == id && it.epoch == epoch }?.result !is EpisodeDestinationState.Ready) {
            value = null
        }
        if (!readable) return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                val task = currentCoroutineContext()
                BrinkStorage.transaction(context) {
                    val revision = BrinkStorage.playbackRevision().library
                    val episode = BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                        task.ensureActive()
                        check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                            revision == BrinkStorage.playbackRevision().library) { "Library changed while opening episode" }
                    }, readPreview = { BrinkCatalogStore.preview(context, it) })
                    EpisodeDestinationRead(id, epoch, episode?.let(EpisodeDestinationState::Ready) ?: EpisodeDestinationState.Unavailable)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { EpisodeDestinationRead(id, epoch, EpisodeDestinationState.Failed) }
        }
    }
    val destination = if (readable) read?.takeIf { it.id == id && it.epoch == epoch }?.result ?: EpisodeDestinationState.Loading
        else EpisodeDestinationState.Loading
    val episode = (destination as? EpisodeDestinationState.Ready)?.episode
    // A directory episode opens before its feed is stored: until the catalog has it, show what Search knew.
    val pending = state.pendingEpisode?.takeIf { it.id == id && episode == null }
    DisposableEffect(id) { onDispose { model.leavePendingEpisode(id) } }
    val artworkUrl = episode?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists) } ?: pending?.row?.artworkUrl.orEmpty()
    val artworkTheme = if (episode != null || pending != null) {
        rememberEdgeArtworkTheme(episode?.artwork ?: R.drawable.brink_podcast_placeholder, artworkUrl, holdKey = id)
    } else null
    val colors = artworkTheme?.colors ?: MaterialTheme.colorScheme
    val listState = key(id) { rememberLazyListState() }
    // The page scrolls from the very top under floating buttons; it counts as scrolled once the artwork has left
    // the status bar and the bar's buttons.
    val density = LocalDensity.current
    val barBottomPx = WindowInsets.statusBars.getTop(density) + with(density) { EpisodeToolbarHeight.roundToPx() }
    val scrolled by remember(listState, barBottomPx) { derivedStateOf {
        listState.brinkScrolledPast("episode-header", index = 1, barBottomPx = barBottomPx)
    } }
    val statusColor = artworkTheme?.top.takeUnless { scrolled }
    CompositionLocalProvider(LocalBrinkCoverTop provides artworkTheme?.top) {
        MaterialTheme(colorScheme = colors) {
            BrinkFullScreen(onDismiss = onClose, zoomFrom = poster?.let { bounds -> { bounds } }, statusBarColor = statusColor, showTopFade = false,
                detailPane = true, paneTitle = episode?.title ?: pending?.row?.title) { dismiss ->
                val latestDismiss by rememberUpdatedState(dismiss)
                val canSwipeDown = episode != null || pending != null
                Box(Modifier.fillMaxSize().pointerInput(id, listState, canSwipeDown, barBottomPx) {
                    if (!canSwipeDown) return@pointerInput
                    val threshold = 72.dp.toPx()
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        if (
                            listState.canScrollBackward || listState.isScrollInProgress ||
                            down.position.y < barBottomPx
                        ) return@awaitEachGesture

                        // Observe without consuming so links, nested horizontal actions, show notes
                        // and the system Back gesture keep their original interaction.
                        var declined = false
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Final)
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            val delta = change.position - down.position
                            if (event.changes.any { it.id != down.id && it.pressed } ||
                                listState.canScrollBackward ||
                                BrinkEpisodeSwipeDismiss.conflicts(delta.x, delta.y, viewConfiguration.touchSlop)
                            ) declined = true
                            if (!change.pressed && !declined &&
                                BrinkEpisodeSwipeDismiss.reached(delta.x, delta.y, threshold)
                            ) latestDismiss()
                        } while (change.pressed)
                    }
                }, contentAlignment = Alignment.TopCenter) {
                    when (destination) {
                        is EpisodeDestinationState.Ready -> key(id) {
                            BrinkEpisodePage(destination.episode, artworkUrl, listState, scrolled, state, model, dismiss, onShow, play, playAt, handoffPosition)
                        }
                        // A read can fail while the feed's own write lands; the catalog version then reads it again.
                        else -> if (pending != null) BrinkPendingEpisodePage(pending, listState, scrolled, dismiss,
                            onRetry = { model.retryPendingEpisode() })
                        else BrinkEpisodePlaceholder(destination, dismiss, onLibrary, onRetry = { retry++ })
                    }
                    // This page is its own window above the app's snackbar, so its messages ("Episode archived" with
                    // Undo, "Download added", "Added to Up Next") were never seen here.
                    if (snackbar != null) BrinkSnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding())
                }
            }
        }
    }
}

/** Material's small top app bar height, which the floating episode buttons occupy. */
private val EpisodeToolbarHeight = 64.dp

@Composable
private fun BrinkEpisodePlaceholder(destination: EpisodeDestinationState, onBack: () -> Unit,
    onLibrary: () -> Unit, onRetry: () -> Unit) {
    if (destination == EpisodeDestinationState.Loading) {
        // The preview read usually lands within a few frames: showing the skeleton at once flashed it, then the
        // page and its colours, on every open. Only a slow read (a cold catalogue) shows it, after a beat.
        var skeleton by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { kotlinx.coroutines.delay(150); skeleton = true }
        if (!skeleton) {
            BrinkArtworkDetailToolbar(onBack = onBack, topInset = LocalBrinkPageTopInset.current)
            return
        }
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(Modifier.brinkReadableWidth(), contentPadding = PaddingValues(
                bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.space300,
            )) {
                item(key = "episode-toolbar") {
                    BrinkArtworkDetailToolbar(onBack = onBack, topInset = LocalBrinkPageTopInset.current)
                }
                item(key = "episode-header") {
                    Box(Modifier.fillMaxWidth().brinkLoadingSemantics()) {
                        BrinkArtworkDetailHeader(R.drawable.brink_podcast_placeholder, "",
                            wideAlignment = Alignment.Top, loadingArtwork = true) { modifier, sideBySide ->
                            Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                BrinkSkeletonLine(.42f, 12.dp)
                                BrinkSkeletonLine(.92f, 24.dp)
                                BrinkSkeletonLine(.64f, 24.dp)
                                if (sideBySide) BrinkTextSkeleton(Modifier.padding(top = BrinkSpacing.space100))
                            }
                        }
                    }
                }
            }
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(bottom = LocalBrinkPageBottomInset.current)) {
        BrinkArtworkDetailToolbar(onBack = onBack, topInset = LocalBrinkPageTopInset.current)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(BrinkSpacing.space300),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally) {
                when (destination) {
                    EpisodeDestinationState.Unavailable -> {
                        Text(stringResource(R.string.brink_ui_episode_unavailable_76c9fe), style = MaterialTheme.typography.titleLarge)
                        Text(stringResource(R.string.brink_ui_this_episode_is_no_longer_available_in_your_librar_aaee4d))
                        FilledTonalButton(onClick = onLibrary, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.brink_ui_open_library_11e903))
                        }
                    }
                    EpisodeDestinationState.Failed -> {
                        Text(stringResource(R.string.brink_ui_the_episode_could_not_load_your_library_is_unchang_fdddb2))
                        FilledTonalButton(onClick = onRetry, shapes = ButtonDefaults.shapes()) {
                            Text(stringResource(R.string.brink_ui_retry_942087))
                        }
                    }
                    EpisodeDestinationState.Loading, is EpisodeDestinationState.Ready -> Unit
                }
            }
        }
    }
}

/**
 * A directory episode's page while its publisher feed loads: the search row's artwork, show, title, date, length
 * and short summary, with the notes still loading. Nothing here can play yet, so it has no actions.
 */
@Composable
private fun BrinkPendingEpisodePage(pending: BrinkPendingEpisode, listState: LazyListState, scrolled: Boolean,
    onBack: () -> Unit, onRetry: () -> Unit) {
    val row = pending.row
    val feedback = LocalBrinkFeedback.current
    val metadata = listOfNotNull(
        row.publishedAt.takeIf { it > 0 }?.let { java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it)) },
        row.durationMs.takeIf { it > 0 }?.let(::brinkDuration),
    ).joinToString(" · ")
    BoxWithConstraints(Modifier.brinkReadableWidth().clipToBounds()) {
        val wide = brinkArtworkDetailCoverWidth(maxWidth, brinkWindowSizeDp().height.dp, LocalDensity.current.fontScale) != null
        val notes: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                if (pending.failed) {
                    Text(stringResource(R.string.brink_ui_details_could_not_load_try_again_34eebc),
                        style = MaterialTheme.typography.bodyLarge)
                    FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); onRetry() }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_ui_retry_942087))
                    }
                } else {
                    Row(Modifier.brinkLoadingSemantics(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        BrinkInlineLoadingIndicator(size = 20.dp)
                        Text(stringResource(R.string.brink_ui_loading_episode_168ec0), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                if (row.summary.isNotBlank()) Text(row.summary, style = MaterialTheme.typography.bodyLarge)
                if (!pending.failed) BrinkTextSkeleton(paragraphs = if (row.summary.isBlank()) 2 else 1)
            }
        }
        val topInset = LocalBrinkPageTopInset.current
        val extension = rememberArtworkExtension(wide, row.artworkUrl)
        LazyColumn(Modifier.fillMaxSize().brinkProgressiveTopBlur(listState, topInset + EpisodeToolbarHeight), state = listState, contentPadding = PaddingValues(
            bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.space300,
        )) {
            item(key = "episode-top-extension") { BrinkStretchedTop(topInset + EpisodeToolbarHeight, extension) }
            item(key = "episode-header") {
                BrinkArtworkDetailHeader(R.drawable.brink_podcast_placeholder, row.artworkUrl, showPlaceholder = true,
                    extensionImage = extension,
                    artworkMotion = Modifier.brinkArtworkParallax(listState, topInset + EpisodeToolbarHeight, separateExtension = true),
                    wideAlignment = Alignment.Top) { modifier, sideBySide ->
                    Column(modifier) {
                        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                            if (row.showTitle.isNotBlank()) Text(row.showTitle, style = MaterialTheme.typography.labelLargeEmphasized,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(row.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.brinkEpisodeTitle)
                            if (metadata.isNotEmpty()) Text(metadata, style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (sideBySide) Box(Modifier.padding(top = BrinkSpacing.space300)) { notes() }
                    }
                }
            }
            if (!wide) item(key = "episode-notes") {
                Box(Modifier.padding(start = BrinkSpacing.space300, end = BrinkSpacing.space300, top = BrinkSpacing.space300)) {
                    notes()
                }
            }
        }
        BrinkProgressiveTopScrim(listState, topInset + EpisodeToolbarHeight)
        BrinkArtworkDetailToolbar(onBack = onBack, topInset = topInset, scrolled = scrolled, transparent = true)
    }
}

@Composable
private fun BrinkLinkedClip(episode: Episode, start: Long, end: Long, connected: Boolean, model: BrinkViewModel) {
    var preview by remember(episode.id, start, end) { mutableStateOf(BrinkClipPreviewState.Idle) }
    var confirm by remember(episode.id, start, end) { mutableStateOf(false) }
    fun playClip() = model.previewClip(episode, start, end) { preview = it }
    DisposableEffect(episode.id, start, end) {
        onDispose { if (preview.active) model.stopClipPreview() }
    }
    FilledTonalButton(onClick = {
        when {
            preview.active -> model.stopClipPreview()
            model.shouldWarnBeforeStreaming(episode) -> confirm = true
            else -> playClip()
        }
    }, enabled = connected || preview.active, shapes = ButtonDefaults.shapes(),
        modifier = Modifier.padding(top = BrinkSpacing.space100)) {
        Icon(if (preview.active) BrinkSymbols.Stop else BrinkSymbols.PlayArrow, null)
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(when (preview) {
            BrinkClipPreviewState.Preparing -> stringResource(R.string.brink_clip_cancel_preview)
            BrinkClipPreviewState.Playing -> stringResource(R.string.brink_clip_stop_preview)
            else -> stringResource(R.string.brink_play_linked_clip, BrinkShareLinks.clock(start), BrinkShareLinks.clock(end))
        })
    }
    if (preview == BrinkClipPreviewState.Failed) Text(stringResource(R.string.brink_clip_preview_failed))
    if (confirm) BrinkAlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.brink_ui_stream_on_mobile_data_ffaa83)) },
        text = { Text(stringResource(R.string.brink_label_isn_t_downloaded_streaming_uses_mobile_data, episode.title)) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirm = false; playClip() }) { Text(stringResource(R.string.brink_ui_stream_1eec30)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirm = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkEpisodePage(episode: Episode, artworkUrl: String, listState: LazyListState, scrolled: Boolean,
    state: BrinkState, model: BrinkViewModel, dismiss: () -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit, playAt: (Episode, Long) -> Unit, handoffPosition: Long?) {
    var draftPosition by rememberSaveable(episode.id) { mutableStateOf<Long?>(null) }
    var bookmarks by rememberSaveable(episode.id) { mutableStateOf(false) }
    var shareSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    val openShow = { show(episode.showId); dismiss() }
    val startAt = { position: Long -> dismiss(); playAt(episode, position) }
    val feedback = LocalBrinkFeedback.current
    // Up Next actions (Play next/last, Move, Remove) sit in the More menu's own group: BrinkEpisodePageActions.
    val shortcuts = brinkEpisodeShortcuts(episode, onShare = { model.shareEpisode(episode, null) },
        onShareSheet = { shareSheet = true }, onBookmarks = {
            draftPosition = if (BrinkPlusAccess.unlocked.value) model.bookmarkPosition(episode.id) else null
            if (draftPosition == null) bookmarks = true
        })
    val credits = rememberBrinkEpisodeCredits(episode)
    val controls = buildList {
        val playing = state.current?.id == episode.id && state.playing
        add(BrinkIconAction(if (playing) BrinkSymbols.Pause else BrinkSymbols.PlayArrow,
            if (playing) brinkUiLabel("Pause") else stringResource(R.string.brink_ui_play_episode_b717b4), state.connected) {
            feedback(BrinkHaptic.Press)
            if (playing) model.togglePlayback() else { dismiss(); play(episode) }
        })
        if (episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode)) {
            val download = state.downloads[episode.id]
            val status = download?.status
            val downloaded = status == DownloadManager.STATUS_SUCCESSFUL
            val transferring = status == DownloadManager.STATUS_RUNNING
            val canDownload = status == null || status == DownloadManager.STATUS_FAILED
            // Playback keeps the copy of the playing or a waiting episode, so Remove was refused there.
            val keptForPlayback = downloaded && (state.current?.id == episode.id || episode.id in state.queueSet)
            val label = when {
                keptForPlayback -> stringResource(R.string.brink_ui2_downloaded_kept_in_queue)
                downloaded -> "Remove download"
                canDownload -> stringResource(R.string.brink_ui_download_d6eafe)
                transferring -> stringResource(R.string.brink_ui_downloading_cancel_download_452d6d)
                else -> stringResource(R.string.brink_ui_cancel_download_67bb11)
            }
            val icon = when {
                downloaded -> BrinkSymbols.Check
                canDownload -> BrinkSymbols.Download
                else -> BrinkSymbols.Close
            }
            add(BrinkIconAction(icon, label, !keptForPlayback, iconContent = if (transferring) ({
                Box(contentAlignment = Alignment.Center) {
                    BrinkDownloadRing(model, episode.id, download?.progress ?: 0f, size = 30.dp, color = LocalContentColor.current)
                    Icon(BrinkSymbols.Close, contentDescription = null, modifier = Modifier.size(16.dp))
                }
            }) else null) {
                feedback(BrinkHaptic.Confirm)
                if (canDownload) model.download(episode) else model.removeDownload(episode.id)
            })
        }
    }
    BoxWithConstraints(Modifier.brinkReadableWidth().clipToBounds()) {
        val wide = brinkArtworkDetailCoverWidth(maxWidth, brinkWindowSizeDp().height.dp, LocalDensity.current.fontScale) != null
        val notes: @Composable () -> Unit = {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space300)) {
                credits?.let { BrinkEpisodeCreditsSection(it) }
                BrinkShowNotes(episode) { position -> if (state.connected) startAt(position) }
            }
        }
        val topInset = LocalBrinkPageTopInset.current
        val extension = rememberArtworkExtension(wide, artworkUrl)
        LazyColumn(Modifier.fillMaxSize().brinkProgressiveTopBlur(listState, topInset + EpisodeToolbarHeight),
            state = listState, contentPadding = PaddingValues(
            bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.space300,
        )) {
            item(key = "episode-top-extension") { BrinkStretchedTop(topInset + EpisodeToolbarHeight, extension) }
            item(key = "episode-header") {
                BrinkArtworkDetailHeader(episode.artwork, artworkUrl, onArtworkClick = openShow, showPlaceholder = true,
                    extensionImage = extension,
                    artworkMotion = Modifier.brinkArtworkParallax(listState, topInset + EpisodeToolbarHeight, separateExtension = true),
                    wideAlignment = Alignment.Top) { modifier, sideBySide ->
                    Column(modifier) {
                        BrinkEpisodeIdentity(episode, openShow, credits?.persons.orEmpty())
                        if (possibleRerun(episode, BrinkEpisodeRowUi.from(episode, state, true), model)) {
                            Surface(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space200),
                                shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                                Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                        Icon(BrinkSymbols.History, null)
                                        Text(stringResource(R.string.brink_possible_rerun), style = MaterialTheme.typography.titleMediumEmphasized)
                                    }
                                    Text(stringResource(R.string.brink_rerun_explanation), style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    BrinkConnectedRow(2) { i, part ->
                                        FilledTonalButton(onClick = {
                                            if (i == 0) model.markCompleted(episode.id) else model.reruns.dismiss(episode.id)
                                        }, shapes = part.buttonShapes, interactionSource = part.source, modifier = part.modifier.heightIn(min = 48.dp),
                                            contentPadding = PaddingValues(BrinkSpacing.space100)) {
                                            Text(stringResource(if (i == 0) R.string.brink_ui_mark_played_ec3643 else R.string.brink_not_rerun))
                                        }
                                    }
                                }
                            }
                        }
                        val link = state.linkStart?.takeIf { it.episodeId == episode.id && handoffPosition == null }
                        val start = handoffPosition ?: link?.startMs
                        if (link?.endMs != null && BrinkPublisherVideo.canDownload(episode)) {
                            BrinkLinkedClip(episode, link.startMs, link.endMs, state.connected, model)
                        } else start?.let {
                            FilledTonalButton(onClick = { startAt(start) }, enabled = state.connected, shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.padding(top = BrinkSpacing.space100)) {
                                Icon(BrinkSymbols.PlayArrow, null)
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.brink_episode_play_from, BrinkShareLinks.clock(start)))
                            }
                        }
                        if (sideBySide) Box(Modifier.padding(top = BrinkSpacing.space300)) { notes() }
                    }
                }
            }
            if (!wide) item(key = "episode-notes") {
                Box(Modifier.padding(start = BrinkSpacing.space300, end = BrinkSpacing.space300, top = BrinkSpacing.space300)) {
                    notes()
                }
            }
        }
        BrinkProgressiveTopScrim(listState, topInset + EpisodeToolbarHeight)
        BrinkArtworkDetailToolbar(onBack = dismiss, topInset = topInset, scrolled = scrolled, transparent = true) {
            BrinkEpisodePageActions(episode, state, model, shortcuts, detailControls = controls)
        }
    }
    draftPosition?.let { start ->
        BrinkBookmarkMomentSheet(episode, state, model, start, onDismiss = { draftPosition = null },
            onBrowse = { draftPosition = null; bookmarks = true })
    }
    if (bookmarks) BrinkPlayerBookmarkSheet(episode, state, model, playerContext = false) { bookmarks = false }
    if (shareSheet) BrinkShareSheet(episode, state, model) { shareSheet = false }
}

@Composable
private fun BrinkEpisodeIdentity(episode: Episode, openShow: () -> Unit, persons: List<BrinkPerson> = emptyList()) {
    val feedback = LocalBrinkFeedback.current
    val metadata = listOfNotNull(
        when (episode.episodeType) {
            BrinkFeedMetadata.TRAILER -> stringResource(R.string.brink_p15_trailer)
            BrinkFeedMetadata.BONUS -> stringResource(R.string.brink_p15_bonus)
            else -> null
        },
        // iPhone's compact "S2 E14"; a season alone keeps the spelled-out "Season 2".
        if (episode.episodeNumber != null) brinkSeasonEpisodeLabel(episode.seasonNumber, episode.episodeNumber)
            else episode.seasonNumber?.let { stringResource(R.string.brink_episode_season_number, it) },
        episode.date.takeIf { it.isNotBlank() },
        episode.durationSeconds.takeIf { it > 0 }?.let { brinkDuration(it * 1_000) },
    ).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
        if (episode.showTitle.isNotBlank()) {
            Text(
                text = buildAnnotatedString {
                    append(episode.showTitle.trimEnd())
                    append('\u00A0')
                    appendInlineContent("show-chevron", " ")
                },
                // The no-break space only keeps the chevron beside the name; screen readers get the name alone.
                modifier = Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                    feedback(BrinkHaptic.Press); openShow()
                }.semantics { contentDescription = episode.showTitle.trim() },
                style = MaterialTheme.typography.labelLargeEmphasized,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                inlineContent = mapOf("show-chevron" to InlineTextContent(Placeholder(16.sp, 16.sp, PlaceholderVerticalAlign.TextCenter)) {
                    Icon(BrinkSymbols.KeyboardArrowRight, null, Modifier.fillMaxSize(),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }),
            )
        }
        Text(episode.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.brinkEpisodeTitle)
        if (metadata.isNotEmpty()) {
            Text(metadata, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (persons.isNotEmpty()) BrinkPersonStack(persons, hostsOnly = false)
    }
}

@Composable
private fun brinkEpisodeShortcuts(episode: Episode, onShare: () -> Unit, onShareSheet: () -> Unit,
    onBookmarks: () -> Unit): List<BrinkIconAction> {
    val feedback = LocalBrinkFeedback.current
    return buildList {
        if (episode.link.startsWith("https://") || episode.audio.startsWith("https://") || episode.feedUrl.startsWith("https://")) {
            add(BrinkIconAction(BrinkSymbols.Share, "Share Brink link") { feedback(BrinkHaptic.Press); onShare() })
            add(BrinkIconAction(BrinkSymbols.QrCode2, stringResource(R.string.brink_ui_card_qr_or_clip_b12b4f)) { feedback(BrinkHaptic.Press); onShareSheet() })
        }
        add(BrinkIconAction(BrinkSymbols.BookmarkBorder, stringResource(R.string.brink_ui_bookmarks_96316f)) { feedback(BrinkHaptic.Press); onBookmarks() })
    }
}
