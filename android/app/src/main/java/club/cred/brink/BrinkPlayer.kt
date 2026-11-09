@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import android.content.Intent
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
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
    val chapterArtwork = playerChapterArtworkUrl(episode, state)
    val displayedArtwork = remember(episode, chapterArtwork) { chapterArtwork?.let { episode.copy(artworkUrl = it) } ?: episode }
    val separateShowArtwork = !BrinkArtworkIdentity.same(displayedArtwork, show)
    var panel by rememberSaveable(episode.id) { mutableStateOf<String?>(null) }
    var transcriptVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    var chaptersVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    var bookmarksVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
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
    if (!hasPlayerChapters(episode, state)) BrinkPlayerChapterLoader(episode, state, model)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = maxWidth > maxHeight * 1.25f
        val controls: @Composable () -> Unit = {
            val seekState = rememberSliderState()
            val duration = state.durationMs.coerceAtLeast(1).toFloat()
            val fraction = ((seekPosition ?: state.positionMs.toFloat()) / duration).coerceIn(0f, 1f)
            SideEffect { seekState.value = fraction }
            Column(Modifier.fillMaxWidth().padding(bottom = if (compact) 8.dp else 56.dp)) {
                LazyRow(Modifier.fillMaxWidth(), contentPadding = PaddingValues(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    item(key = "like") { BrinkSelectionChip(selected = episode.id in state.liked, onClick = { model.like(episode.id) },
                        label = { Text(if (episode.id in state.liked) "Liked" else "Like") }, modifier = Modifier.widthIn(min = 104.dp),
                        leadingIcon = { Icon(if (episode.id in state.liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder, null, Modifier.size(18.dp)) }) }
                    item { BrinkActionPill(onClick = { bookmarksVisible = true }, label = { Text("Bookmark") }, leadingIcon = { Icon(Icons.Default.BookmarkAdd, null, Modifier.size(18.dp)) }) }
                    if (transcriptAvailable) item(key = "transcript") { BrinkSelectionChip(selected = transcriptVisible, onClick = { transcriptVisible = !transcriptVisible },
                        label = { Text("Transcript") }, leadingIcon = { Icon(Icons.Default.Subtitles, null, Modifier.size(18.dp)) }) }
                    if (chaptersAvailable) item(key = "chapters") { BrinkActionPill(onClick = { chaptersVisible = true }, label = { Text("Chapters") }, leadingIcon = { Icon(Icons.Default.Segment, null, Modifier.size(18.dp)) }) }
                    item { BrinkActionPill(onClick = { panel = "Up Next" }, label = { Text("Up Next · ${state.queue.size}") }, leadingIcon = { Icon(Icons.Default.QueueMusic, null, Modifier.size(18.dp)) }) }
                    item { BrinkActionPill(onClick = { panel = "Episode info" }, label = { Text("Notes") }) }
                    if (episode.audio.startsWith("https://")) item {
                        BrinkActionPill(onClick = {
                            if (download == null || download.status == android.app.DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
                        }, label = { Text(when (download?.status) {
                            android.app.DownloadManager.STATUS_SUCCESSFUL -> "Remove download"
                            android.app.DownloadManager.STATUS_RUNNING, android.app.DownloadManager.STATUS_PENDING, android.app.DownloadManager.STATUS_PAUSED -> "Cancel download"
                            else -> "Download"
                        }) }, leadingIcon = { Icon(Icons.Default.Download, null, Modifier.size(18.dp)) })
                    }
                }
                Spacer(Modifier.height(if (compact) 16.dp else 24.dp))
                Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
                    state.playbackError?.let { problem ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(problem, Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.bodySmall)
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
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(timestamp(seekPosition?.toLong() ?: state.positionMs), style = MaterialTheme.typography.labelSmall)
                        Text("−${timestamp(BrinkPlaybackTimeDisplay.remaining(seekPosition?.toLong() ?: state.positionMs, state.durationMs, state.speed, state.playbackSettings.adjustRemainingTime))}", style = MaterialTheme.typography.labelSmall)
                    }
                    BrinkPlayerControls(state, model, compact = compact)
                }
            }
        }
        val details: @Composable (Modifier, PaddingValues) -> Unit = { modifier, insets ->
            if (transcriptVisible && transcriptAvailable) BrinkPlayerTranscript(episode, state, model, modifier.padding(top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding()))
            else LazyColumn(modifier, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = insets.calculateTopPadding() + 16.dp, bottom = insets.calculateBottomPadding() + 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                item(key = "artwork") { PlayerArtwork(displayedArtwork, compact, episode.artworkUrl) { onShow(episode.showId) } }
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
                        FilledTonalIconButton(onClick = {
                            haptic(false)
                            context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, "${episode.title} — ${episode.showTitle}\n${episode.link.ifBlank { episode.audio }}")
                            }, "Share episode"))
                        }, shapes = IconButtonDefaults.shapes(shape = CircleShape), enabled = episode.link.startsWith("https://") || episode.audio.startsWith("https://"), modifier = Modifier.padding(4.dp)) {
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
    if (bookmarksVisible) BrinkPlayerBookmarkSheet(episode, state, model, onDismiss = { bookmarksVisible = false })
    if (chaptersVisible) BrinkPlayerChapterSheet(episode, state, model, onDismiss = { chaptersVisible = false })
    if (panel != null) BrinkFullScreen(onDismiss = { panel = null }) { dismiss ->
        Scaffold(topBar = {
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

@Composable
private fun PlayerArtwork(episode: Episode, compact: Boolean, fallbackArtworkUrl: String, onShow: () -> Unit) {
    val device = rememberBrinkDeviceProfile()
    val density = LocalDensity.current.density
    val glow = remember(density) { BlurEffect(18f * density, 18f * density, TileMode.Decal) }
    val glowColor = MaterialTheme.colorScheme.primary.copy(alpha = .28f)
    Box(Modifier.widthIn(max = if (compact) 176.dp else 320.dp).fillMaxWidth().aspectRatio(1f)) {
        if (device.decorativeEffects && Build.VERSION.SDK_INT >= 31) Box(Modifier.matchParentSize().padding(8.dp)
            .graphicsLayer { renderEffect = glow }.background(glowColor, RoundedCornerShape(24.dp)))
        Cover(episode.artwork, artworkUrl = episode.artworkUrl, modifier = Modifier.fillMaxSize(), size = 300.dp,
            elevation = BrinkElevation.level5, fallbackArtworkUrl = fallbackArtworkUrl, onClick = onShow, label = "Open ${episode.showTitle}")
    }
}
