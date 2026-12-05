package club.cred.brink.tv

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import club.cred.brink.BrinkArtworkSurface
import club.cred.brink.BrinkSleepMode
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkState
import club.cred.brink.BrinkVideoSurface
import club.cred.brink.BrinkViewModel
import club.cred.brink.Chapter
import club.cred.brink.Episode
import club.cred.brink.brinkEpisodeArtwork
import club.cred.brink.rememberArtworkColors
import kotlinx.coroutines.delay

private val Speeds = listOf(.8f, 1f, 1.2f, 1.5f, 1.8f, 2f)
private val SleepMinutes = listOf(15, 30, 60)

@Composable
internal fun TvNowPlaying(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit) {
    val episode = state.current ?: return TvMessage("Nothing is playing. Choose an episode from Home or your Library.")
    val colors = rememberArtworkColors(episode.artwork, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player))
    val video = state.videoWidth > 0 && state.videoHeight > 0
    var fullScreen by rememberSaveable(episode.id) { mutableStateOf(false) }
    var chaptersOpen by remember(episode.id) { mutableStateOf(false) }
    LaunchedEffect(episode.id) { if (state.chaptersEpisodeId != episode.id && !state.chaptersLoading) model.loadChapters(episode) }
    val chapters = if (state.chaptersEpisodeId == episode.id) state.chapters else emptyList()
    val now by produceState(System.currentTimeMillis(), state.sleepTimer) {
        while (true) { value = System.currentTimeMillis(); delay(20_000) }
    }
    // Video and active playback keep the panel awake; audio lets the TV's screensaver run as usual.
    val view = LocalView.current
    DisposableEffect(video, state.playing) {
        view.keepScreenOn = video && state.playing
        onDispose { view.keepScreenOn = false }
    }
    ArtworkTheme(colors) {
        if (video && fullScreen) {
            TvFullScreenVideo(model, state, episode, exit = { fullScreen = false })
            return@ArtworkTheme
        }
        BackHandler(enabled = chaptersOpen) { chaptersOpen = false }
        val page = MaterialTheme.colorScheme.background
        Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0f to MaterialTheme.colorScheme.primaryContainer.copy(alpha = .55f), .7f to page))) {
            Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space600), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(if (video) 1.2f else .8f), contentAlignment = Alignment.Center) {
                    if (video) BrinkVideoSurface(state, model)
                    else Artwork(episode.art(), Modifier.fillMaxWidth().aspectRatio(1f), corner = 24.dp, decodePx = backdropDecodePx())
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    Text(episode.showTitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(episode.title, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    CurrentChapter(model, chapters)
                    TvTransport(model, state, Modifier.padding(top = BrinkSpacing.space100))
                    // Up to six pills (chapters, full screen, Up Next): wrap onto a second line instead of clipping.
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                        TvAction("%.1f×".format(state.speed).replace(".0×", "×"), {
                            model.setSpeed(Speeds.firstOrNull { it > state.speed + .01f } ?: Speeds.first())
                        })
                        TvAction(sleepLabel(state, now), { cycleSleep(model, state) })
                        if (chapters.isNotEmpty()) TvAction("Chapters", { chaptersOpen = true })
                        if (video) TvAction("Full screen", { fullScreen = true })
                        TvAction("Episode", { navigate(TvRoute.EpisodeDetails(episode.id, episode)) })
                        if (state.queue.any { it != episode.id }) TvAction("Up Next", { navigate(TvRoute.UpNext) })
                    }
                    if (state.buffering) Text("Buffering…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    state.playbackError?.let { error ->
                        Text(error, style = MaterialTheme.typography.bodyLarge)
                        TvAction("Try again", { model.retryPlayback() })
                    }
                }
            }
            if (chaptersOpen) TvChapters(model, chapters, close = { chaptersOpen = false }, Modifier.align(Alignment.CenterEnd))
        }
    }
}

/** Seek bar plus skip/play controls; play/pause takes focus when the player opens. */
@Composable
private fun TvTransport(model: BrinkViewModel, state: BrinkState, modifier: Modifier = Modifier, focusPlay: Boolean = true) {
    val back = state.playbackSettings.skipBackSeconds
    val forward = state.playbackSettings.skipForwardSeconds
    val playing = state.playing || state.buffering
    val focus = rememberInitialFocus(state.current?.id ?: Unit)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        val position by model.playbackPosition.collectAsStateWithLifecycle()
        SeekBar(position, state.durationMs, onSeek = { delta -> model.skip(delta) }, back = back, forward = forward)
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200), verticalAlignment = Alignment.CenterVertically) {
            TvRoundAction(Icons.Filled.FastRewind, "Skip back $back seconds", { model.skip(-back) }, size = 56.dp)
            TvRoundAction(if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (playing) "Pause" else "Play",
                { model.togglePlayback() }, if (focusPlay) Modifier.focusRequester(focus) else Modifier, primary = true, size = 72.dp)
            TvRoundAction(Icons.Filled.FastForward, "Skip forward $forward seconds", { model.skip(forward) }, size = 56.dp)
        }
    }
}

