@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun PlayerScreen(state: BrinkState, model: BrinkViewModel, onClose: () -> Unit, onShow: (String) -> Unit, openEpisode: (String) -> Unit) {
    val episode = state.current ?: return
    PlayerContent(episode, state, model, onClose, onShow, openEpisode)
}

@Composable
private fun PlayerContent(episode: Episode, state: BrinkState, model: BrinkViewModel, onClose: () -> Unit, onShow: (String) -> Unit, openEpisode: (String) -> Unit) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val device = rememberBrinkDeviceProfile()
    val show = state.shows.find { it.id == episode.showId }
    val chapterArtwork = rememberPlayerChapterArtworkUrl(episode, state)
    val displayedArtwork = remember(episode, chapterArtwork) { chapterArtwork?.let { episode.copy(artworkUrl = it) } ?: episode }
    val separateShowArtwork = !BrinkArtworkIdentity.same(displayedArtwork, show)
    var panel by rememberSaveable(episode.id) { mutableStateOf<String?>(null) }
    var transcriptVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    var chaptersVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    var bookmarksVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    var sonosVisible by rememberSaveable { mutableStateOf(false) }
    val transcriptAvailable = BrinkPlayerFeatureAvailability.transcript(episode, state)
    val chaptersAvailable = BrinkPlayerFeatureAvailability.chapters(episode, state)
    LaunchedEffect(episode.id, transcriptAvailable, chaptersAvailable) {
        if (!transcriptAvailable) transcriptVisible = false
        if (!chaptersAvailable) chaptersVisible = false
    }
    var seekPosition by remember(episode.id) { mutableStateOf<Float?>(null) }
    var lastSeekStep by remember(episode.id) { mutableStateOf<Long?>(null) }
    val chapterSource = if (state.chaptersEpisodeId == episode.id) state.chapters else episode.chapters
    val chapterBreaks = remember(chapterSource, state.durationMs) { brinkChapterBreaks(chapterSource, state.durationMs) }
    val progressGapColor = MaterialTheme.colorScheme.surface
    val download = state.downloads[episode.id]
    var shelfSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    val remote = episode.audio.startsWith("https://")
    var shareSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    var playbackHelp by rememberSaveable(episode.id) { mutableStateOf(false) }
    if (playbackHelp) BrinkPlaybackHelpSheet(state, model) { playbackHelp = false }
    fun shareEpisode() { shareSheet = true }
    if (shareSheet) BrinkShareSheet(episode, state, model) { shareSheet = false }
    fun shelfAvailable(shortcut: BrinkShelfItem): Boolean = when (shortcut) {
        BrinkShelfItem.Transcript -> transcriptAvailable
        BrinkShelfItem.Chapters -> chaptersAvailable
        BrinkShelfItem.Download -> remote
        BrinkShelfItem.Share -> episode.link.startsWith("https://") || remote
        BrinkShelfItem.MarkPlayed -> state.current?.id == episode.id && state.connected
        else -> true
    }
    fun downloadLabel() = when (download?.status) {
        android.app.DownloadManager.STATUS_SUCCESSFUL -> "Remove download"
        android.app.DownloadManager.STATUS_RUNNING, android.app.DownloadManager.STATUS_PENDING, android.app.DownloadManager.STATUS_PAUSED -> "Cancel download"
        else -> "Download"
    }
    fun shelfLabel(shortcut: BrinkShelfItem): String = when (shortcut) {
        BrinkShelfItem.Like -> if (episode.id in state.liked) "Liked" else "Like"
        BrinkShelfItem.UpNext -> "Up Next · ${state.queue.size}"
        BrinkShelfItem.Download -> downloadLabel()
        else -> shortcut.label
    }
    fun shelfIcon(shortcut: BrinkShelfItem): androidx.compose.ui.graphics.vector.ImageVector? = when (shortcut) {
        BrinkShelfItem.Like -> if (episode.id in state.liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder
        BrinkShelfItem.Bookmark -> Icons.Default.BookmarkAdd
        BrinkShelfItem.Transcript -> Icons.Default.Subtitles
        BrinkShelfItem.Chapters -> Icons.Default.Segment
        BrinkShelfItem.UpNext -> Icons.Default.QueueMusic
        BrinkShelfItem.Notes -> Icons.Default.Notes
        BrinkShelfItem.Download -> Icons.Default.Download
        BrinkShelfItem.Share -> Icons.Default.Share
        BrinkShelfItem.Show -> Icons.Default.Podcasts
        BrinkShelfItem.MarkPlayed -> Icons.Default.CheckCircle
    }
    fun runShelf(shortcut: BrinkShelfItem) {
        when (shortcut) {
            BrinkShelfItem.Like -> model.like(episode.id)
            BrinkShelfItem.Bookmark -> bookmarksVisible = true
            BrinkShelfItem.Transcript -> transcriptVisible = !transcriptVisible
            BrinkShelfItem.Chapters -> chaptersVisible = true
            BrinkShelfItem.UpNext -> panel = "Up Next"
            BrinkShelfItem.Notes -> panel = "Episode info"
            BrinkShelfItem.Download -> if (download == null || download.status == android.app.DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
            BrinkShelfItem.Share -> shareEpisode()
            BrinkShelfItem.Show -> onShow(episode.showId)
            BrinkShelfItem.MarkPlayed -> model.markCurrentPlayed()
        }
    }
    @Composable fun ShelfChip(shortcut: BrinkShelfItem) {
        val icon: @Composable () -> Unit = { shelfIcon(shortcut)?.let { Icon(it, null, Modifier.size(18.dp)) } }
        when (shortcut) {
            BrinkShelfItem.Like -> BrinkSelectionChip(selected = episode.id in state.liked, onClick = { runShelf(shortcut) },
                label = { Text(shelfLabel(shortcut)) }, modifier = Modifier.widthIn(min = 104.dp), leadingIcon = icon)
            BrinkShelfItem.Transcript -> BrinkSelectionChip(selected = transcriptVisible, onClick = { runShelf(shortcut) },
                label = { Text(shelfLabel(shortcut)) }, leadingIcon = icon)
            else -> BrinkActionPill(onClick = { runShelf(shortcut) }, label = { Text(shelfLabel(shortcut)) }, leadingIcon = icon)
        }
    }
    if (shelfSheet) BrinkPlaybackModalSheet("Player shortcuts", { shelfSheet = false }) { dismiss ->
        val shown = state.playbackSettings.shelf
        val hidden = BrinkShelfItem.entries.filterNot { it in shown }
        val extra = hidden.filter(::shelfAvailable)
        if (extra.isNotEmpty()) item { BrinkSettingsSection("More actions") {
            extra.forEach { shortcut -> BrinkSettingsAction(shelfLabel(shortcut), "", shelfIcon(shortcut) ?: Icons.Default.MoreHoriz) {
                feedback(BrinkHaptic.Press); dismiss(); runShelf(shortcut)
            } }
        } }
        item { BrinkSettingsSection("Show on the player", "Choose shortcuts and their order. Others stay under More.") {
            (shown + hidden).forEach { shortcut ->
                val visible = shortcut in shown
                ListItem(headlineContent = { Text(shortcut.label) },
                    leadingContent = { shelfIcon(shortcut)?.let { Icon(it, null) } },
                    trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) {
                        if (visible) {
                            IconButton(onClick = { model.updatePlaybackSettings { it.copy(shelf = BrinkOrderedChoices.move(it.shelf, shortcut, -1)) } },
                                enabled = shown.indexOf(shortcut) > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move ${shortcut.label} earlier") }
                            IconButton(onClick = { model.updatePlaybackSettings { it.copy(shelf = BrinkOrderedChoices.move(it.shelf, shortcut, 1)) } },
                                enabled = shown.indexOf(shortcut) < shown.lastIndex) { Icon(Icons.Default.KeyboardArrowDown, "Move ${shortcut.label} later") }
                        }
                        Switch(checked = visible, onCheckedChange = { on -> feedback(BrinkHaptic.Selection)
                            model.updatePlaybackSettings { it.copy(shelf = if (on) (it.shelf - shortcut) + shortcut else it.shelf - shortcut) } },
                            modifier = Modifier.semantics { contentDescription = "Show ${shortcut.label} on the player" })
                    } },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            }
        } }
        item { TextButton(onClick = { model.updatePlaybackSettings { it.copy(shelf = BrinkShelfItem.defaultOrder) } }) { Text("Reset to default") } }
    }
    if (!hasPlayerChapters(episode, state)) BrinkPlayerChapterLoader(episode, state, model)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth > maxHeight * 1.25f
        val controls: @Composable () -> Unit = {
            val seekState = rememberSliderState()
            val duration = state.durationMs.coerceAtLeast(1).toFloat()
            val livePosition = LocalBrinkPlaybackPosition.current
            val latestDuration by rememberUpdatedState(duration)
            // Push ticks straight into the slider instead of recomposing the whole control column.
            LaunchedEffect(seekState, livePosition) {
                snapshotFlow { ((seekPosition ?: livePosition.value.toFloat()) / latestDuration).coerceIn(0f, 1f) }
                    .collect { seekState.value = it }
            }
            Column(Modifier.fillMaxWidth().padding(bottom = if (compact) 8.dp else 56.dp)) {
                LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    state.playbackSettings.shelf.forEach { shortcut ->
                        if (shelfAvailable(shortcut)) item(key = "shelf:${shortcut.name}") { ShelfChip(shortcut) }
                    }
                    item(key = "shelf:more") { BrinkActionPill(onClick = { feedback(BrinkHaptic.Press); shelfSheet = true }, label = { Text("More") },
                        leadingIcon = { Icon(Icons.Default.MoreHoriz, null, Modifier.size(18.dp)) }) }
                }
                Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                    state.playbackError?.let { problem ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(problem, Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { feedback(BrinkHaptic.Press); playbackHelp = true }) { Text("Help") }
                            FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); model.retryPlayback() },
                                shapes = ButtonDefaults.shapes(), enabled = state.connected) { Text("Retry") }
                        }
                    }
                    Slider(state = seekState,
                        onValueChange = { value ->
                            seekState.value = value
                            val position = value * duration
                            if (seekPosition == null) feedback(BrinkHaptic.DragStart)
                            val step = (position / 5000).toLong()
                            if (lastSeekStep != step) { feedback(BrinkHaptic.SliderTick); lastSeekStep = step }
                            seekPosition = position
                        }, onValueChangeFinished = {
                            seekPosition?.let { model.seek(it.toLong()) }; seekPosition = null; lastSeekStep = null
                            feedback(BrinkHaptic.DragEnd)
                        }, enabled = state.durationMs > 0,
                        colors = SliderDefaults.colors(thumbColor = MaterialTheme.colorScheme.primary),
                        track = { slider ->
                            LinearWavyProgressIndicator(progress = { slider.value.coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth().height(12.dp).clearAndSetSemantics { }
                                    .drawWithCache {
                                        val gap = 3.dp.toPx()
                                        val positions = ArrayList<Float>()
                                        var previous = Float.NEGATIVE_INFINITY
                                        chapterBreaks.forEach { fraction ->
                                            val x = fraction * size.width
                                            if (x - previous >= gap * 2) { positions.add(x); previous = x }
                                        }
                                        onDrawWithContent {
                                            drawContent()
                                            positions.forEach { position ->
                                                val x = if (layoutDirection == LayoutDirection.Rtl) size.width - position else position
                                                drawRect(progressGapColor, Offset(x - gap / 2, 0f), Size(gap, size.height))
                                            }
                                        }
                                    },
                                color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.primaryContainer,
                                amplitude = { 1f }, waveSpeed = if (device.decorativeEffects && state.playing && seekPosition == null) WavyProgressIndicatorDefaults.LinearDeterminateWavelength else 0.dp)
                        }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Playback position" })
                    PlayerTimeLabels(seekPosition?.toLong(), state.durationMs, state.speed, state.playbackSettings.adjustRemainingTime)
                    BrinkPlayerControls(state, model, compact = compact)
                }
            }
        }
        val details: @Composable (Modifier, PaddingValues) -> Unit = { modifier, insets ->
            if (transcriptVisible && transcriptAvailable) BrinkPlayerTranscript(episode, state, model, modifier.padding(top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding()))
            else LazyColumn(modifier, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = insets.calculateTopPadding() + 16.dp, bottom = insets.calculateBottomPadding() + 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(key = "artwork") {
                    if (state.current?.id == episode.id && state.videoWidth > 0 && state.videoHeight > 0 && !state.playbackSettings.videoAsAudio)
                        BrinkVideoSurface(state, model, compact)
                    else PlayerArtwork(displayedArtwork, compact, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player)) { onShow(episode.showId) }
                }
                item(key = "title") {
                    if (hasPlayerChapters(episode, state)) BrinkChapterNavigation(episode, state, model)
                    else Text(episode.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Scaffold(containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                TopAppBar(title = {
                    Row(Modifier.clickable(role = Role.Button) { haptic(false); onShow(episode.showId) },
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (separateShowArtwork && show != null) Cover(show.artwork, artworkUrl = show.artworkUrl, size = 32.dp)
                        Text(episode.showTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }, navigationIcon = {
                    FilledTonalIconButton(onClick = { haptic(false); onClose() }, shapes = IconButtonDefaults.shapes(shape = CircleShape), modifier = Modifier.padding(4.dp)) {
                        Icon(Icons.Default.KeyboardArrowDown, "Close player")
                    }
                }, colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background.copy(alpha = .85f)),
                    actions = {
                        BrinkCastButton()
                        val sonosActive by model.sonos.collectAsStateWithLifecycle()
                        FilledTonalIconButton(onClick = { haptic(false); sonosVisible = true }, shapes = IconButtonDefaults.shapes(shape = CircleShape), modifier = Modifier.padding(4.dp)) {
                            Icon(if (sonosActive != null) Icons.Default.SpeakerGroup else Icons.Default.Speaker, if (sonosActive != null) "Playing on ${sonosActive?.speaker?.name}" else "Play on Sonos")
                        }
                        FilledTonalIconButton(onClick = { haptic(false); shareEpisode() }, shapes = IconButtonDefaults.shapes(shape = CircleShape), enabled = episode.link.startsWith("https://") || episode.audio.startsWith("https://"), modifier = Modifier.padding(4.dp)) {
                            Icon(Icons.Default.Share, "Share episode")
                        }
                    })
            }, bottomBar = { if (!compact) Box(Modifier.navigationBarsPadding()) { controls() } }) { padding ->
            if (compact) Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f).fillMaxHeight()) { details(Modifier.fillMaxSize(), padding) }
                Box(Modifier.weight(1f).padding(top = padding.calculateTopPadding()).navigationBarsPadding()) { controls() }
            } else details(Modifier.fillMaxSize(), padding)
        }
    }
    if (sonosVisible) BrinkSonosSheet(state, model, onDismiss = { sonosVisible = false })
    if (bookmarksVisible) BrinkPlayerBookmarkSheet(episode, state, model, onDismiss = { bookmarksVisible = false })
    if (chaptersVisible) BrinkPlayerChapterSheet(episode, state, model, onDismiss = { chaptersVisible = false })
    if (panel != null) BrinkFullScreen(onDismiss = { panel = null }) { dismiss ->
        // Pocket Casts "Use dark Up Next theme": the player's Up Next panel uses dark monochrome colours.
        val panelColors = if (panel == "Up Next" && state.librarySettings.darkUpNext) monochromeColors(true) else MaterialTheme.colorScheme
        MaterialTheme(colorScheme = panelColors) {
        Scaffold(containerColor = MaterialTheme.colorScheme.background, contentColor = MaterialTheme.colorScheme.onBackground, topBar = {
            TopAppBar(title = { Text(panel!!, maxLines = 1, overflow = TextOverflow.Ellipsis) }, navigationIcon = {
                FilledTonalIconButton(onClick = dismiss, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(start = 8.dp).size(48.dp)) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back to player")
                }
            }, actions = { if (panel == "Episode info") BrinkEpisodePageActions(episode, state, model) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background.copy(alpha = .9f)))
        }) { padding ->
            CompositionLocalProvider(LocalBrinkPageTopInset provides padding.calculateTopPadding(),
                LocalBrinkPageBottomInset provides padding.calculateBottomPadding()) {
                if (panel == "Episode info") LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp,
                    top = padding.calculateTopPadding() + 24.dp, bottom = padding.calculateBottomPadding() + 24.dp)) {
                    item { Text(episode.title, style = MaterialTheme.typography.headlineSmall) }
                    item { Spacer(Modifier.height(16.dp)); BrinkShowNotes(episode) { model.seek(it) } }
                } else CollectionScreen("Up Next", state, model,
                    play = { model.play(it); panel = null }, show = { onShow(it); panel = null },
                    openEpisode = { panel = null; openEpisode(it) })
            }
        }
        }
    }
}

