@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Segment
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch

private fun chapterSource(episode: Episode, state: BrinkState): List<Chapter> =
    if (state.chaptersEpisodeId == episode.id) state.chapters else episode.chapters

private fun chapterDuration(episode: Episode, state: BrinkState): Long =
    if (state.current?.id == episode.id && state.durationMs > 0) state.durationMs
    else episode.durationSeconds.coerceIn(0L, Long.MAX_VALUE / 1000) * 1000

/** Only the active episode's current chapter may supply its artwork. Root owns episode fallback. */
internal fun playerChapterArtworkUrl(episode: Episode, state: BrinkState, positionMs: Long): String? {
    if (state.current?.id != episode.id) return null
    return BrinkChapterArtworkPolicy.activeArtwork(chapterSource(episode, state), positionMs, chapterDuration(episode, state))
}

/** Chapter artwork that invalidates its caller only when the active chapter's image changes, not every tick. */
@Composable
internal fun rememberPlayerChapterArtworkUrl(episode: Episode?, state: BrinkState): String? {
    val position = LocalBrinkPlaybackPosition.current
    val latestEpisode by rememberUpdatedState(episode)
    val latestState by rememberUpdatedState(state)
    val artwork by remember(position) { derivedStateOf { latestEpisode?.let { playerChapterArtworkUrl(it, latestState, position.value) } } }
    return artwork
}

/**
 * Which chapter is active, with the ticking elapsed/remaining shares zeroed so the caller only
 * recomposes on chapter changes. Read the live share through [rememberChapterElapsed].
 */
@Composable
private fun rememberChapterProgress(episode: Episode, state: BrinkState, timeline: BrinkChapterTimeline): BrinkChapterProgress {
    val position = LocalBrinkPlaybackPosition.current
    val active = state.current?.id == episode.id
    val progress by remember(position, timeline, active) { derivedStateOf {
        timeline.at(if (active) position.value else 0L).copy(elapsed = 0f, remaining = 0f)
    } }
    return progress
}

/** Live share of the active chapter, for draw-phase progress lambdas. */
@Composable
private fun rememberChapterElapsed(episode: Episode, state: BrinkState, timeline: BrinkChapterTimeline): () -> Float {
    val position = LocalBrinkPlaybackPosition.current
    val active = state.current?.id == episode.id
    return remember(position, timeline, active) { { timeline.at(if (active) position.value else 0L).elapsed } }
}

internal fun hasPlayerChapters(episode: Episode, state: BrinkState): Boolean =
    chapterSource(episode, state).any { it.startMs >= 0 && (chapterDuration(episode, state) <= 0 || it.startMs < chapterDuration(episode, state)) }

/** Use in the episode-title fallback branch. Navigation and sheet also guard their own loader. */
@Composable
internal fun BrinkPlayerChapterLoader(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    LaunchedEffect(episode.id) { if (state.chaptersEpisodeId != episode.id) model.loadChapters(episode) }
}

