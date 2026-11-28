@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.app.DownloadManager
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlaylistAdd
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.QrCode2
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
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
    handoffPosition: Long? = null) {
    val context = LocalContext.current.applicationContext
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    var retry by remember(id) { mutableIntStateOf(0) }
    val read by produceState<EpisodeDestinationRead?>(null, id, epoch, readable, retry) {
        value = null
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
    val artworkUrl = episode?.let { brinkEpisodeArtwork(it, BrinkArtworkSurface.Lists) }.orEmpty()
    val artworkTheme = episode?.let { rememberEdgeArtworkTheme(it.artwork, artworkUrl) }
    val colors = artworkTheme?.colors ?: MaterialTheme.colorScheme
    val listState = key(id) { rememberLazyListState() }
    val toolbarVisible by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex == 0 } }
    val statusColor = artworkTheme?.top.takeIf { toolbarVisible }
    CompositionLocalProvider(LocalBrinkCoverTop provides artworkTheme?.top) {
        MaterialTheme(colorScheme = colors) {
            BrinkFullScreen(onDismiss = onClose, statusBarColor = statusColor, showTopFade = false) { dismiss ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    when (destination) {
                        is EpisodeDestinationState.Ready -> key(id) {
                            BrinkEpisodePage(destination.episode, artworkUrl, listState, state, model, dismiss, onShow, play, playAt, handoffPosition)
                        }
                        else -> BrinkEpisodePlaceholder(destination, dismiss, onLibrary, onRetry = { retry++ })
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkEpisodePlaceholder(destination: EpisodeDestinationState, onBack: () -> Unit,
    onLibrary: () -> Unit, onRetry: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(bottom = LocalBrinkPageBottomInset.current)) {
        BrinkArtworkDetailToolbar(onBack = onBack, topInset = LocalBrinkPageTopInset.current)
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight).padding(BrinkSpacing.gutter),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.large, Alignment.CenterVertically),
                horizontalAlignment = Alignment.CenterHorizontally) {
                when (destination) {
                    EpisodeDestinationState.Loading -> {
                        BrinkLoadingIndicator()
                        Text(stringResource(R.string.brink_ui_opening_episode_9aac60))
                    }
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
                    is EpisodeDestinationState.Ready -> Unit
                }
            }
        }
    }
}

