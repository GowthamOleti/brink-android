@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BookmarkAdd
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import android.app.DownloadManager
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest

private data class TranscriptFocusBounds(val paragraph: Int, val line: Int, val cue: Int, val top: Float, val bottom: Float)
private data class TranscriptSearchBounds(val match: BrinkTranscriptMatch, val top: Float, val bottom: Float)

/**
 * The highlight runs this far ahead of the reported position: a sampled position reaches the screen a frame or two
 * later, and a word lit exactly at its onset reads as late. Matches the iPhone reader.
 */
private const val TRANSCRIPT_LEAD_MS = 80L
private fun transcriptTime(positionMs: Long) = if (positionMs < 0) -1L else positionMs + TRANSCRIPT_LEAD_MS

/** Keep the reader's position and search when it moves between artwork and a separate pane. */
internal class BrinkTranscriptReaderState(
    val deviceJob: BrinkDeviceTranscriptJob?,
    val needsDevice: Boolean,
    val cues: List<TranscriptCue>,
    val document: BrinkTranscriptDocument?,
    val list: androidx.compose.foundation.lazy.LazyListState,
    val searchOpen: MutableState<Boolean>,
    val searchQuery: MutableState<String>,
    val following: MutableState<Boolean>,
    val matchIndex: MutableIntState,
)

@Composable
internal fun rememberTranscriptReaderState(episode: Episode, state: BrinkState, model: BrinkViewModel): BrinkTranscriptReaderState {
    val matching = state.transcriptEpisodeId == episode.id
    val publisherCues = if (matching) state.transcript else emptyList()
    val context = LocalContext.current
    // On-device fallback (Gemini Nano): only for a finished download when the feed has no transcript.
    val deviceJob = BrinkDeviceTranscriber.job.collectAsStateWithLifecycle().value?.takeIf { it.episodeId == episode.id }
    val needsDevice = matching && !state.transcriptLoading && state.transcriptError == null && publisherCues.isEmpty()
    val deviceCues by produceState(emptyList<TranscriptCue>(), needsDevice, episode.id, deviceJob?.revision) {
        if (!needsDevice) { value = emptyList(); return@produceState }
        value = withContext(Dispatchers.IO) {
            BrinkDeviceTranscriptStore.read(context, episode.id).ifEmpty { BrinkDeviceTranscriptStore.progress(context, episode.id)?.cues.orEmpty() }
        }
    }
    val cues = publisherCues.ifEmpty { if (needsDevice) deviceCues else emptyList() }
    val settings by rememberBrinkTranscriptSettings()
    val access = BrinkTranscriptPreparation.resolve(rememberBrinkPlusUnlocked(), settings,
        BrinkConnectivity.online.collectAsStateWithLifecycle().value, BrinkConnectivity.metered.collectAsStateWithLifecycle().value)
    LaunchedEffect(episode.id, episode.transcriptUrls, episode.guid, episode.audio, access.cloudReachable) {
        if (!matching || (cues.isEmpty() && !state.transcriptLoading)) model.loadTranscript(episode)
    }
    val document by produceState<BrinkTranscriptDocument?>(null, cues) {
        value = withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            BrinkTranscriptPresentation.build(cues) { context.ensureActive() }
        }
    }
    // produceState keeps its previous value while restarting. Never show a document belonging
    // to the prior cue list, including while a retry replaces this episode's transcript.
    val ready = remember(document, cues) { document?.takeIf { it.source == cues } }
    val manual = rememberBrinkExperience().value.manualTranscript || LocalBrinkAssistiveNavigation.current
    val list = rememberLazyListState()
    val open = rememberSaveable { mutableStateOf(false) }
    val query = rememberSaveable { mutableStateOf("") }
    val follow = rememberSaveable(manual) { mutableStateOf(!manual) }
    val matchIndex = remember(ready) { mutableIntStateOf(0) }
    return remember(deviceJob, needsDevice, cues, ready, list, open, query, follow) {
        BrinkTranscriptReaderState(deviceJob, needsDevice, cues, ready, list, open, query, follow, matchIndex)
    }
}

