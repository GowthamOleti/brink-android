@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.material.icons.automirrored.filled.ArrowBack

import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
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
import androidx.compose.ui.graphics.lerp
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
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat

@Composable
internal fun PlayerScreen(state: BrinkState, model: BrinkViewModel, playColor: Color,
    onClose: () -> Unit, onShow: (String) -> Unit, openEpisode: (String) -> Unit,
    youTubeEmbed: (@Composable (Modifier) -> Unit)? = null) {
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
        PlayerContent(episode, state, model, playColor, onClose, onShow, openEpisode, layout, split, youTubeEmbed,
            Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding).clipToBounds())
    }
}

@Composable
private fun PlayerContent(episode: Episode, state: BrinkState, model: BrinkViewModel, playColor: Color, onClose: () -> Unit, onShow: (String) -> Unit,
    openEpisode: (String) -> Unit, layout: BrinkPlayerLayout, split: BrinkFoldSplit?,
    youTubeEmbed: (@Composable (Modifier) -> Unit)?, modifier: Modifier) {
    val haptic = LocalBrinkHaptic.current
    val coverTop = LocalBrinkCoverTop.current
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val castAvailable = remember(context) { BrinkCast.initialize(context) }
    val show = state.shows.find { it.id == episode.showId }
    val chapterArtwork = rememberPlayerChapterArtworkUrl(episode, state)
    val displayedArtwork = remember(episode, chapterArtwork) { chapterArtwork?.let { episode.copy(artworkUrl = it) } ?: episode }
    val separateShowArtwork = !BrinkArtworkIdentity.same(displayedArtwork, show)
    var panel by rememberSaveable(episode.id) { mutableStateOf<String?>(null) }
    var transcriptVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    val readingPane = layout == BrinkPlayerLayout.ReadingPane || layout == BrinkPlayerLayout.Book
    // A YouTube episode lays out like a video podcast, with YouTube's embed in the artwork slot.
    val showVideo = youTubeEmbed != null ||
        (state.current?.id == episode.id && state.videoWidth > 0 && state.videoHeight > 0 && !state.playbackSettings.videoAsAudio)
    var inlineNotes by rememberSaveable(episode.id) { mutableStateOf(false) }
    var notesSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    androidx.activity.compose.BackHandler(enabled = inlineNotes || transcriptVisible) {
        if (transcriptVisible) transcriptVisible = false else inlineNotes = false
    }
    fun openNotes() {
        when {
            inlineNotes -> inlineNotes = false
            layout != BrinkPlayerLayout.Stacked || showVideo -> notesSheet = true
            else -> { transcriptVisible = false; inlineNotes = true }
        }
    }
    var chaptersVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    var bookmarksVisible by rememberSaveable(episode.id) { mutableStateOf(false) }
    val hasBookmarks = remember(episode.id, state.bookmarks) { state.bookmarks.any { it.episodeId == episode.id } }
    val transcriptShortcutAvailable = BrinkPlayerFeatureAvailability.transcript(episode, state)
    val chaptersAvailable = BrinkPlayerFeatureAvailability.chapters(episode, state)
    LaunchedEffect(episode.id, chaptersAvailable) {
        if (!chaptersAvailable) chaptersVisible = false
    }
    var seekPosition by remember(episode.id) { mutableStateOf<Float?>(null) }
    var lastSeekStep by remember(episode.id) { mutableStateOf<Long?>(null) }
    val chapterSource = if (state.chaptersEpisodeId == episode.id) state.chapters else episode.chapters
    val chapterBreaks = remember(chapterSource, state.durationMs) { brinkChapterBreaks(chapterSource, state.durationMs) }
    val progressGapColor = MaterialTheme.colorScheme.background
    val progressAccent = MaterialTheme.colorScheme.primary
    val controlColors = remember(progressGapColor, progressAccent) { brinkPlayerControlColors(progressGapColor, progressAccent) }
    // An on shortcut (liked, sleep timer, transcript) wears the play/pause colour and ink.
    val selectedShortcutTones = remember(playColor) { BrinkPlayerButtonPalette(playColor, brinkPlayerPlayInk(playColor)) }
    val download = state.downloads[episode.id]
    var shelfSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    var editShortcuts by rememberSaveable(episode.id) { mutableStateOf(false) }
    var afterShelfDismiss by remember(episode.id) { mutableStateOf<(() -> Unit)?>(null) }
    var speedMenu by rememberSaveable(episode.id) { mutableStateOf(false) }
    var sleepMenu by rememberSaveable(episode.id) { mutableStateOf(false) }
    val shortcutPrefs = remember(context) {
        context.applicationContext.getSharedPreferences("brink-player-shortcuts", android.content.Context.MODE_PRIVATE)
    }
    var shortcutOrder by remember(shortcutPrefs) {
        mutableStateOf(BrinkPlayerShortcutOrder.decode(shortcutPrefs.getString("order", null)))
    }
    fun saveShortcuts(order: List<BrinkPlayerButton>) {
        if (shortcutOrder == order) return
        shortcutOrder = order
        shortcutPrefs.edit().putString("order", BrinkOrderedChoices.encode(order)).apply()
    }
    var openEpisodeActions by remember(episode.id) { mutableStateOf(false) }
    val canOpenEpisodeActions = state.loaded && state.connected && !state.restoring && !state.loadFailed && !state.bulkWorking
    val remote = episode.audio.startsWith("https://")
    val downloadable = remote && BrinkPublisherVideo.canDownload(episode)
    val shareAvailable = episode.link.startsWith("https://") || remote
    var shareSheet by rememberSaveable(episode.id) { mutableStateOf(false) }
    var playbackHelp by rememberSaveable(episode.id) { mutableStateOf(false) }
    if (playbackHelp) BrinkPlaybackHelpSheet(state, model) { playbackHelp = false }
    fun shareEpisode() { shareSheet = true }
    if (shareSheet) BrinkShareSheet(episode, state, model) { shareSheet = false }
    // The playing episode's copy can't be removed while it plays; "Remove download" here was always refused.
    val keptForPlayback = download?.status == android.app.DownloadManager.STATUS_SUCCESSFUL && state.current?.id == episode.id
    fun shelfAvailable(shortcut: BrinkShelfItem): Boolean = when (shortcut) {
        BrinkShelfItem.Chapters -> chaptersAvailable
        BrinkShelfItem.Download -> downloadable && !keptForPlayback
        BrinkShelfItem.Share -> shareAvailable
        BrinkShelfItem.MarkPlayed -> state.current?.id == episode.id && state.connected
        else -> true
    }
    val upNextLabel = stringResource(R.string.brink_ui_up_next_f9730e)
    fun downloadLabel() = when (download?.status) {
        android.app.DownloadManager.STATUS_SUCCESSFUL -> if (keptForPlayback) "Downloaded" else "Remove download"
        android.app.DownloadManager.STATUS_RUNNING, android.app.DownloadManager.STATUS_PENDING, android.app.DownloadManager.STATUS_PAUSED -> "Cancel download"
        else -> "Download"
    }
    fun shelfLabel(shortcut: BrinkShelfItem): String = when (shortcut) {
        BrinkShelfItem.Like -> brinkUiLabel(context, if (episode.id in state.liked) "Liked" else "Like")
        BrinkShelfItem.UpNext -> "$upNextLabel · ${state.queue.size}"
        BrinkShelfItem.Download -> brinkUiLabel(context, downloadLabel())
        else -> brinkUiLabel(context, shortcut.label)
    }
    fun shelfIcon(shortcut: BrinkShelfItem): androidx.compose.ui.graphics.vector.ImageVector? = when (shortcut) {
        BrinkShelfItem.Like -> if (episode.id in state.liked) Icons.Default.Favorite else Icons.Default.FavoriteBorder
        BrinkShelfItem.Bookmark -> if (hasBookmarks) Icons.Default.Bookmark else Icons.Default.BookmarkBorder
        BrinkShelfItem.Transcript -> Icons.Default.Subtitles
        BrinkShelfItem.Chapters -> Icons.Default.Segment
        BrinkShelfItem.UpNext -> Icons.Default.QueueMusic
        BrinkShelfItem.Notes -> Icons.Default.Notes
        BrinkShelfItem.Download -> if (download?.status == android.app.DownloadManager.STATUS_SUCCESSFUL)
            Icons.Default.Check else Icons.Default.Download
        BrinkShelfItem.Share -> Icons.Default.Share
        BrinkShelfItem.Show -> Icons.Default.Podcasts
        BrinkShelfItem.MarkPlayed -> Icons.Default.CheckCircle
    }
    fun runShelf(shortcut: BrinkShelfItem) {
        when (shortcut) {
            BrinkShelfItem.Like -> model.like(episode.id)
            BrinkShelfItem.Bookmark -> bookmarksVisible = true
            BrinkShelfItem.Transcript -> {
                inlineNotes = false
                transcriptVisible = !transcriptVisible
            }
            BrinkShelfItem.Chapters -> chaptersVisible = true
            BrinkShelfItem.UpNext -> panel = "Up Next"
            BrinkShelfItem.Notes -> openNotes()
            BrinkShelfItem.Download -> if (download == null || download.status == android.app.DownloadManager.STATUS_FAILED) model.download(episode) else model.removeDownload(episode.id)
            BrinkShelfItem.Share -> shareEpisode()
            BrinkShelfItem.Show -> onShow(episode.showId)
            BrinkShelfItem.MarkPlayed -> model.markCurrentPlayed()
        }
    }
    fun shelfAction(button: BrinkPlayerButton): BrinkShelfItem? = when (button) {
        BrinkPlayerButton.Like -> BrinkShelfItem.Like
        BrinkPlayerButton.Bookmark -> BrinkShelfItem.Bookmark
        BrinkPlayerButton.Share -> BrinkShelfItem.Share
        BrinkPlayerButton.Transcript -> BrinkShelfItem.Transcript
        BrinkPlayerButton.Chapters -> BrinkShelfItem.Chapters
        BrinkPlayerButton.Download -> BrinkShelfItem.Download
        BrinkPlayerButton.Show -> BrinkShelfItem.Show
        else -> null
    }
    fun shortcutAvailable(button: BrinkPlayerButton) = when (button) {
        BrinkPlayerButton.Transcript -> transcriptShortcutAvailable
        else -> shelfAction(button)?.let(::shelfAvailable) ?: true
    }
    fun shortcutLabel(button: BrinkPlayerButton, live: Boolean = false): String = when (button) {
        BrinkPlayerButton.Bookmark -> context.getString(R.string.brink_ui_bookmarks_96316f)
        BrinkPlayerButton.Speed -> if (live) brinkPlaybackSpeedLabel(state.speed) else context.getString(R.string.brink_ui_playback_speed_afec2b)
        BrinkPlayerButton.Sleep -> context.getString(if (live && state.sleepTimer.active)
            R.string.brink_ui_sleep_timer_active_0540e4 else R.string.brink_ui_sleep_timer_e90613)
        BrinkPlayerButton.Transcript -> if (live && transcriptVisible) context.getString(R.string.brink_ui_hide_transcript_53025e)
            else context.getString(R.string.brink_ui_transcript_721164)
        else -> shelfAction(button)?.let { if (live) shelfLabel(it) else brinkUiLabel(context, it.label) }.orEmpty()
    }
    fun shortcutIcon(button: BrinkPlayerButton) = when (button) {
        BrinkPlayerButton.Speed -> Icons.Default.Speed
        BrinkPlayerButton.Sleep -> if (state.sleepTimer.active) Icons.Default.Bedtime else Icons.Default.BedtimeOff
        else -> shelfAction(button)?.let(::shelfIcon)
    }
    fun runShortcut(button: BrinkPlayerButton) {
        when (button) {
            BrinkPlayerButton.Speed -> speedMenu = true
            BrinkPlayerButton.Sleep -> sleepMenu = true
            else -> shelfAction(button)?.let(::runShelf)
        }
    }
    // Use the same sheet for More and its editor, and open episode actions only after it closes.
    if (shelfSheet) MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        val customizeTitle = stringResource(R.string.brink_ui_player_shortcuts_f57ad9)
        val back: (() -> Unit)? = if (editShortcuts) ({ editShortcuts = false }) else null
        BrinkPlaybackModalSheet(
            title = if (editShortcuts) customizeTitle else stringResource(R.string.brink_ui_more_d47d7c),
            onDismiss = {
                shelfSheet = false
                editShortcuts = false
                val action = afterShelfDismiss
                afterShelfDismiss = null
                action?.invoke()
            },
            centeredTitle = editShortcuts,
            onBack = back,
        ) { dismiss ->
            fun afterClose(action: () -> Unit) {
                afterShelfDismiss = action
                dismiss()
            }
            if (editShortcuts) {
                item("shortcut-editor") {
                    val choices = shortcutOrder + BrinkPlayerShortcutOrder.choices.filterNot { it in shortcutOrder }
                    BrinkSettingsSection(customizeTitle, stringResource(R.string.brink_ui_choose_shortcuts_and_their_order_others_stay_under_b336ca)) {
                        choices.forEach { button ->
                            key(button) {
                                val index = shortcutOrder.indexOf(button)
                                val label = shortcutLabel(button)
                                ListItem(headlineContent = { Text(label) },
                                    leadingContent = { shortcutIcon(button)?.let { Icon(it, null) } },
                                    trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) {
                                        if (index >= 0) {
                                            IconButton(onClick = { saveShortcuts(BrinkOrderedChoices.move(shortcutOrder, button, -1)) },
                                                enabled = index > 0, shapes = IconButtonDefaults.shapes()) {
                                                Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.brink_player_move_earlier, label))
                                            }
                                            IconButton(onClick = { saveShortcuts(BrinkOrderedChoices.move(shortcutOrder, button, 1)) },
                                                enabled = index < shortcutOrder.lastIndex, shapes = IconButtonDefaults.shapes()) {
                                                Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.brink_player_move_later, label))
                                            }
                                        }
                                        Switch(checked = index >= 0, onCheckedChange = { on ->
                                            feedback(BrinkHaptic.Selection)
                                            saveShortcuts(BrinkPlayerShortcutOrder.toggle(shortcutOrder, button, on))
                                        }, modifier = Modifier.semantics { contentDescription = label })
                                    } },
                                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                            }
                        }
                    }
                }
                item("shortcut-reset") {
                    TextButton(onClick = { saveShortcuts(BrinkPlayerShortcutOrder.defaults) }, shapes = ButtonDefaults.shapes()) {
                        Text(stringResource(R.string.brink_ui_reset_to_default_bc5b45))
                    }
                }
            } else {
                val primary = setOf(BrinkShelfItem.Like, BrinkShelfItem.Bookmark, BrinkShelfItem.Transcript, BrinkShelfItem.UpNext, BrinkShelfItem.Notes)
                val shown = state.playbackSettings.shelf.filterNot { it in primary }
                val hidden = BrinkShelfItem.entries.filterNot { it in primary || it in shown }
                val extra = (shown + hidden).filter(::shelfAvailable)
                item("more-actions") { BrinkSettingsSection(stringResource(R.string.brink_ui_more_actions_f8d46c)) {
                    BrinkSettingsAction(customizeTitle, "", Icons.Default.Tune) { editShortcuts = true }
                    BrinkSettingsAction(stringResource(R.string.brink_ui_episode_actions_5fdaa4), "", Icons.Default.MoreHoriz, enabled = canOpenEpisodeActions) {
                        afterClose { openEpisodeActions = canOpenEpisodeActions }
                    }
                    BrinkPlayerShortcutOrder.defaults.filter { it != BrinkPlayerButton.Share && shortcutAvailable(it) }.forEach { button ->
                        BrinkSettingsAction(shortcutLabel(button, live = button != BrinkPlayerButton.Speed), "", shortcutIcon(button) ?: Icons.Default.MoreHoriz) {
                            afterClose { runShortcut(button) }
                        }
                    }
                    extra.forEach { shortcut ->
                        BrinkSettingsAction(shelfLabel(shortcut), "", shelfIcon(shortcut) ?: Icons.Default.MoreHoriz) {
                            feedback(BrinkHaptic.Press); afterClose { runShelf(shortcut) }
                        }
                    }
                } }
                item("more-prioritize") { BrinkSettingsSection(stringResource(R.string.brink_player_prioritize_more_actions), stringResource(R.string.brink_player_prioritize_more_actions_hint)) {
                    (shown + hidden).forEach { shortcut ->
                        val visible = shortcut in shown
                        val label = brinkUiLabel(shortcut.label)
                        val prioritizeLabel = stringResource(R.string.brink_player_move_to_top_of_more, label)
                        ListItem(headlineContent = { Text(label) },
                            leadingContent = { shelfIcon(shortcut)?.let { Icon(it, null) } },
                            trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) {
                                if (visible) {
                                    IconButton(onClick = { model.updatePlaybackSettings { it.copy(shelf = BrinkOrderedChoices.move(it.shelf, shortcut, -1)) } },
                                        enabled = shown.indexOf(shortcut) > 0,
                                        shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.KeyboardArrowUp, stringResource(R.string.brink_player_move_earlier, label)) }
                                    IconButton(onClick = { model.updatePlaybackSettings { it.copy(shelf = BrinkOrderedChoices.move(it.shelf, shortcut, 1)) } },
                                        enabled = shown.indexOf(shortcut) < shown.lastIndex,
                                        shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.KeyboardArrowDown, stringResource(R.string.brink_player_move_later, label)) }
                                }
                                Switch(checked = visible, onCheckedChange = { on -> feedback(BrinkHaptic.Selection)
                                    model.updatePlaybackSettings { it.copy(shelf = if (on) (it.shelf - shortcut) + shortcut else it.shelf - shortcut) } },
                                    modifier = Modifier.semantics { contentDescription = prioritizeLabel })
                            } },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
                    }
                } }
                item("more-reset") { TextButton(onClick = { model.updatePlaybackSettings { it.copy(shelf = BrinkShelfItem.defaultOrder) } }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_reset_to_default_bc5b45)) } }
            }
        }
    }
    if (speedMenu) CompositionLocalProvider(LocalBrinkPlayerSelectedTones provides selectedShortcutTones) {
        BrinkPlaybackSettingsSheet(global = state.playbackSettings, showId = episode.showId, showTitle = episode.showTitle,
            showPreferences = state.showPreferences[episode.showId] ?: BrinkShowPreferences(),
            enabled = state.loaded && !state.restoring && !state.loadFailed,
            onApply = model::applyPlaybackSettings, onDismiss = { speedMenu = false })
    }
    if (sleepMenu) BrinkPlayerBedtimeSheet(state, model) { sleepMenu = false }
    val hasChapters = hasPlayerChapters(episode, state)
    if (!hasChapters) BrinkPlayerChapterLoader(episode, state, model)
    BoxWithConstraints(modifier) {
        val viewportHeight = maxHeight
        val compact = layout == BrinkPlayerLayout.CompactLandscape || layout == BrinkPlayerLayout.Tabletop ||
            (layout == BrinkPlayerLayout.Book && maxHeight < 540.dp)
        val stacked = layout == BrinkPlayerLayout.Stacked
        val stackedAudio = stacked && !showVideo
        val chapterInControls = stackedAudio && hasChapters
        // Move space from below the transport to above the scrubber without growing the stack.
        val scrubberOffset = if (chapterInControls) BrinkSpacing.space100 else 0.dp
        val transportOffset = when {
            stackedAudio -> BrinkSpacing.space200
            stacked -> BrinkSpacing.space100
            else -> 0.dp
        }
        val chapterControlsLift = when {
            chapterInControls -> BrinkSpacing.space300
            stacked && hasChapters -> BrinkSpacing.space200
            else -> 0.dp
        }
        val spacing = brinkPlayerVerticalSpacing(compact, showVideo)
        val shortcutBottomGap = (if (compact) BrinkSpacing.space50 else BrinkSpacing.space100) +
            (if (hasChapters) BrinkSpacing.space100 else 0.dp) +
            (if (stackedAudio) BrinkSpacing.space100 else 0.dp) + scrubberOffset
        val paneArtworkLimit = when (layout) {
            BrinkPlayerLayout.ReadingPane, BrinkPlayerLayout.Book -> {
                val paneWidth = split?.second?.dp ?: minOf(maxWidth, 1200.dp) / 2
                minOf(paneWidth - BrinkSpacing.space200 * 2, maxHeight - 365.dp).coerceIn(100.dp, 400.dp)
            }
            BrinkPlayerLayout.Tabletop -> ((split?.first?.dp ?: maxHeight) - 100.dp).coerceIn(96.dp, 320.dp)
            BrinkPlayerLayout.CompactLandscape -> minOf(208.dp, maxHeight * .70f)
            BrinkPlayerLayout.Stacked -> maxWidth
        }
        val shortcuts = BrinkPlayerShortcutOrder.visible(shortcutOrder, ::shortcutAvailable)
        val controls: @Composable () -> Unit = {
            val seekState = rememberSliderState()
            // Before the player is prepared (after a relaunch or an update) its duration is 0; the feed's length keeps the
            // bar and the time left meaningful instead of a full bar and "−0:00".
            val knownDuration = state.durationMs.takeIf { it > 0 } ?: state.current?.durationSeconds?.times(1_000L) ?: 0L
            val duration = knownDuration.coerceAtLeast(1).toFloat()
            val livePosition = LocalBrinkPlaybackPosition.current
            val latestDuration by rememberUpdatedState(duration)
            // Push ticks straight into the slider instead of recomposing the whole control column.
            LaunchedEffect(seekState, livePosition) {
                snapshotFlow { ((seekPosition ?: livePosition.value.toFloat()) / latestDuration).coerceIn(0f, 1f) }
                    .collect { seekState.value = it }
            }
            Column(Modifier.fillMaxWidth().padding(top = BrinkSpacing.space100),
                horizontalAlignment = Alignment.CenterHorizontally) {
                if (chapterInControls && !inlineNotes && !transcriptVisible) {
                    BrinkChapterNavigation(episode, state, model, controlColors,
                        Modifier.widthIn(max = 640.dp).padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                            bottom = BrinkSpacing.space200))
                }
                state.playbackError?.let { problem ->
                    BoxWithConstraints(Modifier.widthIn(max = 640.dp).fillMaxWidth()
                        .padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space100)) {
                        val errorActions: @Composable () -> Unit = {
                            TextButton(onClick = { feedback(BrinkHaptic.Press); playbackHelp = true }, shapes = ButtonDefaults.shapes()) {
                                Text(stringResource(R.string.brink_ui_help_b79cac))
                            }
                            FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); model.retryPlayback() },
                                shapes = ButtonDefaults.shapes(), enabled = state.connected,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = controlColors.secondary.fill, contentColor = controlColors.secondary.ink),
                            ) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                        }
                        if (maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.4f) {
                            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                                Text(problem, style = MaterialTheme.typography.bodySmall)
                                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100, Alignment.End)) {
                                    errorActions()
                                }
                            }
                        } else Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            Text(problem, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                            errorActions()
                        }
                    }
                }
                BrinkPlayerControls(state, model, controlColors.secondary, playColor, compact = compact,
                    transportOffset = transportOffset, openEpisodeActions = openEpisodeActions,
                    onEpisodeActionsRequestConsumed = { openEpisodeActions = false }, scrubber = {
                        Column(Modifier.widthIn(max = 640.dp).fillMaxWidth().padding(horizontal = BrinkSpacing.space200)) {
                            val playbackPositionLabel = stringResource(R.string.brink_player_position)
                            Slider(state = seekState,
                                onValueChange = { value ->
                                    seekState.value = value
                                    val position = value * duration
                                    val step = brinkSeekTickStep(value, chapterBreaks)
                                    // The first event is the drag start; a tick on it would cut that haptic short.
                                    if (seekPosition == null) feedback(BrinkHaptic.DragStart)
                                    else if (lastSeekStep != step) feedback(BrinkHaptic.SliderTick)
                                    lastSeekStep = step
                                    seekPosition = position
                                }, onValueChangeFinished = {
                                    seekPosition?.let { model.seek(it.toLong()) }; seekPosition = null; lastSeekStep = null
                                    feedback(BrinkHaptic.DragEnd)
                                }, enabled = state.durationMs > 0,
                                colors = SliderDefaults.colors(thumbColor = controlColors.progress),
                                track = { slider ->
                                    val waveActive = rememberBrinkPlayerWaveActive(
                                        playing = state.playing && !state.buffering && state.playbackError == null &&
                                            state.durationMs > 0,
                                        scrubbing = slider.isDragging || seekPosition != null,
                                    )
                                    val trackModifier = Modifier.fillMaxWidth().height(12.dp).clearAndSetSemantics { }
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
                                        }
                                    // Reset only the drawing node so a quick play/pause or drag can't leave an old wave behind.
                                    key(waveActive) {
                                        LinearWavyProgressIndicator(progress = { slider.value.coerceIn(0f, 1f) },
                                            modifier = trackModifier, color = controlColors.progress, trackColor = controlColors.track,
                                            gapSize = 0.dp, stopSize = 0.dp, amplitude = { if (waveActive) 1f else 0f },
                                            waveSpeed = if (waveActive) WavyProgressIndicatorDefaults.LinearDeterminateWavelength else 0.dp)
                                    }
                                }, modifier = Modifier.fillMaxWidth().semantics { contentDescription = playbackPositionLabel })
                            PlayerTimeLabels(seekPosition?.toLong(), knownDuration, state.speed, state.playbackSettings)
                        }
                    }, shortcuts = {
                    if (shortcuts.isNotEmpty()) LazyRow(
                        Modifier.fillMaxWidth().padding(bottom = shortcutBottomGap),
                        contentPadding = PaddingValues(horizontal = BrinkSpacing.space200),
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                    ) {
                        items(shortcuts, key = { it.name }) { button ->
                            val label = shortcutLabel(button, live = true)
                            val icon = shortcutIcon(button)
                            val speedDescription = if (button == BrinkPlayerButton.Speed) {
                                stringResource(R.string.brink_player_speed_description, state.speed)
                            } else null
                            // Shortcuts with an on state are toggle buttons; the rest are plain actions.
                            val checked = when (button) {
                                BrinkPlayerButton.Like -> episode.id in state.liked
                                BrinkPlayerButton.Sleep -> state.sleepTimer.active
                                BrinkPlayerButton.Transcript -> transcriptVisible
                                else -> null
                            }
                            BrinkPlayerShortcutPill(
                                label = brinkUiLabel(label),
                                icon = icon,
                                tones = controlColors.secondary,
                                selectedTones = selectedShortcutTones,
                                checked = checked,
                                // The sleep shortcut opens its sheet rather than switching anything itself.
                                toggleHaptics = button != BrinkPlayerButton.Sleep,
                                onClick = { runShortcut(button) },
                                modifier = if (speedDescription != null) Modifier.semantics {
                                    contentDescription = speedDescription
                                } else Modifier,
                            )
                        }
                    }
                    }, reachableActions = {
                        if (stacked && !transcriptVisible) BoxWithConstraints(
                            Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200).padding(top = BrinkSpacing.space50),
                            contentAlignment = Alignment.Center,
                        ) {
                            val groupWidth = maxWidth.coerceIn(232.dp, 320.dp)
                            val host = if (maxWidth < groupWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                            Box(host) {
                                BrinkPlayerNavigationGroup(groupWidth, controlColors.secondary, BrinkPlayerButtonLayout.reachableActions,
                                    close = onClose, notesVisible = inlineNotes, notes = { haptic(false); openNotes() },
                                    queue = { haptic(false); panel = "Up Next" }, more = { haptic(false); shelfSheet = true })
                            }
                        }
                    })
            }
        }
        val currentControls by rememberUpdatedState(controls)
        val playerControls = remember { movableContentOf { currentControls() } }
        val artworkDetails: @Composable (Modifier, PaddingValues) -> Unit = { modifier, insets ->
            if (!readingPane && transcriptVisible) BrinkPlayerTranscript(episode, state, model, modifier.padding(top = insets.calculateTopPadding(), bottom = insets.calculateBottomPadding()))
            else BoxWithConstraints(modifier) {
                val artworkLimit = if (stacked) brinkStackedArtworkHeight(maxWidth.value, maxHeight.value - spacing.artworkTrimDp,
                    LocalDensity.current.fontScale, titleInArtwork = !chapterInControls).dp
                // Side-by-side panes: leave room for the show label and a two-line title under the artwork.
                else if (readingPane) minOf(paneArtworkLimit, maxHeight - (96f * LocalDensity.current.fontScale + 56f).dp).coerceAtLeast(100.dp)
                else paneArtworkLimit
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = insets.calculateTopPadding() + BrinkPlayerButtonLayout.extraArtworkTopSpacing(compact, showVideo).dp,
                bottom = insets.calculateBottomPadding() + BrinkSpacing.space200),
                horizontalAlignment = Alignment.CenterHorizontally,
                // A YouTube video sits in the middle of the space above the controls rather than at its top.
                verticalArrangement = Arrangement.spacedBy(if (hasChapters) BrinkSpacing.space50 else spacing.titleGapDp.dp,
                    if (youTubeEmbed != null) Alignment.CenterVertically else Alignment.Top)) {
                item(key = "artwork") {
                    if (youTubeEmbed != null) youTubeEmbed(if (compact) Modifier.widthIn(max = 320.dp) else Modifier)
                    else if (showVideo) BrinkVideoSurface(state, model, compact)
                    else PlayerArtwork(displayedArtwork, artworkLimit, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player), edgeToEdge = stacked) { onShow(episode.showId) }
                }
                if (!chapterInControls) item(key = "title") {
                    Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                        if (hasChapters) BrinkChapterNavigation(episode, state, model, controlColors)
                        else {
                            val distinctShowTitle = episode.showTitle.takeUnless { it.equals(episode.title, ignoreCase = true) }.orEmpty()
                            if (distinctShowTitle.isNotBlank()) Box(
                                Modifier.clickable(role = Role.Button) { onShow(episode.showId) }
                                    .heightIn(min = 40.dp).padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                                        top = BrinkSpacing.space100, bottom = BrinkSpacing.space50),
                                contentAlignment = Alignment.BottomCenter,
                            ) {
                                Text(distinctShowTitle, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            BrinkChangingText(episode.title,
                                style = MaterialTheme.typography.titleLargeEmphasized.copy(textAlign = TextAlign.Center),
                                alignment = Alignment.Center, maxLines = 2)
                        }
                    }
                }
            }
            }
        }
        val notesDirection = BrinkNavDirection.Forward.physicalSign(LocalLayoutDirection.current == LayoutDirection.Rtl)
        val notesMotion = MaterialTheme.motionScheme.defaultSpatialSpec<IntOffset>()
        val notesFade = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
        val notesTransition = updateTransition(inlineNotes, label = "Episode info")
        val notesProgress by notesTransition.animateFloat(transitionSpec = { notesFade }, label = "Episode info header") {
            if (it) 1f else 0f
        }
        val details: @Composable (Modifier, PaddingValues) -> Unit = { modifier, insets ->
            notesTransition.AnimatedContent(modifier = modifier.clipToBounds(), transitionSpec = {
                val direction = if (targetState) -notesDirection else notesDirection
                (slideInHorizontally(notesMotion) { it * direction } + fadeIn(notesFade)) togetherWith
                    (slideOutHorizontally(notesMotion) { -it * direction } + fadeOut(notesFade))
            }) { info ->
                if (!info) artworkDetails(Modifier.fillMaxSize(), insets)
                else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = BrinkSpacing.space300, end = BrinkSpacing.space300,
                    top = insets.calculateTopPadding() + BrinkSpacing.space200, bottom = insets.calculateBottomPadding() + BrinkSpacing.space300),
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    item(key = "notes-title") { Text(episode.title, style = MaterialTheme.typography.headlineSmallEmphasized) }
                    if (!notesTransition.isRunning && notesTransition.currentState) item(key = "notes-body") {
                        BrinkShowNotes(episode, model::seek)
                    }
                }
            }
        }
        val playerBackground = MaterialTheme.colorScheme.background
        val artworkChrome = if (!stacked || transcriptVisible) playerBackground else coverTop ?: playerBackground
        val horizontalInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
        val controlsScroll = rememberScrollState()
        val controlsBottomClearance = (if (compact) BrinkSpacing.space300 else BrinkSpacing.space400 + BrinkSpacing.space100) -
            transportOffset + chapterControlsLift - scrubberOffset
        Scaffold(containerColor = playerBackground, contentWindowInsets = WindowInsets(0, 0, 0, 0),
            topBar = {
                val chrome = lerp(artworkChrome, playerBackground, notesProgress.coerceIn(0f, 1f))
                val topPalette = remember(chrome) { brinkPlayerButtonPalette(chrome) }
                val darkStatusIcons = BrinkArtworkTones.ink(chrome) == Color.Black
                val view = LocalView.current
                DisposableEffect(view, playerBackground, darkStatusIcons) {
                    brinkHostWindow(view)?.let { window ->
                        WindowCompat.getInsetsController(window, view).isAppearanceLightStatusBars = darkStatusIcons
                    }
                    onDispose { }
                }
                val bookInset = if (layout == BrinkPlayerLayout.Book && split != null) PaddingValues(start = (split.first + split.gap).dp) else PaddingValues(0.dp)
                BoxWithConstraints(Modifier.fillMaxWidth().background(chrome).padding(bookInset).consumeWindowInsets(bookInset)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    .padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50), contentAlignment = Alignment.Center) {
                    if (transcriptVisible) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            PlayerDockIcon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_hide_transcript_53025e), topPalette) {
                                haptic(false); transcriptVisible = false
                            }
                            Row(Modifier.weight(1f, fill = false).clickable(role = Role.Button) { haptic(false); onShow(episode.showId) },
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                if (separateShowArtwork && show != null) Cover(show.artwork, artworkUrl = show.artworkUrl, size = 32.dp)
                                Text(episode.showTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    } else {
                        val group = remember(castAvailable, stacked) {
                            BrinkPlayerButtonLayout.top(castAvailable, moveActionsDown = stacked)
                        }
                        val targetWidth = if (stacked) 48.dp * group.size + BrinkSpacing.space25 * (group.size - 1)
                            else maxWidth.coerceIn(296.dp, 432.dp)
                        val host = if (maxWidth < targetWidth) Modifier.horizontalScroll(rememberScrollState()) else Modifier
                        Box(if (stacked) host.align(Alignment.CenterStart) else host) {
                            BrinkPlayerNavigationGroup(targetWidth, topPalette, group,
                                close = { haptic(false); onClose() },
                                notesVisible = inlineNotes, notes = { haptic(false); openNotes() },
                                queue = { haptic(false); panel = "Up Next" },
                                more = { haptic(false); shelfSheet = true })
                        }
                    }
                }
            }, bottomBar = {
                if (stacked) Box(Modifier.fillMaxWidth().windowInsetsPadding(horizontalInsets).navigationBarsPadding()
                    .padding(bottom = controlsBottomClearance), contentAlignment = Alignment.BottomCenter) {
                    Box(Modifier.fillMaxWidth().heightIn(max = viewportHeight * .72f).verticalScroll(controlsScroll)) { playerControls() }
                }
            }) { padding ->
            when (layout) {
                BrinkPlayerLayout.ReadingPane, BrinkPlayerLayout.Book -> {
                    val playback: @Composable (Modifier) -> Unit = { pane ->
                        BoxWithConstraints(pane.fillMaxHeight().padding(top = padding.calculateTopPadding())
                            .navigationBarsPadding().padding(bottom = controlsBottomClearance)) {
                            val controlsHeight = maxHeight * .63f
                            Column(Modifier.fillMaxSize()) {
                                details(Modifier.fillMaxWidth().weight(1f), PaddingValues(0.dp))
                                Box(Modifier.fillMaxWidth().heightIn(max = controlsHeight).verticalScroll(controlsScroll)) { playerControls() }
                            }
                        }
                    }
                    val reading: @Composable (Modifier) -> Unit = { pane ->
                        val readingModifier = pane.fillMaxHeight().background(MaterialTheme.colorScheme.surfaceContainerLow)
                            .padding(top = padding.calculateTopPadding()).navigationBarsPadding().clipToBounds()
                        if (transcriptVisible) BrinkPlayerTranscript(episode, state, model, modifier = readingModifier)
                        else LazyColumn(readingModifier, contentPadding = PaddingValues(BrinkSpacing.space300),
                            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                            item { Text(stringResource(R.string.brink_player_episode_notes), style = MaterialTheme.typography.titleLargeEmphasized) }
                            item { BrinkShowNotes(episode, model::seek) }
                        }
                    }
                    if (layout == BrinkPlayerLayout.Book && split != null) Row(Modifier.fillMaxSize()) {
                        reading(Modifier.width(split.first.dp).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start)))
                        Spacer(Modifier.width(split.gap.dp))
                        playback(Modifier.weight(1f).windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.End)))
                    } else Box(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets), contentAlignment = Alignment.TopCenter) {
                        Row(Modifier.widthIn(max = 1200.dp).fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                            playback(Modifier.weight(1f))
                            reading(Modifier.weight(1f))
                        }
                    }
                }
                BrinkPlayerLayout.Tabletop -> if (split != null) Column(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets)) {
                    Box(Modifier.fillMaxWidth().height(split.first.dp).clipToBounds()) { details(Modifier.fillMaxSize(), padding) }
                    Spacer(Modifier.height(split.gap.dp))
                    Box(Modifier.weight(1f).fillMaxWidth().navigationBarsPadding(), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxWidth().verticalScroll(controlsScroll)) { playerControls() }
                    }
                }
                BrinkPlayerLayout.CompactLandscape -> Row(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f).fillMaxHeight().navigationBarsPadding()) { details(Modifier.fillMaxSize(), padding) }
                    Box(Modifier.weight(1f).fillMaxHeight().padding(top = padding.calculateTopPadding()).navigationBarsPadding(), contentAlignment = Alignment.Center) {
                        Box(Modifier.fillMaxWidth().verticalScroll(controlsScroll)) { playerControls() }
                    }
                }
                BrinkPlayerLayout.Stacked -> Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)
                    .windowInsetsPadding(horizontalInsets).clipToBounds(), contentAlignment = Alignment.TopCenter) {
                    details(Modifier.brinkReadableWidth(640.dp), PaddingValues(0.dp))
                }
            }
        }
    }
    if (bookmarksVisible) BrinkPlayerBookmarkSheet(episode, state, model, onDismiss = { bookmarksVisible = false })
    if (chaptersVisible) BrinkPlayerChapterSheet(episode, state, model, onDismiss = { chaptersVisible = false })
    if (notesSheet) {
        MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
            BrinkPlaybackModalSheet(brinkUiLabel("Episode info"), { notesSheet = false }) { _ ->
                item(key = "title") {
                    Text(episode.title, style = MaterialTheme.typography.headlineSmallEmphasized, modifier = Modifier.padding(bottom = BrinkSpacing.space200))
                }
                item(key = "notes") { BrinkShowNotes(episode, model::seek) }
            }
        }
    }
    if (panel == "Up Next") MaterialTheme(colorScheme = monochromeColors((BRINK_DARK_MODE_AVAILABLE && state.librarySettings.darkUpNext) || LocalBrinkDarkTheme.current)) {
        var afterDismiss by remember { mutableStateOf<(() -> Unit)?>(null) }
        BrinkSheet(onDismiss = {
            val action = afterDismiss
            panel = null
            action?.invoke()
        }, allowPartialExpansion = true) { dismiss ->
            val folded = LocalBrinkFoldingFeature.current != null
            Box(Modifier.fillMaxWidth().fillMaxHeight(if (folded) 1f else .9f)) {
                CompositionLocalProvider(LocalBrinkPageTopInset provides 0.dp, LocalBrinkPageBottomInset provides 0.dp) {
                    BrinkUpNext(state, model, play = { queued -> afterDismiss = { model.play(queued) }; dismiss() },
                        show = { id -> afterDismiss = { onShow(id) }; dismiss() },
                        openEpisode = { id -> afterDismiss = { openEpisode(id) }; dismiss() }, onBack = dismiss)
                }
            }
        }
    }
}

