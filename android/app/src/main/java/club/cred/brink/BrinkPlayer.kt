@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat

@Composable
internal fun PlayerScreen(state: BrinkState, model: BrinkViewModel, onClose: () -> Unit, onShow: (String) -> Unit, openEpisode: (String) -> Unit) {
    val episode = state.current ?: return
    val fold = brinkWindowFold()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val layout = BrinkAdaptivePolicy.player(maxWidth.value, maxHeight.value, fold, rtl)
        val split = if (layout == BrinkPlayerLayout.Book || layout == BrinkPlayerLayout.Tabletop) {
            fold?.split(maxWidth.value, maxHeight.value, rtl)
        } else null
        val padding = if (split == null) BrinkAdaptivePolicy.singlePane(maxWidth.value, maxHeight.value, fold, rtl).paddingValues()
            else PaddingValues(0.dp)
        PlayerContent(episode, state, model, onClose, onShow, openEpisode, layout, split,
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).clipToBounds())
    }
}

@Composable
private fun PlayerContent(episode: Episode, state: BrinkState, model: BrinkViewModel, onClose: () -> Unit, onShow: (String) -> Unit,
    openEpisode: (String) -> Unit, layout: BrinkPlayerLayout, split: BrinkFoldSplit?, modifier: Modifier) {
    val haptic = LocalBrinkHaptic.current
    val coverTop = LocalBrinkCoverTop.current
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val castAvailable = remember(context) { BrinkCast.initialize(context) }
    val sonosActive by model.sonos.collectAsStateWithLifecycle()
    val show = state.shows.find { it.id == episode.showId }
    val chapterArtwork = rememberPlayerChapterArtworkUrl(episode, state)
    val displayedArtwork = remember(episode, chapterArtwork) { chapterArtwork?.let { episode.copy(artworkUrl = it) } ?: episode }
    val separateShowArtwork = !BrinkArtworkIdentity.same(displayedArtwork, show)
    var panel by rememberSaveable(episode.id) { mutableStateOf<String?>(null) }
    var transcriptVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    val readingPane = layout == BrinkPlayerLayout.ReadingPane || layout == BrinkPlayerLayout.Book
    fun openNotes() { if (readingPane) transcriptVisible = false else panel = "Episode info" }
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
    var queuedEpisodeActions by remember(episode.id) { mutableStateOf(false) }
    var openEpisodeActions by remember(episode.id) { mutableStateOf(false) }
    val canOpenEpisodeActions = state.loaded && state.connected && !state.restoring && !state.loadFailed && !state.bulkWorking
    val remote = episode.audio.startsWith("https://")
    val shareAvailable = episode.link.startsWith("https://") || remote
    val showVideo = state.current?.id == episode.id && state.videoWidth > 0 && state.videoHeight > 0 && !state.playbackSettings.videoAsAudio
    var shareSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    var playbackHelp by rememberSaveable(episode.id) { mutableStateOf(false) }
    if (playbackHelp) BrinkPlaybackHelpSheet(state, model) { playbackHelp = false }
    fun shareEpisode() { shareSheet = true }
    if (shareSheet) BrinkShareSheet(episode, state, model) { shareSheet = false }
    fun shelfAvailable(shortcut: BrinkShelfItem): Boolean = when (shortcut) {
        BrinkShelfItem.Transcript -> transcriptAvailable
        BrinkShelfItem.Chapters -> chaptersAvailable
        BrinkShelfItem.Download -> remote
        BrinkShelfItem.Share -> shareAvailable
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
            BrinkShelfItem.Notes -> openNotes()
            BrinkShelfItem.Download -> if (download == null || download.status == android.app.DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
            BrinkShelfItem.Share -> shareEpisode()
            BrinkShelfItem.Show -> onShow(episode.showId)
            BrinkShelfItem.MarkPlayed -> model.markCurrentPlayed()
        }
    }
    if (shelfSheet) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_more_d47d7c), {
        shelfSheet = false
        if (queuedEpisodeActions) {
            queuedEpisodeActions = false
            openEpisodeActions = canOpenEpisodeActions
        }
    }) { dismiss ->
        val primary = setOf(BrinkShelfItem.Like, BrinkShelfItem.Bookmark, BrinkShelfItem.Transcript, BrinkShelfItem.UpNext, BrinkShelfItem.Notes)
        val shown = state.playbackSettings.shelf.filterNot { it in primary }
        val hidden = BrinkShelfItem.entries.filterNot { it in primary || it in shown }
        val extra = (shown + hidden).filter(::shelfAvailable)
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_more_actions_f8d46c)) {
            BrinkSettingsAction(stringResource(R.string.brink_ui_episode_actions_5fdaa4), "", Icons.Default.MoreHoriz, enabled = canOpenEpisodeActions) {
                queuedEpisodeActions = true; dismiss()
            }
            if (castAvailable) BrinkSettingsAction(if (sonosActive != null) "Playing on ${sonosActive?.speaker?.name}" else "Play on Sonos", "", Icons.Default.Speaker) {
                feedback(BrinkHaptic.Press); dismiss(); sonosVisible = true
            }
            extra.forEach { shortcut -> BrinkSettingsAction(shelfLabel(shortcut), "", shelfIcon(shortcut) ?: Icons.Default.MoreHoriz) {
                feedback(BrinkHaptic.Press); dismiss(); runShelf(shortcut)
            } }
        } }
        item { BrinkSettingsSection(stringResource(R.string.brink_player_prioritize_more_actions), stringResource(R.string.brink_player_prioritize_more_actions_hint)) {
            (shown + hidden).forEach { shortcut ->
                val visible = shortcut in shown
                ListItem(headlineContent = { Text(brinkUiLabel(shortcut.label)) },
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
                            modifier = Modifier.semantics { contentDescription = "Move ${shortcut.label} to the top of More" })
                    } },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            }
        } }
        item { TextButton(onClick = { model.updatePlaybackSettings { it.copy(shelf = BrinkShelfItem.defaultOrder) } }) { Text(stringResource(R.string.brink_ui_reset_to_default_bc5b45)) } }
    }
    if (!hasPlayerChapters(episode, state)) BrinkPlayerChapterLoader(episode, state, model)
    BoxWithConstraints(modifier) {
        val viewportHeight = maxHeight
        val compact = layout == BrinkPlayerLayout.CompactLandscape || layout == BrinkPlayerLayout.Tabletop ||
            (layout == BrinkPlayerLayout.Book && maxHeight < 540.dp)
        val stacked = layout == BrinkPlayerLayout.Stacked
        val spacing = brinkPlayerVerticalSpacing(compact, showVideo)
        val artworkLimit = when (layout) {
            BrinkPlayerLayout.ReadingPane, BrinkPlayerLayout.Book -> {
                val paneWidth = split?.second?.dp ?: minOf(maxWidth, 1200.dp) / 2
                minOf(paneWidth - 40.dp, maxHeight - 365.dp).coerceIn(100.dp, 400.dp)
            }
            BrinkPlayerLayout.Tabletop -> ((split?.first?.dp ?: maxHeight) - 100.dp).coerceIn(96.dp, 320.dp)
            BrinkPlayerLayout.CompactLandscape -> minOf(208.dp, maxHeight * .70f)
            BrinkPlayerLayout.Stacked -> (minOf(maxWidth, (maxHeight - 410.dp).coerceIn(105.dp, 500.dp)) - spacing.artworkTrimDp.dp).coerceAtLeast(96.dp)
        }
        val shortcuts = BrinkPlayerButtonLayout.availableShortcuts(transcriptAvailable, shareAvailable)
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
            Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = if (compact) 8.dp else 12.dp)) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
                    state.playbackError?.let { problem ->
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(problem, Modifier.weight(1f), maxLines = 2, style = MaterialTheme.typography.bodySmall)
                            TextButton(onClick = { feedback(BrinkHaptic.Press); playbackHelp = true }) { Text(stringResource(R.string.brink_ui_help_b79cac)) }
                            FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); model.retryPlayback() },
                                shapes = ButtonDefaults.shapes(), enabled = state.connected) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                        }
                    }
                    BrinkPlayerControls(state, model, compact = compact, openEpisodeActions = openEpisodeActions,
                        onEpisodeActionsRequestConsumed = { openEpisodeActions = false }, scrubber = {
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
                                    LinearProgressIndicator(progress = { slider.value.coerceIn(0f, 1f) },
                                        modifier = Modifier.fillMaxWidth().height(6.dp).clearAndSetSemantics { }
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
                                        gapSize = 0.dp, drawStopIndicator = {})
                                }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Playback position" })
                            PlayerTimeLabels(seekPosition?.toLong(), state.durationMs, state.speed, state.playbackSettings.adjustRemainingTime)
                        }) { openSpeed, openSleep ->
                        LazyRow(
                            Modifier.fillMaxWidth().padding(bottom = if (compact) 4.dp else 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            items(shortcuts, key = { it.name }) { button ->
                                val label = when (button) {
                                    BrinkPlayerButton.Like -> shelfLabel(BrinkShelfItem.Like)
                                    BrinkPlayerButton.Speed -> brinkPlaybackSpeedLabel(state.speed)
                                    BrinkPlayerButton.Bookmark -> BrinkShelfItem.Bookmark.label
                                    BrinkPlayerButton.Sleep -> if (state.sleepTimer.active) "Sleep timer active" else "Sleep timer"
                                    BrinkPlayerButton.Share -> BrinkShelfItem.Share.label
                                    else -> if (transcriptVisible) "Hide transcript" else BrinkShelfItem.Transcript.label
                                }
                                val icon = when (button) {
                                    BrinkPlayerButton.Like -> shelfIcon(BrinkShelfItem.Like)
                                    BrinkPlayerButton.Speed -> Icons.Default.Speed
                                    BrinkPlayerButton.Bookmark -> Icons.Default.BookmarkAdd
                                    BrinkPlayerButton.Sleep -> if (state.sleepTimer.active) Icons.Default.Bedtime else Icons.Default.BedtimeOff
                                    BrinkPlayerButton.Share -> Icons.Default.Share
                                    else -> Icons.Default.Subtitles
                                }
                                BrinkActionPill(
                                    onClick = {
                                        when (button) {
                                            BrinkPlayerButton.Like -> runShelf(BrinkShelfItem.Like)
                                            BrinkPlayerButton.Speed -> openSpeed()
                                            BrinkPlayerButton.Bookmark -> runShelf(BrinkShelfItem.Bookmark)
                                            BrinkPlayerButton.Sleep -> openSleep()
                                            BrinkPlayerButton.Share -> shareEpisode()
                                            else -> runShelf(BrinkShelfItem.Transcript)
                                        }
                                    },
                                    modifier = if (button == BrinkPlayerButton.Speed) Modifier.semantics {
                                        contentDescription = "Playback speed, ${state.speed} times"
                                    } else Modifier,
                                    label = { Text(brinkUiLabel(label), maxLines = 1) },
                                    leadingIcon = { icon?.let { Icon(it, null, Modifier.size(18.dp)) } },
                                )
                            }
                        }
                    }
                }
            }
        }
        val currentControls by rememberUpdatedState(controls)
        val playerControls = remember { movableContentOf { currentControls() } }
        val details: @Composable (Modifier, PaddingValues) -> Unit = { modifier, insets ->
            if (!readingPane && transcriptVisible && transcriptAvailable) BrinkPlayerTranscript(episode, state, model, modifier.padding(top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding()))
            else LazyColumn(modifier, contentPadding = PaddingValues(top = insets.calculateTopPadding() + BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact, showVideo).dp,
                bottom = insets.calculateBottomPadding() + 12.dp),
                horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(spacing.titleGapDp.dp)) {
                item(key = "artwork") {
                    if (showVideo) BrinkVideoSurface(state, model, compact)
                    else PlayerArtwork(displayedArtwork, artworkLimit, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player), edgeToEdge = stacked) { onShow(episode.showId) }
                }
                item(key = "title") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val distinctShowTitle = episode.showTitle.takeUnless { it.equals(episode.title, ignoreCase = true) }.orEmpty()
                        if (distinctShowTitle.isNotBlank()) TextButton(onClick = { onShow(episode.showId) }) {
                            Text(distinctShowTitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        if (hasPlayerChapters(episode, state)) BrinkChapterNavigation(episode, state, model)
                        else Text(episode.title, style = MaterialTheme.typography.headlineSmallEmphasized,
                            textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        val chrome = if (!stacked || transcriptVisible) MaterialTheme.colorScheme.background else coverTop ?: MaterialTheme.colorScheme.background
        val view = LocalView.current
        DisposableEffect(view, chrome) {
            val window = (view.parent as? DialogWindowProvider)?.window ?: (view as? DialogWindowProvider)?.window
            if (window != null) WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = BrinkArtworkTones.ink(chrome) == Color.Black
            onDispose { }
        }
        val horizontalInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
        val controlsScroll = rememberScrollState()
        Scaffold(containerColor = MaterialTheme.colorScheme.background, contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                val topPalette = brinkPlayerButtonPalette(MaterialTheme.colorScheme.primary, chrome)
                val bookInset = if (layout == BrinkPlayerLayout.Book && split != null) PaddingValues(start = (split.first + split.gap).dp) else PaddingValues(0.dp)
                BoxWithConstraints(Modifier.fillMaxWidth().background(chrome).padding(bookInset).consumeWindowInsets(bookInset)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = 10.dp, vertical = 4.dp), contentAlignment = Alignment.Center) {
                    if (transcriptVisible) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            PlayerDockIcon(Icons.AutoMirrored.Filled.ArrowBack, "Hide transcript", topPalette) {
                                haptic(false); transcriptVisible = false
                            }
                            Row(Modifier.clickable(role = Role.Button) { haptic(false); onShow(episode.showId) },
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (separateShowArtwork && show != null) Cover(show.artwork, artworkUrl = show.artworkUrl, size = 32.dp)
                                Text(episode.showTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } else {
                        val targetWidth = maxWidth.coerceIn(272.dp, 432.dp)
                        val host = if (maxWidth < targetWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                        Box(host) {
                            BrinkPlayerTopGroup(targetWidth, topPalette, castAvailable,
                                close = { haptic(false); onClose() },
                                notes = { haptic(false); openNotes() },
                                queue = { haptic(false); panel = "Up Next" },
                                sonos = { haptic(false); sonosVisible = true },
                                more = { haptic(false); shelfSheet = true })
                        }
                    }
                }
            }, bottomBar = {
                if (stacked) Box(Modifier.fillMaxWidth().windowInsetsPadding(horizontalInsets).navigationBarsPadding(), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().heightIn(max = viewportHeight * .72f).verticalScroll(controlsScroll)) { playerControls() }
                }
            }) { padding ->
            when (layout) {
                BrinkPlayerLayout.ReadingPane, BrinkPlayerLayout.Book -> {
                    val playback: @Composable (Modifier) -> Unit = { pane ->
                        Column(pane.fillMaxHeight().navigationBarsPadding()) {
                            details(Modifier.fillMaxWidth().weight(1f), PaddingValues(top = padding.calculateTopPadding()))
                            Box(Modifier.fillMaxWidth().heightIn(max = viewportHeight * .63f).verticalScroll(controlsScroll)) { playerControls() }
                        }
                    }
                    val reading: @Composable (Modifier) -> Unit = { pane ->
                        val readingModifier = pane.fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(top = padding.calculateTopPadding()).navigationBarsPadding().clipToBounds()
                        if (transcriptVisible && transcriptAvailable) BrinkPlayerTranscript(episode, state, model, modifier = readingModifier)
                        else LazyColumn(readingModifier, contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            item { Text(stringResource(R.string.brink_player_episode_notes), style = MaterialTheme.typography.titleLargeEmphasized) }
                            item { BrinkYouTubeCompanionAction(episode) }
                            item { BrinkShowNotes(episode, model::seek) }
                        }
                    }
                    if (layout == BrinkPlayerLayout.Book && split != null) Row(Modifier.fillMaxSize()) {
                        reading(Modifier.width(split.first.dp).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)))
                        Spacer(Modifier.width(split.gap.dp))
                        playback(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End)))
                    } else Box(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets), contentAlignment = Alignment.TopCenter) {
                        Row(Modifier.widthIn(max = 1200.dp).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                            playback(Modifier.weight(1f))
                            reading(Modifier.weight(1f))
                        }
                    }
                }
                BrinkPlayerLayout.Tabletop -> if (split != null) Column(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets)) {
                    Box(Modifier.fillMaxWidth().height(split.first.dp).clipToBounds()) { details(Modifier.fillMaxSize(), padding) }
                    Spacer(Modifier.height(split.gap.dp))
                    Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                        Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(controlsScroll)) { playerControls() }
                    }
                }
                BrinkPlayerLayout.CompactLandscape -> Row(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).fillMaxHeight().navigationBarsPadding()) { details(Modifier.fillMaxSize(), padding) }
                    Box(Modifier.weight(1f).fillMaxHeight().padding(top = padding.calculateTopPadding()).navigationBarsPadding(), contentAlignment = Alignment.Center) {
                        Box(Modifier.widthIn(max = 640.dp).fillMaxWidth().verticalScroll(controlsScroll)) { playerControls() }
                    }
                }
                BrinkPlayerLayout.Stacked -> Box(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets), contentAlignment = Alignment.TopCenter) {
                    details(Modifier.brinkReadableWidth(640.dp), padding)
                }
            }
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
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_to_player_190a8a))
                }
            }, actions = { if (panel == "Episode info") BrinkEpisodePageActions(episode, state, model) },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background.copy(alpha = .9f)))
        }) { padding ->
            CompositionLocalProvider(LocalBrinkPageTopInset provides padding.calculateTopPadding(),
                LocalBrinkPageBottomInset provides padding.calculateBottomPadding()) {
                if (panel == "Episode info") LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp,
                    top = padding.calculateTopPadding() + 24.dp, bottom = padding.calculateBottomPadding() + 24.dp)) {
                    item { Text(episode.title, style = MaterialTheme.typography.headlineSmall) }
                    item { BrinkYouTubeCompanionAction(episode) }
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
private fun BrinkPlayerTopGroup(width: androidx.compose.ui.unit.Dp, tones: BrinkPlayerButtonPalette, castAvailable: Boolean,
    close: () -> Unit, notes: () -> Unit, queue: () -> Unit, sonos: () -> Unit, more: () -> Unit) {
    val group = BrinkPlayerButtonLayout.top
    val sources = remember { List(group.size) { MutableInteractionSource() } }
    val labels = listOf(stringResource(R.string.brink_ui_close_player_df6a15), "Show notes",
        stringResource(R.string.brink_ui_up_next_f9730e), if (castAvailable) "Cast" else "Play on Sonos",
        stringResource(R.string.brink_ui_more_d47d7c))
    val actions = listOf(close, notes, queue, sonos, more)
    val iconColors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = tones.fill, contentColor = tones.ink)
    val textColors = ButtonDefaults.filledTonalButtonColors(containerColor = tones.fill, contentColor = tones.ink)
    ButtonGroup(modifier = Modifier.width(width), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
        group.forEachIndexed { index, button -> customItem(buttonGroupContent = {
            val interaction = sources[index]
            val (shape, pressedShape) = brinkPlayerGroupShapes(index, group.size)
            val modifier = Modifier.fillMaxWidth().height(48.dp)
            Box(Modifier.weight(if (button == BrinkPlayerButton.Queue) 2f else 1f).animateWidth(interaction, 3.dp)) {
                if (button == BrinkPlayerButton.Output && castAvailable) BrinkCastButton(modifier, shape, tones)
                else if (button == BrinkPlayerButton.Queue) FilledTonalButton(onClick = actions[index], modifier = modifier,
                    colors = textColors, interactionSource = interaction, shapes = ButtonDefaults.shapes(shape = shape, pressedShape = pressedShape),
                    contentPadding = PaddingValues(horizontal = 4.dp)) {
                    Text(labels[index], maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                else FilledTonalIconButton(onClick = actions[index], modifier = modifier, colors = iconColors,
                    interactionSource = interaction, shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = pressedShape)) {
                    val icon = when (button) {
                        BrinkPlayerButton.Close -> Icons.Default.KeyboardArrowDown
                        BrinkPlayerButton.Notes -> Icons.Default.Info
                        BrinkPlayerButton.Output -> Icons.Default.Speaker
                        else -> Icons.Default.MoreHoriz
                    }
                    Icon(icon, labels[index], Modifier.size(22.dp))
                }
            }
        }, menuContent = { menu ->
            // The top row scrolls on unusually narrow windows, so the native Cast control stays mounted.
            DropdownMenuItem(text = { Text(if (button == BrinkPlayerButton.Output) "Play on Sonos" else labels[index]) },
                onClick = { menu.dismiss(); actions[index]() })
        }) }
    }
}

@Composable
private fun PlayerDockButton(label: String, tones: BrinkPlayerButtonPalette, onClick: () -> Unit, content: @Composable () -> Unit) {
    FilledTonalIconButton(onClick = onClick, modifier = Modifier.size(48.dp).semantics { contentDescription = label },
        shapes = IconButtonDefaults.shapes(shape = CircleShape),
        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = tones.fill,
            contentColor = tones.ink), content = content)
}