@Composable
internal fun BrinkPlayerTranscript(episode: Episode, state: BrinkState, model: BrinkViewModel,
    reader: BrinkTranscriptReaderState, modifier: Modifier, contentInsets: PaddingValues = PaddingValues(0.dp)) {
    key(episode.id) { PlayerTranscriptReading(episode, state, model, reader, modifier, contentInsets) }
}

@Composable
private fun PlayerTranscriptReading(episode: Episode, state: BrinkState, model: BrinkViewModel,
    reader: BrinkTranscriptReaderState, modifier: Modifier, contentInsets: PaddingValues) {
    val matching = state.transcriptEpisodeId == episode.id
    val context = LocalContext.current
    val deviceJob = reader.deviceJob
    val needsDevice = reader.needsDevice
    val cues = reader.cues
    val ready = reader.document
    val downloadedAudio = state.downloads[episode.id]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }?.localUri
    val deviceAvailable by produceState(false, needsDevice, downloadedAudio) {
        value = needsDevice && downloadedAudio != null && BrinkDeviceTranscriber.available()
    }
    val deviceRunning = deviceJob != null && deviceJob.phase !is BrinkDeviceTranscriptPhase.Done && deviceJob.phase !is BrinkDeviceTranscriptPhase.Failed
    val deviceFinished by produceState(false, episode.id, needsDevice, cues.isNotEmpty(), deviceRunning, deviceJob?.revision) {
        value = needsDevice && cues.isNotEmpty() && !deviceRunning &&
            withContext(Dispatchers.IO) { BrinkDeviceTranscriptStore.finished(context, episode.id).exists() }
    }
    // Publisher transcripts stay free (they are also an accessibility aid). Transcribing on device is Brink+.
    val plusPaywall = LocalBrinkPlusPaywall.current
    fun startDevice() {
        if (!brinkPlusAllows(plusPaywall, BrinkPlusFeature.Transcripts)) return
        val uri = downloadedAudio ?: return
        val file = BrinkDownloadCopyStore.fileForUri(context, episode.id, uri) ?: return
        BrinkDeviceTranscriber.start(context, episode.id, file)
    }
    val onDevice = needsDevice && cues.isNotEmpty()
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    // Settings › Transcripts: Brink+ settings, as on iPhone.
    val readingSettings by rememberBrinkTranscriptSettings()
    val plusUnlocked = rememberBrinkPlusUnlocked()
    val hideExplicit = plusUnlocked && readingSettings.hideExplicitWords
    var searchHeaderHeight by remember { mutableIntStateOf(0) }
    var searchOpen by reader.searchOpen
    var searchQuery by reader.searchQuery
    val normalizedQuery = BrinkTranscriptSearch.query(if (searchOpen) searchQuery else "")
    val searchResult by produceState<BrinkTranscriptSearchResult?>(null, ready, normalizedQuery) {
        value = null
        val source = ready ?: return@produceState
        if (normalizedQuery.isEmpty()) return@produceState
        delay(150)
        value = withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            BrinkTranscriptSearch.find(source, normalizedQuery) { context.ensureActive() }
        }
    }
    // A cancelled query must never expose the previous document's match count or offsets.
    val found = searchResult?.takeIf { it.document === ready && it.query == normalizedQuery }
    var matchIndex by reader.matchIndex
    val selectedMatch = found?.matches?.getOrNull(matchIndex)
    val matchesByParagraph = remember(found) { found?.matches.orEmpty().groupBy { it.paragraph } }
    var searchBounds by remember(selectedMatch) { mutableStateOf<TranscriptSearchBounds?>(null) }
    val livePosition = LocalBrinkPlaybackPosition.current
    // The playhead is read only by the highlight state and the active paragraph's draw pass.
    val playhead = remember(episode.id) { mutableLongStateOf(-1L) }
    LaunchedEffect(ready, episode.id, state.playing, state.speed) {
        val timed = ready?.takeIf { it.timed }
        if (timed == null) { playhead.longValue = -1L; return@LaunchedEffect }
        fun sample() = model.transcriptPlaybackPosition(episode.id).also { playhead.longValue = it }
        val speed = state.speed.coerceIn(.5f, 5f)
        // Clock updates and seeks restart the cue timer, including after buffering.
        snapshotFlow { livePosition.value }.collectLatest {
            var current = sample()
            while (state.playing && current >= 0) {
                val next = timed.nextHighlightChangeAfter(current + TRANSCRIPT_LEAD_MS) ?: break
                delay(((next - TRANSCRIPT_LEAD_MS - current) / speed).toLong().coerceAtLeast(16))
                val observed = sample()
                // A small backward clock correction re-plans; only a stalled clock waits for the next tick.
                if (observed == current) break
                current = observed
            }
        }
    }
    val activeLine by remember(ready) { derivedStateOf { ready?.lines?.activeAt(transcriptTime(playhead.longValue)) ?: -1 } }
    val activeCue by remember(ready) { derivedStateOf { ready?.highlightedCueAt(transcriptTime(playhead.longValue)) ?: -1 } }
    val activeParagraph = ready?.let { if (activeLine >= 0) it.lines.paragraph(activeLine) else it.paragraphForCue(activeCue) } ?: -1
    val list = reader.list
    val calm = rememberBrinkDeviceProfile().calmMotion
    var following by reader.following
    var autoScrolls by remember { mutableIntStateOf(0) }
    var focusBounds by remember { mutableStateOf<TranscriptFocusBounds?>(null) }
    val marginPx = with(LocalDensity.current) { BrinkSpacing.space200.roundToPx() }
    val dragging by list.interactionSource.collectIsDraggedAsState()
    val feedback = LocalBrinkFeedback.current
    LaunchedEffect(dragging) { if (dragging) following = false }
    LaunchedEffect(searchOpen, normalizedQuery) {
        if (searchOpen && normalizedQuery.isNotEmpty()) following = false
    }
    LaunchedEffect(list) {
        snapshotFlow { list.isScrollInProgress }.collect { scrolling ->
            if (scrolling && autoScrolls == 0) following = false
        }
    }
    // Follows the line or cue, not each word, so a scroll isn't restarted (and cut short) several times a second.
    LaunchedEffect(activeLine, activeCue, activeParagraph, following, ready, focusBounds, searchHeaderHeight, calm) {
        if (!following || activeParagraph < 0 || ready == null || dragging) return@LaunchedEffect
        val itemIndex = activeParagraph + 1 // the reading label is the first lazy item
        // Wait for the document's actual item layout, rather than scrolling its loading row.
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == ready.paragraphs.size + 1 }
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == itemIndex }
        val bounds = focusBounds?.takeIf { it.line == activeLine && it.cue == activeCue && it.paragraph == activeParagraph }
        val height = (layout.viewportEndOffset - layout.viewportStartOffset).coerceAtLeast(1)
        // Keep the spoken line below the pinned passage actions, including at large font scales.
        val readingTop = searchHeaderHeight + marginPx
        val anchor = maxOf(readingTop, layout.viewportStartOffset + height / 5)
        autoScrolls++
        try {
            if (visible == null) {
                if (calm) list.scrollToItem(itemIndex, -anchor) else list.animateScrollToItem(itemIndex, -anchor)
            } else if (bounds != null) {
                val top = visible.offset + bounds.top
                val bottom = visible.offset + minOf(bounds.bottom, bounds.top + height / 2f)
                val delta = top - anchor
                // Advance by one line at a time instead of waiting for a full screen to pass.
                val outside = top < readingTop || bottom > layout.viewportEndOffset - marginPx
                if (outside || (!calm && kotlin.math.abs(delta) > marginPx)) {
                    if (calm) list.scrollBy(delta) else list.animateScrollBy(delta, tween(380))
                }
            }
        } finally { autoScrolls-- }
    }
    LaunchedEffect(selectedMatch, searchBounds, searchHeaderHeight, calm) {
        val target = selectedMatch ?: return@LaunchedEffect
        val source = ready ?: return@LaunchedEffect
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == source.paragraphs.size + 1 }
        val itemIndex = target.paragraph + 1
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == itemIndex }
        val desiredTop = maxOf(layout.viewportStartOffset, 0) + searchHeaderHeight + marginPx
        autoScrolls++
        try {
            if (visible == null) {
                if (calm) list.scrollToItem(itemIndex, -desiredTop) else list.animateScrollToItem(itemIndex, -desiredTop)
            } else searchBounds?.takeIf { it.match == target }?.let { bounds ->
                val top = visible.offset + bounds.top
                val bottom = visible.offset + bounds.bottom
                if (top < desiredTop || bottom > layout.viewportEndOffset - marginPx) {
                    if (calm) list.scrollBy(top - desiredTop) else list.animateScrollBy(top - desiredTop)
                }
            }
        } finally { autoScrolls-- }
    }
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().brinkVelocityRate(), state = list, contentPadding = PaddingValues(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
            top = contentInsets.calculateTopPadding() + BrinkSpacing.space50,
            bottom = contentInsets.calculateBottomPadding() + BrinkSpacing.space900),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            when {
                !matching || state.transcriptLoading -> item(key = "transcript-loading") {
                    BrinkTextSkeleton(paragraphs = 3)
                }
                state.transcriptError != null -> item {
                    if (offline) BrinkOfflineState(stringResource(R.string.brink_empty_offline_transcript), compact = true)
                    else EmptyCollection(stringResource(R.string.brink_ui_transcript_could_not_load_6e4dc2), stringResource(state.transcriptError),
                        icon = Icons.Default.Subtitles, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { model.loadTranscript(episode) }
                    }
                }
                cues.isEmpty() && deviceRunning -> item(key = "device-transcript-progress") {
                    EmptyCollection(stringResource(R.string.brink_ui_transcribing_on_device), deviceStatus(deviceJob.phase),
                        icon = Icons.Default.Subtitles, compact = true) {
                        DeviceTranscriptProgress(deviceJob.phase) { BrinkDeviceTranscriber.cancel(episode.id) }
                    }
                }
                cues.isEmpty() -> item {
                    val hasPublisherLink = episode.transcriptUrls.any(String::isNotBlank)
                    val failure = (deviceJob?.phase as? BrinkDeviceTranscriptPhase.Failed)?.message?.let { stringResource(it) }
                    EmptyCollection(
                        stringResource(if (hasPublisherLink) R.string.brink_ui_no_readable_transcript_7a8815 else R.string.brink_ui_no_publisher_transcript_652bd2),
                        failure ?: if (!hasPublisherLink && !plusUnlocked) stringResource(R.string.brink_p15_tr_plus_footer)
                            else if (hasPublisherLink) stringResource(R.string.brink_ui_the_publisher_s_transcript_contains_no_readable_te_2f97f8)
                            else if (deviceAvailable) stringResource(R.string.brink_ui_transcribe_on_device_message) else "",
                        icon = Icons.Default.Subtitles, compact = true,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            if (hasPublisherLink || (plusUnlocked && readingSettings.cloud)) {
                                BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { model.loadTranscript(episode) }
                            }
                            if (deviceAvailable) {
                                BrinkEmptyAction(stringResource(R.string.brink_ui_transcribe_on_device), Icons.Default.AutoAwesome) { startDevice() }
                            }
                        }
                    }
                }
                ready == null -> item(key = "transcript-loading") { BrinkTextSkeleton(paragraphs = 3) }
                ready.paragraphs.isEmpty() -> item {
                    EmptyCollection(stringResource(R.string.brink_ui_no_readable_transcript_7a8815),
                        stringResource(R.string.brink_ui_the_publisher_s_transcript_contains_no_readable_te_2f97f8), icon = Icons.Default.Subtitles, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { model.loadTranscript(episode) }
                    }
                }
                else -> {
                    stickyHeader(key = "reading-label") {
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).onSizeChanged { searchHeaderHeight = it.height }.padding(vertical = BrinkSpacing.space50),
                            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.brink_ui_transcript_721164), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f).semantics { heading() })
                                // Passage actions act on the paragraph being read now (or the first one before playback starts).
                                val passage = ready.paragraphs.getOrNull(activeParagraph) ?: ready.paragraphs.firstOrNull()
                                val passageText = passage?.phrases?.joinToString(" ") { it.text }.orEmpty()
                                // Read the live position only when tapped, so the header doesn't recompose every playback tick.
                                val livePosition = LocalBrinkPlaybackPosition.current
                                val timedStart = passage?.phrases?.firstNotNullOfOrNull { it.startMs }
                                fun passageStart() = timedStart ?: livePosition.value
                                BrinkIconActionGroup(listOf(
                                    BrinkIconAction(Icons.Default.BookmarkAdd, "Bookmark this passage", passageText.isNotBlank()) {
                                        feedback(BrinkHaptic.Confirm); model.bookmarkPassage(episode.id, passageStart(), passageText)
                                    },
                                    BrinkIconAction(Icons.Default.Share, "Share this passage", passageText.isNotBlank()) {
                                        feedback(BrinkHaptic.Press); model.shareEpisode(episode, passageStart(), quote = passageText)
                                    },
                                ), Modifier.padding(end = BrinkSpacing.space100))
                                FilledTonalIconButton(onClick = {
                                    feedback(BrinkHaptic.Press)
                                    matchIndex = 0
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search,
                                        stringResource(if (searchOpen) R.string.brink_ui2_transcript_search_close else R.string.brink_ui2_transcript_search))
                                }
                            }
                            if (!searchOpen && !deviceRunning) BrinkBooks(episode, cues, model::seek)
                            if (searchOpen) {
                                OutlinedTextField(value = searchQuery,
                                    onValueChange = { matchIndex = 0; searchQuery = it.take(BrinkTranscriptSearch.MAX_QUERY_LENGTH) },
                                    label = { Text(stringResource(R.string.brink_ui_find_in_transcript_8e56ce)) }, singleLine = true,
                                    modifier = Modifier.fillMaxWidth(), leadingIcon = { Icon(Icons.Default.Search, null) },
                                    trailingIcon = { if (searchQuery.isNotEmpty()) IconButton(onClick = { matchIndex = 0; searchQuery = "" }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Close, stringResource(R.string.brink_ui_clear_transcript_search_7e52f8)) } }, shape = brinkInputShape())
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    val count = found?.matches?.size ?: 0
                                    Text(when {
                                        normalizedQuery.isEmpty() -> stringResource(if (onDevice) R.string.brink_ui2_transcript_search_this else R.string.brink_ui2_transcript_search_publisher)
                                        found == null -> stringResource(R.string.brink_ui2_searching)
                                        count == 0 -> stringResource(R.string.brink_library_no_matches)
                                        else -> stringResource(if (found.hasMore) R.string.brink_ui2_match_position_more else R.string.brink_ui2_match_position, matchIndex + 1, count)
                                    }, style = MaterialTheme.typography.labelMedium,
                                        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
                                    BrinkIconActionGroup(listOf(
                                        BrinkIconAction(Icons.Default.KeyboardArrowUp, "Previous transcript match", count > 0) {
                                            feedback(BrinkHaptic.Selection); following = false
                                            matchIndex = BrinkTranscriptSearch.next(matchIndex, count, -1)
                                        },
                                        BrinkIconAction(Icons.Default.KeyboardArrowDown, "Next transcript match", count > 0) {
                                            feedback(BrinkHaptic.Selection); following = false
                                            matchIndex = BrinkTranscriptSearch.next(matchIndex, count, 1)
                                        },
                                    ))
                                }
                            }
                            // A timed publisher transcript needs no caption: the highlighted passage shows it follows playback.
                            when {
                                onDevice -> stringResource(R.string.brink_ui_on_device_transcript_label)
                                ready.timed -> null
                                else -> stringResource(R.string.brink_ui2_transcript_untimed)
                            }?.let { caption ->
                                Text(caption, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (onDevice && deviceRunning) DeviceTranscriptProgress(deviceJob.phase, deviceStatus(deviceJob.phase)) {
                                BrinkDeviceTranscriber.cancel(episode.id)
                            }
                            else if (onDevice && !deviceFinished && deviceAvailable) {
                                // A stopped job left part of the episode; let the reader finish it.
                                TextButton(onClick = { feedback(BrinkHaptic.Press); startDevice() }, shapes = ButtonDefaults.shapes()) {
                                    Text(stringResource(R.string.brink_ui_continue_transcribing))
                                }
                            }
                        }
                    }
                    // Spoilers stay hidden until playback reaches them, except while the reader searches.
                    val avoidSpoilers = plusUnlocked && readingSettings.avoidSpoilers && ready.timed && !searchOpen
                    items(ready.paragraphs, key = { it.index }, contentType = { "transcript-paragraph" }) { paragraph ->
                        TranscriptParagraph(ready, paragraph, hideExplicit, avoidSpoilers,
                            activeCue = if (activeCue >= 0 && paragraph.phrases.any { it.cueIndex == activeCue }) activeCue else -1,
                            activeLine = if (activeLine >= 0 && ready.lines.paragraph(activeLine) == paragraph.index) activeLine else -1,
                            playhead = playhead,
                            onFocusBounds = { bounds -> if (bounds.paragraph == activeParagraph) focusBounds = bounds },
                            searchMatches = matchesByParagraph[paragraph.index].orEmpty(), selectedMatch = selectedMatch,
                            onSearchBounds = { searchBounds = it }, seek = { start -> feedback(BrinkHaptic.Selection); model.seek(start) })
                    }
                }
            }
        }
        val background = MaterialTheme.colorScheme.background
        val topFade = remember(background) { Brush.verticalGradient(listOf(background, background.copy(alpha = 0f))) }
        val bottomFade = remember(background) { Brush.verticalGradient(listOf(background.copy(alpha = 0f), background)) }
        if (list.canScrollBackward && !searchOpen) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(16.dp)
            .background(topFade))
        if (list.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(16.dp)
            .background(bottomFade))
        val motion = MaterialTheme.motionScheme
        AnimatedVisibility(visible = !following && ready?.timed == true && activeParagraph >= 0,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
                bottom = contentInsets.calculateBottomPadding() + BrinkSpacing.space200),
            enter = if (calm) androidx.compose.animation.EnterTransition.None else slideInVertically(motion.fastSpatialSpec()) { it / 2 } + fadeIn(motion.fastEffectsSpec()),
            exit = if (calm) androidx.compose.animation.ExitTransition.None else slideOutVertically(motion.fastSpatialSpec()) { it / 2 } + fadeOut(motion.fastEffectsSpec()),
        ) {
            FilledTonalButton(onClick = { feedback(BrinkHaptic.Selection); searchOpen = false; searchQuery = ""; following = true }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.MyLocation, null); Spacer(Modifier.width(BrinkSpacing.space100)); Text(stringResource(R.string.brink_ui_follow_playback_3c732b))
            }
        }
    }
}