@Composable
internal fun BrinkChapterNavigation(episode: Episode, state: BrinkState, model: BrinkViewModel, colors: BrinkPlayerControlColors, modifier: Modifier = Modifier) {
    BrinkPlayerChapterLoader(episode, state, model)
    val source = chapterSource(episode, state)
    val duration = chapterDuration(episode, state)
    val timeline = remember(source, duration) { BrinkChapterTimeline(source, duration) }
    val progress = rememberChapterProgress(episode, state, timeline)
    val elapsed = rememberChapterElapsed(episode, state, timeline)
    var sheet by remember(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val skipped = if (state.chaptersEpisodeId == episode.id) state.skippedChapters else emptySet()
    val (previousTarget, nextTarget) = remember(timeline, progress.index, skipped) { timeline.stepTargets(progress.index, skipped) }
    val untitledChapter = stringResource(R.string.brink_ui_chapter_6c2961, progress.index + 1)
    val title = progress.current?.title?.ifBlank { untitledChapter } ?: episode.title
    val loading = state.chaptersEpisodeId != episode.id || state.chaptersLoading
    val error = state.chaptersError.takeIf { state.chaptersEpisodeId == episode.id }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        ChapterArrow(previous = true, enabled = state.connected && previousTarget != null,
            progress = elapsed, chapter = previousTarget, colors = colors) {
            previousTarget?.let { feedback(BrinkHaptic.Selection); model.seek(it.startMs) }
        }
        // Read here, not inside semantics, so playback ticks never re-run a detached button's semantics (see BrinkUpNext).
        val chapterState = if (progress.current != null) stringResource(R.string.brink_ui_chapter_of_b771d8, progress.index + 1, timeline.chapters.size)
            else stringResource(R.string.brink_ui_open_chapters_49301c)
        TextButton(onClick = { feedback(BrinkHaptic.Press); sheet = true }, modifier = Modifier.weight(1f)
            .semantics { stateDescription = chapterState }, shapes = ButtonDefaults.shapes()) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                BrinkChangingText(title, modifier = Modifier.playerPiece(PlayerPiece.Title, expanded = true),
                    style = MaterialTheme.typography.titleLarge.copy(color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center),
                    alignment = Alignment.Center, maxLines = 2, order = progress.index.toLong())
                Text(when {
                    error != null -> stringResource(R.string.brink_ui_chapters_unavailable_retry_ddd024)
                    loading && timeline.chapters.isEmpty() -> stringResource(R.string.brink_ui_loading_chapters_487177)
                    timeline.chapters.isEmpty() -> stringResource(R.string.brink_ui_no_publisher_chapters_c7e12e)
                    progress.current == null -> pluralStringResource(R.plurals.brink_ui_before_chapter_1_chapters_d76aed,
                        timeline.chapters.size, timeline.chapters.size)
                    else -> stringResource(R.string.brink_ui_chapter_of_b771d8, progress.index + 1, timeline.chapters.size)
                }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center)
            }
        }
        ChapterArrow(previous = false, enabled = state.connected && nextTarget != null,
            progress = elapsed, chapter = nextTarget, colors = colors) {
            nextTarget?.let { feedback(BrinkHaptic.Selection); model.seek(it.startMs) }
        }
    }
    if (sheet) BrinkPlayerChapterSheet(episode, state, model, onDismiss = { sheet = false })
}

@Composable
private fun ChapterArrow(previous: Boolean, enabled: Boolean, progress: () -> Float,
    chapter: Chapter?, colors: BrinkPlayerControlColors, onClick: () -> Unit) {
    val description = if (chapter != null) stringResource(if (previous) R.string.brink_ui_previous_chapter_7099f0
        else R.string.brink_ui_next_chapter_aa6a5d, chapter.title)
        else stringResource(if (previous) R.string.brink_ui_no_previous_chapter_ecdeb5 else R.string.brink_ui_no_next_chapter_25fb89)
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        if (!previous) CircularProgressIndicator(progress = progress, modifier = Modifier.fillMaxSize().clearAndSetSemantics { },
            color = colors.progress.copy(alpha = if (enabled) 1f else .38f),
            trackColor = colors.track)
        FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)
            .semantics { contentDescription = description },
            shapes = IconButtonDefaults.shapes(), colors = IconButtonDefaults.filledTonalIconButtonColors(
                containerColor = colors.secondary.fill, contentColor = colors.secondary.ink)) {
            Icon(if (previous) Icons.AutoMirrored.Filled.ArrowBack else Icons.AutoMirrored.Filled.ArrowForward, null)
        }
    }
}