@Composable
private fun PlayerDockIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tones: BrinkPlayerButtonPalette, onClick: () -> Unit) =
    PlayerDockButton(label, tones, onClick) { Icon(icon, null, Modifier.size(22.dp)) }

@Composable
private fun PlayerArtwork(episode: Episode, maximum: androidx.compose.ui.unit.Dp, fallbackArtworkUrl: String,
    edgeToEdge: Boolean, onShow: () -> Unit) {
    val frame = if (edgeToEdge) Modifier.fillMaxWidth().height(maximum)
        else Modifier.padding(horizontal = 12.dp).widthIn(max = maximum).fillMaxWidth().aspectRatio(1f)
    Box(frame) {
        Cover(episode.artwork, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player), modifier = Modifier.fillMaxSize(), size = 300.dp,
            cornerRadius = if (edgeToEdge) 0.dp else 18.dp,
            contentScale = if (edgeToEdge) androidx.compose.ui.layout.ContentScale.Crop else androidx.compose.ui.layout.ContentScale.Fit,
            fallbackArtworkUrl = fallbackArtworkUrl, onClick = onShow, label = "Open ${episode.showTitle}")
        if (edgeToEdge) {
            val page = MaterialTheme.colorScheme.background
            val top = LocalBrinkCoverTop.current ?: page
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to top, .12f to top.copy(alpha = 0f), .82f to page.copy(alpha = 0f), 1f to page,
            )))
        }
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