@Composable
private fun deviceStatus(phase: BrinkDeviceTranscriptPhase): String = when (phase) {
    BrinkDeviceTranscriptPhase.Preparing -> stringResource(R.string.brink_ui_device_transcript_preparing)
    BrinkDeviceTranscriptPhase.DownloadingModel -> stringResource(R.string.brink_ui_device_transcript_downloading_model)
    is BrinkDeviceTranscriptPhase.Transcribing -> stringResource(R.string.brink_ui_device_transcript_progress, (phase.progress * 100).toInt())
    is BrinkDeviceTranscriptPhase.Paused -> stringResource(R.string.brink_ui_device_transcript_paused)
    is BrinkDeviceTranscriptPhase.Failed -> stringResource(phase.message)
    BrinkDeviceTranscriptPhase.Done -> ""
}

/** Progress for an on-device job. Brink must stay on screen, so the copy says so rather than hiding it. */
@Composable
private fun DeviceTranscriptProgress(phase: BrinkDeviceTranscriptPhase, label: String? = null, stop: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
        val fraction = when (phase) {
            is BrinkDeviceTranscriptPhase.Transcribing -> phase.progress
            is BrinkDeviceTranscriptPhase.Paused -> phase.progress
            else -> null
        }
        BrinkLinearProgress(Modifier.fillMaxWidth(), progress = fraction?.let { value -> { value } })
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(label ?: stringResource(R.string.brink_ui_device_transcript_keep_open), style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
            TextButton(onClick = { feedback(BrinkHaptic.Press); stop() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_stop_transcribing)) }
        }
    }
}

