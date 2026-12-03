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
import androidx.compose.ui.graphics.lerp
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import android.app.DownloadManager
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest

private data class TranscriptCueBounds(val cue: Int, val paragraph: Int, val top: Float, val bottom: Float)
private data class TranscriptSearchBounds(val match: BrinkTranscriptMatch, val top: Float, val bottom: Float)

/** Inline reading view: publisher-timed passages, not fabricated word-level alignment. */
@Composable
internal fun BrinkPlayerTranscript(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier = Modifier, contentInsets: PaddingValues = PaddingValues(0.dp)) {
    key(episode.id) { PlayerTranscriptReading(episode, state, model, modifier, contentInsets) }
}

@Composable
private fun PlayerTranscriptReading(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier, contentInsets: PaddingValues) {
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
    val downloadedAudio = state.downloads[episode.id]?.takeIf { it.status == DownloadManager.STATUS_SUCCESSFUL }?.localUri
    val deviceAvailable by produceState(false, needsDevice, downloadedAudio) {
        value = needsDevice && downloadedAudio != null && BrinkDeviceTranscriber.available()
    }
    val deviceRunning = deviceJob != null && deviceJob.phase !is BrinkDeviceTranscriptPhase.Done && deviceJob.phase !is BrinkDeviceTranscriptPhase.Failed
    val deviceFinished = deviceCues.isNotEmpty() && !deviceRunning && BrinkDeviceTranscriptStore.finished(context, episode.id).exists()
    fun startDevice() {
        val uri = downloadedAudio ?: return
        val file = BrinkDownloadCopyStore.fileForUri(context, episode.id, uri) ?: return
        BrinkDeviceTranscriber.start(context, episode.id, file)
    }
    val cues = publisherCues.ifEmpty { if (needsDevice) deviceCues else emptyList() }
    val onDevice = publisherCues.isEmpty() && cues.isNotEmpty()
    val offline = BrinkConnectivity.online.collectAsStateWithLifecycle().value == false
    LaunchedEffect(episode.id, episode.transcriptUrls) {
        if (!matching || cues.isEmpty()) model.loadTranscript(episode)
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
    var searchHeaderHeight by remember { mutableIntStateOf(0) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var searchQuery by rememberSaveable { mutableStateOf("") }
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
    var matchIndex by remember(normalizedQuery, ready) { mutableIntStateOf(0) }
    val selectedMatch = found?.matches?.getOrNull(matchIndex)
    val matchesByParagraph = remember(found) { found?.matches.orEmpty().groupBy { it.paragraph } }
    var searchBounds by remember(selectedMatch) { mutableStateOf<TranscriptSearchBounds?>(null) }
    val livePosition = LocalBrinkPlaybackPosition.current
    val position by produceState(-1L, ready, episode.id, state.playing, state.speed, livePosition) {
        val timed = ready?.takeIf { it.timed }
        if (timed == null) { value = -1L; return@produceState }
        val speed = state.speed.coerceIn(.5f, 5f)
        // Clock updates and seeks restart the cue timer, including after buffering.
        snapshotFlow { livePosition.value }.collectLatest {
            var current = model.transcriptPlaybackPosition(episode.id)
            value = current
            while (state.playing && current >= 0) {
                val next = timed.nextCueChangeAfter(current) ?: break
                delay(((next - current) / speed).toLong().coerceAtLeast(16))
                val observed = model.transcriptPlaybackPosition(episode.id)
                value = observed
                if (observed <= current) break
                current = observed
            }
        }
    }
    val activeCue by remember(ready) { derivedStateOf { ready?.activeCueAt(position) ?: -1 } }
    val activeParagraph = ready?.paragraphForCue(activeCue) ?: -1
    val list = rememberLazyListState()
    var following by rememberSaveable { mutableStateOf(true) }
    var autoScrolls by remember { mutableIntStateOf(0) }
    var cueBounds by remember { mutableStateOf<TranscriptCueBounds?>(null) }
    val marginPx = with(LocalDensity.current) { 24.dp.roundToPx() }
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
    LaunchedEffect(activeCue, activeParagraph, following, ready, cueBounds) {
        if (!following || activeParagraph < 0 || ready == null || dragging) return@LaunchedEffect
        val itemIndex = activeParagraph + 1 // the reading label is the first lazy item
        // Wait for the document's actual item layout, rather than scrolling its loading row.
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == ready.paragraphs.size + 1 }
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == itemIndex }
        val bounds = cueBounds?.takeIf { it.cue == activeCue && it.paragraph == activeParagraph }
        val height = (layout.viewportEndOffset - layout.viewportStartOffset).coerceAtLeast(1)
        autoScrolls++
        try {
            if (visible == null) list.animateScrollToItem(itemIndex, -height / 5)
            else if (bounds != null) {
                val top = visible.offset + bounds.top
                val bottom = visible.offset + minOf(bounds.bottom, bounds.top + height / 2f)
                if (top < layout.viewportStartOffset + marginPx || bottom > layout.viewportEndOffset - marginPx) {
                    list.animateScrollBy(top - (layout.viewportStartOffset + height / 5f))
                }
            }
        } finally { autoScrolls-- }
    }
    LaunchedEffect(selectedMatch, searchBounds, searchHeaderHeight) {
        val target = selectedMatch ?: return@LaunchedEffect
        val source = ready ?: return@LaunchedEffect
        snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == source.paragraphs.size + 1 }
        val itemIndex = target.paragraph + 1
        val layout = list.layoutInfo
        val visible = layout.visibleItemsInfo.firstOrNull { it.index == itemIndex }
        val desiredTop = maxOf(layout.viewportStartOffset, 0) + searchHeaderHeight + marginPx
        autoScrolls++
        try {
            if (visible == null) list.animateScrollToItem(itemIndex, -desiredTop)
            else searchBounds?.takeIf { it.match == target }?.let { bounds ->
                val top = visible.offset + bounds.top
                val bottom = visible.offset + bounds.bottom
                if (top < desiredTop || bottom > layout.viewportEndOffset - marginPx)
                    list.animateScrollBy(top - desiredTop)
            }
        } finally { autoScrolls-- }
    }
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = contentInsets.calculateTopPadding() + 16.dp, bottom = contentInsets.calculateBottomPadding() + 88.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            when {
                !matching || state.transcriptLoading -> item(key = "transcript-loading") {
                    BrinkTextSkeleton(paragraphs = 3)
                }
                state.transcriptError != null -> item {
                    if (offline) BrinkOfflineState(stringResource(R.string.brink_empty_offline_transcript), compact = true)
                    else EmptyCollection(stringResource(R.string.brink_ui_transcript_could_not_load_6e4dc2), stringResource(state.transcriptError),
                        Icons.Default.Subtitles, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { model.loadTranscript(episode) }
                    }
                }
                cues.isEmpty() && deviceRunning -> item(key = "device-transcript-progress") {
                    EmptyCollection(stringResource(R.string.brink_ui_transcribing_on_device), deviceStatus(deviceJob.phase),
                        Icons.Default.Subtitles, compact = true) {
                        DeviceTranscriptProgress(deviceJob.phase) { BrinkDeviceTranscriber.cancel(episode.id) }
                    }
                }
                cues.isEmpty() -> item {
                    val hasPublisherLink = episode.transcriptUrls.any(String::isNotBlank)
                    val failure = (deviceJob?.phase as? BrinkDeviceTranscriptPhase.Failed)?.message?.let { stringResource(it) }
                    EmptyCollection(
                        stringResource(if (hasPublisherLink) R.string.brink_ui_no_readable_transcript_7a8815 else R.string.brink_ui_no_publisher_transcript_652bd2),
                        failure ?: if (hasPublisherLink) stringResource(R.string.brink_ui_the_publisher_s_transcript_contains_no_readable_te_2f97f8)
                            else if (deviceAvailable) stringResource(R.string.brink_ui_transcribe_on_device_message) else "",
                        Icons.Default.Subtitles, compact = true,
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (hasPublisherLink) {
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
                        stringResource(R.string.brink_ui_the_publisher_s_transcript_contains_no_readable_te_2f97f8), Icons.Default.Subtitles, compact = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { model.loadTranscript(episode) }
                    }
                }
                else -> {
                    stickyHeader(key = "reading-label") {
                        Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background).onSizeChanged { searchHeaderHeight = it.height }.padding(vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(stringResource(R.string.brink_ui_transcript_721164), style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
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
                                ), Modifier.padding(end = 8.dp))
                                FilledTonalIconButton(onClick = {
                                    feedback(BrinkHaptic.Press)
                                    searchOpen = !searchOpen
                                    if (!searchOpen) searchQuery = ""
                                }, shapes = IconButtonDefaults.shapes()) {
                                    Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search,
                                        stringResource(if (searchOpen) R.string.brink_ui2_transcript_search_close else R.string.brink_ui2_transcript_search))
                                }
                            }
                            if (searchOpen) {
                                OutlinedTextField(value = searchQuery,
                                    onValueChange = { searchQuery = it.take(BrinkTranscriptSearch.MAX_QUERY_LENGTH) },
                                    label = { Text(stringResource(R.string.brink_ui_find_in_transcript_8e56ce)) }, singleLine = true,
                                    modifier = Modifier.fillMaxWidth(), leadingIcon = { Icon(Icons.Default.Search, null) },
                                    trailingIcon = { if (searchQuery.isNotEmpty()) IconButton(onClick = { searchQuery = "" }, shapes = IconButtonDefaults.shapes()) { Icon(Icons.Default.Close, stringResource(R.string.brink_ui_clear_transcript_search_7e52f8)) } })
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    val count = found?.matches?.size ?: 0
                                    Text(when {
                                        normalizedQuery.isEmpty() -> stringResource(if (onDevice) R.string.brink_ui2_transcript_search_this else R.string.brink_ui2_transcript_search_publisher)
                                        found == null -> stringResource(R.string.brink_ui2_searching)
                                        count == 0 -> stringResource(R.string.brink_library_no_matches)
                                        else -> stringResource(if (found.hasMore) R.string.brink_ui2_match_position_more else R.string.brink_ui2_match_position, matchIndex + 1, count)
                                    }, style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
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
                    items(ready.paragraphs, key = { it.index }) { paragraph ->
                        TranscriptParagraph(paragraph, if (paragraph.phrases.any { it.cueIndex == activeCue }) activeCue else -1,
                            onActiveBounds = { bounds -> if (bounds.paragraph == activeParagraph) cueBounds = bounds },
                            searchMatches = matchesByParagraph[paragraph.index].orEmpty(), selectedMatch = selectedMatch,
                            onSearchBounds = { searchBounds = it }, seek = { start -> feedback(BrinkHaptic.Selection); model.seek(start) })
                    }
                }
            }
        }
        val background = MaterialTheme.colorScheme.background
        if (list.canScrollBackward && !searchOpen) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(32.dp)
            .background(Brush.verticalGradient(listOf(background, background.copy(alpha = 0f)))))
        if (list.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(40.dp)
            .background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background))))
        val motion = MaterialTheme.motionScheme
        AnimatedVisibility(visible = !following && ready?.timed == true && activeCue >= 0,
            modifier = Modifier.align(Alignment.BottomCenter).padding(start = 16.dp, end = 16.dp, bottom = contentInsets.calculateBottomPadding() + 16.dp),
            enter = slideInVertically(motion.fastSpatialSpec()) { it / 2 } + fadeIn(motion.fastEffectsSpec()),
            exit = slideOutVertically(motion.fastSpatialSpec()) { it / 2 } + fadeOut(motion.fastEffectsSpec()),
        ) {
            FilledTonalButton(onClick = { feedback(BrinkHaptic.Selection); searchOpen = false; searchQuery = ""; following = true }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.MyLocation, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.brink_ui_follow_playback_3c732b))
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
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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