/** Public slot for the player's Chapters pill; the native sheet owns drag, scrim and back dismissal. */
@Composable
internal fun BrinkPlayerChapterSheet(episode: Episode, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    BrinkPlayerChapterLoader(episode, state, model)
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    val source = chapterSource(episode, state)
    val duration = chapterDuration(episode, state)
    val timeline = remember(source, duration) { BrinkChapterTimeline(source, duration) }
    val progress = rememberChapterProgress(episode, state, timeline)
    val loading = state.chaptersEpisodeId != episode.id || state.chaptersLoading
    val error = state.chaptersError.takeIf { state.chaptersEpisodeId == episode.id }
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    val height = brinkWindowSizeDp().height.dp * .8f
    var adUndo by remember(episode.id) { mutableStateOf<String?>(null) }
    var adBusy by remember(episode.id) { mutableStateOf(false) }
    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(adUndo) {
        if (adUndo != null) {
            kotlinx.coroutines.delay(BrinkAssistiveTiming.undoWindowMs(context, 10_000) - 500)
            adUndo = null
        }
    }
    // Open at the current chapter, with the one before it in view, instead of at chapter 1 on a long list.
    val listState = rememberLazyListState()
    var placed by remember(episode.id) { mutableStateOf(false) }
    LaunchedEffect(timeline.chapters.size, progress.index, error != null) {
        if (placed || timeline.chapters.isEmpty()) return@LaunchedEffect
        placed = true
        val leading = if (error != null) 1 else 0
        if (progress.index > 1) listState.scrollToItem(leading + progress.index - 1)
    }
    // Monochrome like the player's Bookmarks, Playback and Bedtime sheets: under the artwork scheme the rows lost
    // their container and the checkboxes took the saturated accent, which belongs to play/pause and progress.
    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
    BrinkSheet(onDismiss, tonalElevation = 0.dp) { dismiss ->
        Column(Modifier.fillMaxWidth().heightIn(max = height)) {
            BrinkSheetHeader(stringResource(R.string.brink_ui_chapters_983137), dismiss, headerIcon = BrinkSymbols.ViewList)
            Text(if (state.chaptersEpisodeId == episode.id && state.skippedChapters.isNotEmpty())
                stringResource(R.string.brink_ui_skipped_clear_a_checkbox_to_skip_a_chapt_06db6d, state.skippedChapters.size)
                else stringResource(R.string.brink_ui_clear_a_checkbox_to_skip_a_chapter_while_e3a5a8),
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = BrinkSpacing.space300).padding(bottom = BrinkSpacing.space200))
            // A cleared ad already skips itself, and a jump onto a cleared chapter would leave Undo nowhere to return.
            val cleared = if (state.chaptersEpisodeId == episode.id) state.skippedChapters else emptySet()
            val start = progress.current?.takeIf { BrinkPublisherAdPolicy.marked(it.title) && it.startMs !in cleared &&
                progress.next?.let { next -> !BrinkPublisherAdPolicy.marked(next.title) && next.startMs !in cleared } == true }?.startMs
            val plusPaywall = LocalBrinkPlusPaywall.current
            val adAction = state.connected && state.current?.id == episode.id && (adUndo != null || (!loading && start != null))
            val hasAds = remember(timeline) { timeline.chapters.any { BrinkPublisherAdPolicy.marked(it.title) } }
            // Rows like Settings, with their own container and ink: the lone tonal button showed as a blank white pill.
            if (adAction || hasAds) BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh,
                Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space150)) {
                if (adAction) ListItem(
                    onClick = {
                        val undo = adUndo
                        // Skipping a marked ad is Brink+; undoing a skip always works.
                        if (undo == null && !brinkPlusAllows(plusPaywall, BrinkPlusFeature.AdSkipping)) return@ListItem
                        feedback(BrinkHaptic.Press)
                        adBusy = true
                        scope.launch {
                            try { adUndo = model.publisherAdAction(episode.id, start.takeIf { undo == null }, undo) }
                            finally { adBusy = false }
                        }
                    },
                    enabled = !adBusy,
                    modifier = Modifier.heightIn(min = 56.dp),
                    leadingContent = {
                        Icon(if (adUndo != null) Icons.AutoMirrored.Filled.Undo else BrinkSymbols.SkipNext, null)
                    },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) { Text(stringResource(if (adUndo != null) R.string.brink_publisher_ad_undo else R.string.brink_publisher_ad_skip)) }
                if (hasAds) BrinkSettingsSwitch(stringResource(R.string.brink_publisher_ad_auto),
                    stringResource(R.string.brink_publisher_ad_auto_help), state.playbackSettings.skipPublisherAds,
                    state.loaded && !state.restoring && !state.loadFailed,
                ) { value -> if (!value || brinkPlusAllows(plusPaywall, BrinkPlusFeature.AdSkipping)) model.updatePlaybackSettings { it.copy(skipPublisherAds = value) } }
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false), state = listState,
                contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200, bottom = BrinkSpacing.space300),
                verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                if (loading && timeline.chapters.isEmpty()) item(key = "loading") {
                    BrinkRowSkeletons(artworkSize = 24.dp, trailing = true)
                }
                if (error != null) item(key = "error") {
                    if (offline) BrinkOfflineState(stringResource(R.string.brink_empty_offline_chapters),
                        hasContent = timeline.chapters.isNotEmpty(), compact = true)
                    else Column(Modifier.padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        Text(stringResource(error), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); model.loadChapters(episode) }, shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(stringResource(R.string.brink_ui_retry_942087))
                        }
                    }
                }
                if (!loading && error == null && timeline.chapters.isEmpty()) item(key = "empty") {
                    EmptyCollection(stringResource(R.string.brink_ui_no_chapters_provided_1d1580),
                        stringResource(R.string.brink_ui_this_publisher_has_not_included_chapter_markers_fo_c1ee9f),
                        icon = Icons.Default.Segment, compact = true)
                }
                itemsIndexed(timeline.chapters, key = { _, chapter -> chapter.startMs }) { index, chapter ->
                    val chapterTitle = chapter.title.ifBlank { stringResource(R.string.brink_ui_chapter_6c2961, index + 1) }
                    val playChapterLabel = if (chapter.title.isBlank()) stringResource(R.string.brink_ui_play_chapter_5dee12, index + 1)
                        else stringResource(R.string.brink_ui_play_9507b9, chapter.title)
                    ListItem(selected = index == progress.index,
                        onClick = {
                            feedback(BrinkHaptic.Selection)
                            model.seek(chapter.startMs)
                            dismiss()
                        }, enabled = state.connected,
                        leadingContent = {
                            if (BrinkChapterArtworkPolicy.remoteUrl(chapter.artworkUrl) != null) {
                                Cover(episode.artwork, artworkUrl = chapter.artworkUrl, size = 48.dp)
                            } else Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge)
                        },
                        supportingContent = { Text(timestamp(chapter.startMs)) },
                        trailingContent = {
                            val included = state.chaptersEpisodeId != episode.id || chapter.startMs !in state.skippedChapters
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (index == progress.index) Icon(Icons.Default.Check, stringResource(R.string.brink_ui_current_chapter_50309f))
                                Checkbox(checked = included, enabled = state.chaptersEpisodeId == episode.id && !loading,
                                    onCheckedChange = { value ->
                                        // Skipping chapters is Brink+; putting a skipped chapter back always works.
                                        if (value || brinkPlusAllows(plusPaywall, BrinkPlusFeature.Chapters)) {
                                            feedback(BrinkHaptic.Selection); model.setChapterIncluded(episode.id, chapter.startMs, value)
                                        }
                                    },
                                    // Checked means the chapter plays. The label used to name the action instead, so
                                    // TalkBack read "Skip <chapter>, checked" for a chapter that will play.
                                    modifier = Modifier.semantics { contentDescription = playChapterLabel })
                            }
                        },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Text(chapterTitle, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
    }
}