private val transcriptSeekStyle = TextLinkStyles(style = SpanStyle(textDecoration = TextDecoration.None))

/** Link annotations keep accessibility and tap-to-seek while the glyphs use the reading foreground. */
internal fun brinkTranscriptText(paragraph: BrinkTranscriptParagraph, searchMatches: List<BrinkTranscriptMatch>,
    matchBackground: Color, lines: BrinkTranscriptLines = BrinkTranscriptLines.NONE,
    hideExplicit: Boolean = false, seek: (Long) -> Unit): AnnotatedString = buildAnnotatedString {
    paragraph.phrases.forEachIndexed { index, phrase ->
        // Replace a separator with a line break so search and link offsets stay identical.
        if (index > 0) {
            val previous = lines.lineForCue(paragraph.phrases[index - 1].cueIndex)
            val next = lines.lineForCue(phrase.cueIndex)
            append(if (previous != next && (previous >= 0 || next >= 0)) '\n' else ' ')
        }
        // Masking keeps each word's length, so highlight and search offsets still line up.
        val shown = if (hideExplicit) BrinkTranscriptExplicitWords.mask(phrase.text) else phrase.text
        val start = phrase.startMs
        if (start == null) append(shown)
        else withLink(LinkAnnotation.Clickable("transcript:${phrase.cueIndex}", styles = transcriptSeekStyle,
            linkInteractionListener = LinkInteractionListener { seek(start) })) { append(shown) }
    }
    searchMatches.forEach { match ->
        addStyle(SpanStyle(background = matchBackground), match.start, match.endExclusive)
    }
}