@Composable
private fun TranscriptParagraph(paragraph: BrinkTranscriptParagraph, activeCue: Int, onActiveBounds: (TranscriptCueBounds) -> Unit,
    searchMatches: List<BrinkTranscriptMatch>, selectedMatch: BrinkTranscriptMatch?,
    onSearchBounds: (TranscriptSearchBounds) -> Unit, seek: (Long) -> Unit) {
    val seekNow by rememberUpdatedState(seek)
    val colors = MaterialTheme.colorScheme
    // Phrases away from playback stay dimmed but readable on any artwork: at least 3:1 against the panel (a fixed
    // 22% ink was about 1.7:1). Full 4.5:1 would make them match the active phrase on mid-tone covers, where ink
    // itself is barely above that. Colour alone marks the active phrase; a bolder weight reflowed the paragraph
    // on every new cue.
    val inactive = remember(colors) {
        BrinkArtworkTones.actionFill(colors.background, lerp(colors.background, colors.onSurface, .22f), 3f)
    }
    val text = remember(paragraph, activeCue, colors, inactive, searchMatches, selectedMatch) {
        buildAnnotatedString {
            paragraph.phrases.forEachIndexed { index, phrase ->
                if (index > 0) append(' ')
                val active = phrase.cueIndex == activeCue
                val style = SpanStyle(color = if (active) colors.onSurface else inactive)
                if (phrase.startMs != null) {
                    withLink(LinkAnnotation.Clickable("transcript:${phrase.cueIndex}",
                        styles = TextLinkStyles(style = style), linkInteractionListener = LinkInteractionListener { seekNow(phrase.startMs) })) {
                        append(phrase.text)
                    }
                } else {
                    pushStyle(style); append(phrase.text); pop()
                }
            }
            // Underlines preserve the player's active-word opacity and avoid boxed highlights.
            searchMatches.forEach { match ->
                addStyle(SpanStyle(textDecoration = TextDecoration.Underline), match.start, match.endExclusive)
            }
        }
    }
    SelectionContainer {
        Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 29.sp), modifier = Modifier.fillMaxWidth(),
            onTextLayout = { layout ->
                selectedMatch?.takeIf { it.paragraph == paragraph.index }?.let { match ->
                    val first = layout.getLineForOffset(match.start)
                    val last = layout.getLineForOffset(match.endExclusive - 1)
                    onSearchBounds(TranscriptSearchBounds(match, layout.getLineTop(first), layout.getLineBottom(last)))
                }
                paragraph.phraseRange(activeCue)?.let { range ->
                    val first = layout.getLineForOffset(range.first)
                    val last = layout.getLineForOffset(range.last)
                    onActiveBounds(TranscriptCueBounds(activeCue, paragraph.index, layout.getLineTop(first), layout.getLineBottom(last)))
                }
            })
    }
}