@Composable
private fun PlayerArtwork(episode: Episode, compact: Boolean, fallbackArtworkUrl: String, onShow: () -> Unit) {
    val device = rememberBrinkDeviceProfile()
    val density = LocalDensity.current.density
    val glow = remember(density) { BlurEffect(18f * density, 18f * density, TileMode.Decal) }
    val glowColor = MaterialTheme.colorScheme.primary.copy(alpha = .28f)
    Box(Modifier.widthIn(max = if (compact) 176.dp else 320.dp).fillMaxWidth().aspectRatio(1f)) {
        if (device.decorativeEffects && Build.VERSION.SDK_INT >= 31) Box(Modifier.matchParentSize().padding(8.dp)
            .graphicsLayer { renderEffect = glow }.background(glowColor, RoundedCornerShape(24.dp)))
        Cover(episode.artwork, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player), modifier = Modifier.fillMaxSize(), size = 300.dp,
            elevation = BrinkElevation.level5, fallbackArtworkUrl = fallbackArtworkUrl, onClick = onShow, label = "Open ${episode.showTitle}")
    }
}

/** Video podcasts render through the shared session player; the surface detaches when the player closes. */
@Composable
internal fun BrinkVideoSurface(state: BrinkState, model: BrinkViewModel, compact: Boolean = false, modifier: Modifier = Modifier) {
    val ratio = (state.videoWidth.toFloat() / state.videoHeight.coerceAtLeast(1)).coerceIn(.5f, 2.5f)
    var view by remember { mutableStateOf<android.view.SurfaceView?>(null) }
    DisposableEffect(view) {
        val attached = view
        if (attached != null) model.attachVideo(attached)
        onDispose { if (attached != null) model.attachVideo(null, attached) }
    }
    Box(modifier.then(if (compact) Modifier.widthIn(max = 320.dp) else Modifier).fillMaxWidth().aspectRatio(ratio)
        .clip(RoundedCornerShape(16.dp)).background(Color.Black)
        .semantics { contentDescription = "Episode video" }) {
        androidx.compose.ui.viewinterop.AndroidView(factory = { context -> android.view.SurfaceView(context).also { view = it } }, modifier = Modifier.fillMaxSize())
    }
}

/** Elapsed/remaining labels; recomposes only when the shown text changes, about once a second. */
@Composable
private fun PlayerTimeLabels(seekPositionMs: Long?, durationMs: Long, speed: Float, adjustRemaining: Boolean) {
    val live = LocalBrinkPlaybackPosition.current
    val latestSeek by rememberUpdatedState(seekPositionMs)
    val labels by remember(live, durationMs, speed, adjustRemaining) { derivedStateOf {
        val position = latestSeek ?: live.value
        timestamp(position) to "−${timestamp(BrinkPlaybackTimeDisplay.remaining(position, durationMs, speed, adjustRemaining))}"
    } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(labels.first, style = MaterialTheme.typography.labelSmall)
        Text(labels.second, style = MaterialTheme.typography.labelSmall)
    }
}