internal fun brinkTranscriptForegrounds(background: Color, contrast: BrinkContrastLevel = BrinkContrastLevel.Standard): Pair<Color, Color> {
    val current = if (BrinkArtworkTones.contrast(background, Color.White) >=
        BrinkArtworkTones.contrast(background, Color.Black)) Color.White else Color.Black
    if (contrast == BrinkContrastLevel.Standard) return current.copy(alpha = .20f) to current
    if (contrast == BrinkContrastLevel.High) return current to current
    val minimum = 7f
    for (percent in 60..95 step 5) {
        val muted = current.copy(alpha = percent / 100f)
        if (BrinkArtworkTones.contrast(background, muted.compositeOver(background)) >= minimum) return muted to current
    }
    return current to current
}

@Composable
private fun TranscriptParagraph(document: BrinkTranscriptDocument, paragraph: BrinkTranscriptParagraph,
    hideExplicit: Boolean, avoidSpoilers: Boolean, activeCue: Int, activeLine: Int,
    playhead: LongState, onFocusBounds: (TranscriptFocusBounds) -> Unit,
    searchMatches: List<BrinkTranscriptMatch>, selectedMatch: BrinkTranscriptMatch?,
    onSearchBounds: (TranscriptSearchBounds) -> Unit, seek: (Long) -> Unit) {
    val seekNow by rememberUpdatedState(seek)
    val focusNow by rememberUpdatedState(onFocusBounds)
    val searchNow by rememberUpdatedState(onSearchBounds)
    val background = MaterialTheme.colorScheme.background
    val contrast = BrinkContrast.level
    val (inactive, current) = remember(background, contrast) { brinkTranscriptForegrounds(background, contrast) }
    var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
    val cueRange = remember(paragraph, activeCue) { paragraph.phraseRange(activeCue) }
    val lines = document.lines
    val activeRange = if (activeLine >= 0) lines.range(activeLine) else cueRange
    val text = remember(paragraph, lines, searchMatches, current, hideExplicit) {
        brinkTranscriptText(paragraph, searchMatches, current.copy(alpha = .16f),
            lines = lines, hideExplicit = hideExplicit) { seekNow(it) }
    }
    // Avoid spoilers: a passage playback hasn't reached yet is scattered (blurred where the device can afford it,
    // nearly transparent elsewhere) and settles into text as it is reached. Only the boolean recomposes.
    val start = remember(paragraph) { paragraph.phrases.firstNotNullOfOrNull { it.startMs } }
    val upcoming by remember(paragraph, playhead) {
        derivedStateOf { start != null && start > transcriptTime(playhead.longValue) }
    }
    val hidden = avoidSpoilers && upcoming
    val device = rememberBrinkDeviceProfile()
    val blurs = device.decorativeEffects && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
    val settle: androidx.compose.animation.core.AnimationSpec<Float> = if (device.calmMotion) snap() else tween(durationMillis = 600)
    val veilState = animateFloatAsState(if (hidden) 1f else 0f, settle, label = "transcript-spoiler")
    val blurStepCache = remember(LocalDensity.current.density, blurs) {
        if (blurs && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            arrayOfNulls<androidx.compose.ui.graphics.RenderEffect>(11)
        } else null
    }
    // Keep veil reads in the draw phase and reuse quantized RenderEffects so revealing never recomposes or allocates per frame.
    val veiled = Modifier.graphicsLayer {
        val v = veilState.value
        clip = false
        alpha = if (v <= 0f) 1f else 1f - v * if (blurs) .45f else .93f
        if (blurs && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && blurStepCache != null) {
            val bucket = (v * 10f).toInt().coerceIn(0, blurStepCache.lastIndex)
            renderEffect = if (bucket > 0) {
                blurStepCache[bucket] ?: run {
                    val px = (bucket * density).coerceAtLeast(0.5f)
                    android.graphics.RenderEffect.createBlurEffect(
                        px, px, android.graphics.Shader.TileMode.CLAMP,
                    ).asComposeRenderEffect().also { blurStepCache[bucket] = it }
                }
            } else null
        }
    }
    LaunchedEffect(layout, activeLine, activeCue) {
        val measured = layout ?: return@LaunchedEffect
        val range = activeRange ?: return@LaunchedEffect
        if (range.last >= measured.layoutInput.text.length) return@LaunchedEffect
        focusNow(TranscriptFocusBounds(paragraph.index, activeLine, activeCue,
            measured.getLineTop(measured.getLineForOffset(range.first)), measured.getLineBottom(measured.getLineForOffset(range.last))))
    }
    LaunchedEffect(layout, selectedMatch) {
        val measured = layout ?: return@LaunchedEffect
        val match = selectedMatch?.takeIf { it.paragraph == paragraph.index && it.endExclusive <= measured.layoutInput.text.length } ?: return@LaunchedEffect
        searchNow(TranscriptSearchBounds(match, measured.getLineTop(measured.getLineForOffset(match.start)),
            measured.getLineBottom(measured.getLineForOffset(match.endExclusive - 1))))
    }
    // Keep one layout for selection, links and playback. Only the clipped ink changes as a line fades.
    val readingStyle = if (document.timed) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
        else MaterialTheme.typography.bodyLarge
    val readingColor = if (document.timed && searchMatches.isEmpty()) inactive else current
    val fade = remember(text) { Animatable(1f) }
    var lit by remember(text) { mutableStateOf(activeRange) }
    var leaving by remember(text) { mutableStateOf<IntRange?>(null) }
    LaunchedEffect(text, activeRange, device.calmMotion) {
        if (lit != activeRange) {
            leaving = lit
            lit = activeRange
            if (!device.calmMotion) {
                fade.snapTo(0f)
                fade.animateTo(1f, tween(260))
            } else fade.snapTo(1f)
        } else fade.snapTo(1f)
        leaving = null
    }
    val highlight = Modifier.drawWithCache {
        val measured = layout
        fun path(range: IntRange?) = if (measured != null && range != null && !range.isEmpty() &&
            range.first >= 0 && range.last < measured.layoutInput.text.length)
            measured.getPathForRange(range.first, range.last + 1) else null
        val previous = path(leaving)
        val next = path(lit)
        val decoration = if (contrast == BrinkContrastLevel.High) TextDecoration.Underline else null
        onDrawWithContent {
            drawContent()
            if (measured != null) {
                if (previous != null) clipPath(previous) {
                    drawText(measured, color = current.copy(alpha = 1f - fade.value), textDecoration = decoration)
                }
                if (next != null) clipPath(next) {
                    drawText(measured, color = current.copy(alpha = fade.value), textDecoration = decoration)
                }
            }
        }
    }
    if (hidden) Text(text, color = readingColor, style = readingStyle,
        modifier = Modifier.fillMaxWidth().then(veiled).clearAndSetSemantics {}, onTextLayout = { layout = it })
    else SelectionContainer {
        Text(text, color = readingColor, style = readingStyle,
            modifier = Modifier.fillMaxWidth().then(veiled).then(highlight),
            onTextLayout = { layout = it })
    }
}