@Composable
private fun BrinkEpisodePage(episode: Episode, artworkUrl: String, listState: LazyListState,
    state: BrinkState, model: BrinkViewModel, dismiss: () -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit, playAt: (Episode, Long) -> Unit, handoffPosition: Long?) {
    var bookmarks by rememberSaveable(episode.id) { mutableStateOf(false) }
    var shareSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    val openShow = { show(episode.showId); dismiss() }
    val startAt = { position: Long -> dismiss(); playAt(episode, position) }
    val feedback = LocalBrinkFeedback.current
    val shortcuts = brinkEpisodeShortcuts(episode, onShare = { model.shareEpisode(episode, null) },
        onShareSheet = { shareSheet = true }, onBookmarks = { bookmarks = true }) +
        BrinkIconAction(Icons.Default.PlaylistAdd, stringResource(R.string.brink_ui_add_to_queue_34b25c),
            state.connected && episode.id !in state.queueSet) { feedback(BrinkHaptic.Confirm); model.enqueue(episode) }
    val controls = buildList {
        val playing = state.current?.id == episode.id && state.playing
        add(BrinkIconAction(if (playing) Icons.Default.Pause else Icons.Default.PlayArrow,
            if (playing) brinkUiLabel("Pause") else stringResource(R.string.brink_ui_play_episode_b717b4), state.connected) {
            feedback(BrinkHaptic.Press)
            if (playing) model.togglePlayback() else { dismiss(); play(episode) }
        })
        if (episode.audio.startsWith("https://") && BrinkPublisherVideo.canDownload(episode)) {
            val status = state.downloads[episode.id]?.status
            val downloaded = status == DownloadManager.STATUS_SUCCESSFUL
            val canDownload = status == null || status == DownloadManager.STATUS_FAILED
            val label = when {
                downloaded -> "Remove download"
                canDownload -> stringResource(R.string.brink_ui_download_d6eafe)
                else -> "Cancel download"
            }
            val icon = when {
                downloaded -> Icons.Default.Check
                canDownload -> Icons.Default.Download
                else -> Icons.Default.Close
            }
            add(BrinkIconAction(icon, label) {
                feedback(BrinkHaptic.Confirm)
                if (canDownload) model.download(episode) else model.removeDownload(episode.id)
            })
        }
    }
    BoxWithConstraints(Modifier.brinkReadableWidth().clipToBounds()) {
        val wide = brinkArtworkDetailCoverWidth(maxWidth, LocalConfiguration.current.screenHeightDp.dp, LocalDensity.current.fontScale) != null
        val notes: @Composable () -> Unit = {
            BrinkShowNotes(episode) { position -> if (state.connected) startAt(position) }
        }
        LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(
            bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.gutter,
        )) {
            item(key = "episode-toolbar") {
                BrinkArtworkDetailToolbar(onBack = dismiss, topInset = LocalBrinkPageTopInset.current) {
                    BrinkEpisodePageActions(episode, state, model, shortcuts, detailControls = controls)
                }
            }
            item(key = "episode-header") {
                BrinkArtworkDetailHeader(episode.artwork, artworkUrl, onArtworkClick = openShow, showPlaceholder = true,
                    wideAlignment = Alignment.Top) { modifier, sideBySide ->
                    Column(modifier) {
                        BrinkEpisodeIdentity(episode, openShow)
                        val start = handoffPosition ?: state.linkStart?.takeIf { it.first == episode.id }?.second
                        start?.let {
                            FilledTonalButton(onClick = { startAt(start) }, enabled = state.connected, shapes = ButtonDefaults.shapes(),
                                modifier = Modifier.padding(top = BrinkSpacing.medium)) {
                                Icon(Icons.Default.PlayArrow, null)
                                Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                                Text(stringResource(R.string.brink_episode_play_from, BrinkShareLinks.clock(start)))
                            }
                        }
                        if (sideBySide) Box(Modifier.padding(top = BrinkSpacing.gutter)) { notes() }
                    }
                }
            }
            if (!wide) item(key = "episode-notes") {
                Box(Modifier.padding(start = BrinkSpacing.gutter, end = BrinkSpacing.gutter, top = BrinkSpacing.gutter)) {
                    notes()
                }
            }
        }
    }
    if (bookmarks) BrinkPlayerBookmarkSheet(episode, state, model, playerContext = false) { bookmarks = false }
    if (shareSheet) BrinkShareSheet(episode, state, model) { shareSheet = false }
}

@Composable
private fun BrinkEpisodeIdentity(episode: Episode, openShow: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val metadata = listOfNotNull(
        episode.seasonNumber?.let { stringResource(R.string.brink_episode_season_number, it) },
        episode.date.takeIf { it.isNotBlank() },
        episode.durationSeconds.takeIf { it > 0 }?.let { brinkDuration(it * 1_000) },
    ).joinToString(" · ")
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
        if (episode.showTitle.isNotBlank()) {
            Row(Modifier.clickable(role = androidx.compose.ui.semantics.Role.Button) {
                feedback(BrinkHaptic.Press); openShow()
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                Text(episode.showTitle, style = MaterialTheme.typography.labelLargeEmphasized,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f, fill = false))
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Text(episode.title, Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmallEmphasized)
        if (metadata.isNotEmpty()) {
            Text(metadata, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun brinkEpisodeShortcuts(episode: Episode, onShare: () -> Unit, onShareSheet: () -> Unit,
    onBookmarks: () -> Unit): List<BrinkIconAction> {
    val feedback = LocalBrinkFeedback.current
    return buildList {
        if (episode.link.startsWith("https://") || episode.audio.startsWith("https://") || episode.feedUrl.startsWith("https://")) {
            add(BrinkIconAction(Icons.Default.Share, "Share Brink link") { feedback(BrinkHaptic.Press); onShare() })
            add(BrinkIconAction(Icons.Default.QrCode2, stringResource(R.string.brink_ui_card_qr_or_clip_b12b4f)) { feedback(BrinkHaptic.Press); onShareSheet() })
        }
        add(BrinkIconAction(Icons.Default.BookmarkBorder, stringResource(R.string.brink_ui_bookmarks_96316f)) { feedback(BrinkHaptic.Press); onBookmarks() })
    }
}