@Composable
private fun CurrentChapter(model: BrinkViewModel, chapters: List<Chapter>) {
    if (chapters.isEmpty()) return
    val position by model.playbackPosition.collectAsStateWithLifecycle()
    val title = chapters.lastOrNull { it.startMs <= position }?.title?.takeIf { it.isNotBlank() } ?: return
    Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun TvChapters(model: BrinkViewModel, chapters: List<Chapter>, close: () -> Unit, modifier: Modifier) {
    val position by model.playbackPosition.collectAsStateWithLifecycle()
    val active = chapters.indexOfLast { it.startMs <= position }.coerceAtLeast(0)
    val focus = rememberInitialFocus()
    Column(modifier.fillMaxHeight().width(380.dp).background(MaterialTheme.colorScheme.surface.copy(alpha = .96f))
        .padding(horizontal = BrinkSpacing.space300, vertical = TvVerticalMargin), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Text("Chapters", style = MaterialTheme.typography.headlineSmall)
        LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100), contentPadding = PaddingValues(vertical = BrinkSpacing.space100)) {
            itemsIndexed(chapters, key = { index, chapter -> "$index:${chapter.startMs}" }) { index, chapter ->
                TvTile(onClick = { model.seek(chapter.startMs); close() }, Modifier.fillMaxWidth()
                    .then(if (index == active) Modifier.focusRequester(focus) else Modifier),
                    container = if (index == active) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                    focusedScale = 1.02f) {
                    Row(Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space150),
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                        Text(clock(chapter.startMs), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(chapter.title.ifBlank { "Chapter ${index + 1}" }, style = MaterialTheme.typography.titleSmall, maxLines = 2,
                            overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/**
 * Edge-to-edge video. Controls fade in on any key and hide after five idle seconds; the key that wakes
 * them is consumed so it doesn't also press a button.
 */
@Composable
private fun TvFullScreenVideo(model: BrinkViewModel, state: BrinkState, episode: Episode, exit: () -> Unit) {
    var controls by remember { mutableStateOf(true) }
    var lastKey by remember { mutableLongStateOf(System.currentTimeMillis()) }
    BackHandler { if (controls) exit() else controls = true }
    LaunchedEffect(lastKey, controls, state.playing) {
        if (!controls || !state.playing) return@LaunchedEffect
        delay(5_000); controls = false
    }
    val catcher = rememberInitialFocus(controls)
    Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent { event ->
        if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
        lastKey = System.currentTimeMillis()
        if (controls) return@onPreviewKeyEvent false
        when (event.nativeKeyEvent.keyCode) {
            KeyEvent.KEYCODE_BACK -> false
            // Play/pause keys pass straight through to the media session.
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> false
            else -> { controls = true; true }
        }
    }) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { BrinkVideoSurface(state, model) }
        if (!controls) Box(Modifier.size(1.dp).focusRequester(catcher).focusable())
        AnimatedVisibility(controls, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(0f to Color.Transparent, .35f to Color.Black.copy(alpha = .8f)))
                .padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Text(episode.title, style = MaterialTheme.typography.titleLarge, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                TvTransport(model, state)
            }
        }
    }
}

private fun sleepLabel(state: BrinkState, now: Long): String {
    val timer = state.sleepTimer
    return when (timer.mode) {
        BrinkSleepMode.Off -> "Sleep timer"
        BrinkSleepMode.Time -> {
            val left = ((timer.deadlineMs - now) / 60_000).coerceAtLeast(0) + 1
            "Sleep in $left min"
        }
        BrinkSleepMode.Episodes -> "Sleep after episode"
        BrinkSleepMode.Chapters -> "Sleep after chapter"
    }
}

/** Off → 15 → 30 → 60 minutes → end of episode → off. */
private fun cycleSleep(model: BrinkViewModel, state: BrinkState) {
    val timer = state.sleepTimer
    when (timer.mode) {
        BrinkSleepMode.Off -> model.startSleepMinutes(SleepMinutes.first())
        BrinkSleepMode.Time -> {
            val minutes = (timer.durationMs / 60_000).toInt()
            val next = SleepMinutes.firstOrNull { it > minutes }
            if (next != null) model.startSleepMinutes(next) else model.startSleepEpisodes(1)
        }
        BrinkSleepMode.Episodes, BrinkSleepMode.Chapters -> model.cancelSleepTimer()
    }
}

/** Focusable progress bar: D-pad left/right skips by the configured intervals. */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Int) -> Unit, back: Int, forward: Int) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val ink = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
            if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
            when (event.nativeKeyEvent.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { onSeek(-back); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { onSeek(forward); true }
                else -> false
            }
        }.focusable(interactionSource = interaction), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Box(Modifier.fillMaxWidth().height(if (focused) 12.dp else 6.dp).clip(RoundedCornerShape(50)).background(ink.copy(alpha = .2f))) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary))
        }
        Row {
            Text(clock(positionMs), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (focused) Text("◀ ▶ to skip", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f))
            Text(if (durationMs > 0) "-" + clock(durationMs - positionMs) else "", style = MaterialTheme.typography.bodyMedium)
        }
    }
}