@Composable
private fun BrinkPlayerNavigationGroup(width: androidx.compose.ui.unit.Dp, tones: BrinkPlayerButtonPalette, group: List<BrinkPlayerButton>,
    close: () -> Unit, notesVisible: Boolean, notes: () -> Unit, queue: () -> Unit, more: () -> Unit) {
    // Output is the native Cast control; without Cast there is nothing to pick, so the slot is left out.
    val sources = remember(group.size) { List(group.size) { MutableInteractionSource() } }
    val closeLabel = stringResource(R.string.brink_ui_close_player_df6a15)
    val notesLabel = stringResource(if (notesVisible) R.string.brink_ui_close_show_notes_127683 else R.string.brink_ui_show_notes_448a56)
    val queueLabel = stringResource(R.string.brink_ui_up_next_f9730e)
    val castLabel = stringResource(R.string.brink_ui_cast_60745a)
    val moreLabel = stringResource(R.string.brink_ui_more_d47d7c)
    fun label(button: BrinkPlayerButton) = when (button) {
        BrinkPlayerButton.Close -> closeLabel
        BrinkPlayerButton.Notes -> notesLabel
        BrinkPlayerButton.Queue -> queueLabel
        BrinkPlayerButton.Output -> castLabel
        else -> moreLabel
    }
    fun action(button: BrinkPlayerButton): () -> Unit = when (button) {
        BrinkPlayerButton.Close -> close
        BrinkPlayerButton.Notes -> notes
        BrinkPlayerButton.Queue -> queue
        else -> more
    }
    val iconColors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = tones.fill, contentColor = tones.ink)
    val textColors = ButtonDefaults.filledTonalButtonColors(containerColor = tones.fill, contentColor = tones.ink)
    ButtonGroup(modifier = Modifier.width(width), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25), verticalAlignment = Alignment.CenterVertically) {
        group.forEachIndexed { index, button -> customItem(buttonGroupContent = {
            val interaction = sources[index]
            val (shape, pressedShape) = brinkPlayerGroupShapes(index, group.size)
            val modifier = Modifier.fillMaxWidth().height(48.dp)
            Box(Modifier.weight(if (button == BrinkPlayerButton.Queue) 2f else 1f).animateWidth(interaction, 3.dp)) {
                if (button == BrinkPlayerButton.Output) BrinkCastButton(modifier, shape, tones)
                else if (button == BrinkPlayerButton.Queue) FilledTonalButton(onClick = action(button), modifier = modifier,
                    colors = textColors, interactionSource = interaction, shapes = ButtonDefaults.shapes(shape = shape, pressedShape = pressedShape),
                    contentPadding = PaddingValues(horizontal = BrinkSpacing.space50)) {
                    Text(label(button), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                else FilledTonalIconButton(onClick = action(button), modifier = modifier, colors = iconColors,
                    interactionSource = interaction, shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = pressedShape)) {
                    val icon = when (button) {
                        BrinkPlayerButton.Close -> Icons.Default.KeyboardArrowDown
                        BrinkPlayerButton.Notes -> if (notesVisible) Icons.Default.Close else Icons.Default.Info
                        else -> Icons.Default.MoreHoriz
                    }
                    Icon(icon, label(button), Modifier.size(22.dp))
                }
            }
        }, menuContent = { menu ->
            // The top row scrolls on unusually narrow windows, so the native Cast control stays mounted and never overflows.
            if (button != BrinkPlayerButton.Output) DropdownMenuItem(text = { Text(label(button)) },
                onClick = { menu.dismiss(); action(button)() })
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
        else Modifier.padding(horizontal = BrinkSpacing.space200).widthIn(max = maximum).fillMaxWidth().aspectRatio(1f)
    Box(frame) {
        // Within one episode a chapter image change keeps the last cover up until it loads.
        key(episode.id) { Cover(episode.artwork, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player), modifier = Modifier.fillMaxSize(), size = 300.dp,
            cornerRadius = if (edgeToEdge) 0.dp else 18.dp,
            contentScale = if (edgeToEdge) androidx.compose.ui.layout.ContentScale.Crop else androidx.compose.ui.layout.ContentScale.Fit,
            fallbackArtworkUrl = fallbackArtworkUrl, onClick = onShow, label = stringResource(R.string.brink_ui_open_416b51, episode.showTitle), holdPreviousArtwork = true) }
        if (edgeToEdge) {
            val page = MaterialTheme.colorScheme.background
            val top = LocalBrinkCoverTop.current ?: page
            Box(Modifier.matchParentSize().background(Brush.verticalGradient(
                0f to top, .12f to top.copy(alpha = 0f), .89f to page.copy(alpha = 0f), 1f to page,
            )))
        }
    }
}

/** Video podcasts render through the shared session player; the surface detaches when the player closes. */
@Composable
internal fun BrinkVideoSurface(state: BrinkState, model: BrinkViewModel, compact: Boolean = false, modifier: Modifier = Modifier) {
    val videoLabel = stringResource(R.string.brink_player_episode_video)
    val ratio = (state.videoWidth.toFloat() / state.videoHeight.coerceAtLeast(1)).coerceIn(.5f, 2.5f)
    var view by remember { mutableStateOf<android.view.SurfaceView?>(null) }
    DisposableEffect(view) {
        val attached = view
        if (attached != null) model.attachVideo(attached)
        onDispose { if (attached != null) model.attachVideo(null, attached) }
    }
    Box(modifier.then(if (compact) Modifier.widthIn(max = 320.dp) else Modifier).fillMaxWidth().aspectRatio(ratio)
        .clip(RoundedCornerShape(16.dp)).background(Color.Black)
        .semantics { contentDescription = videoLabel }) {
        androidx.compose.ui.viewinterop.AndroidView(factory = { context -> android.view.SurfaceView(context).also { view = it } }, modifier = Modifier.fillMaxSize())
    }
}

/** Elapsed/remaining labels; recomposes only when the shown text changes, about once a second. */
@Composable
private fun PlayerTimeLabels(seekPositionMs: Long?, durationMs: Long, speed: Float, settings: BrinkPlaybackSettings) {
    val live = LocalBrinkPlaybackPosition.current
    val latestSeek by rememberUpdatedState(seekPositionMs)
    val labels by remember(live, durationMs, speed, settings) { derivedStateOf {
        val position = latestSeek ?: live.value
        // Elapsed stays in audio time, matching the scrubber; only the remaining label follows the setting.
        timestamp(position) to "−${timestamp(BrinkPlaybackTimeDisplay.remaining(position, durationMs, speed, settings))}"
    } }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        Text(labels.first, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall.brinkTabular())
        Text(labels.second, Modifier.weight(1f), style = MaterialTheme.typography.labelSmall.brinkTabular(), textAlign = TextAlign.End)
    }
}

/**
 * A player shortcut on the M3 Expressive small (40 dp) button tokens. One with an on state is a toggle button: it
 * morphs from a pill to a rounded square and, while on, takes [selectedTones], the play/pause button's colour.
 * Off and plain shortcuts stay on the soft artwork tones.
 */
@Composable
private fun BrinkPlayerShortcutPill(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector?,
    tones: BrinkPlayerButtonPalette, selectedTones: BrinkPlayerButtonPalette, checked: Boolean?, onClick: () -> Unit, modifier: Modifier = Modifier,
    toggleHaptics: Boolean = true) {
    val feedback = LocalBrinkFeedback.current
    val height = ButtonDefaults.MinHeight
    val padding = ButtonDefaults.contentPaddingFor(height, icon != null)
    val content: @Composable RowScope.() -> Unit = {
        if (icon != null) {
            Icon(icon, null, Modifier.size(ButtonDefaults.iconSizeFor(height)))
            Spacer(Modifier.width(ButtonDefaults.iconSpacingFor(height)))
        }
        Text(label, style = ButtonDefaults.textStyleFor(height), maxLines = 1)
    }
    val sized = modifier.heightIn(min = height)
    if (checked == null) FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); onClick() }, modifier = sized,
        shapes = ButtonDefaults.shapesFor(height),
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = tones.fill, contentColor = tones.ink),
        contentPadding = padding, content = content)
    else FilledTonalToggleButton(checked = checked,
        onCheckedChange = {
            feedback(when {
                !toggleHaptics -> BrinkHaptic.Press
                checked -> BrinkHaptic.ToggleOff
                else -> BrinkHaptic.ToggleOn
            })
            onClick()
        },
        modifier = sized, shapes = ToggleButtonDefaults.shapesFor(height),
        colors = FilledTonalToggleButtonDefaults.colors(containerColor = tones.fill, contentColor = tones.ink,
            checkedContainerColor = selectedTones.fill, checkedContentColor = selectedTones.ink),
        contentPadding = padding, content = content)
}
