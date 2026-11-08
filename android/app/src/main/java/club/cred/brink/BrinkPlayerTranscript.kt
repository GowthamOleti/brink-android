package club.cred.brink

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.LinkInteractionListener
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.first

private data class TranscriptCueBounds(val cue: Int, val paragraph: Int, val top: Float, val bottom: Float)

/** Inline reading view: publisher-timed passages, not fabricated word-level alignment. */
@Composable
internal fun BrinkPlayerTranscript(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier = Modifier) {
    key(episode.id) { PlayerTranscriptReading(episode, state, model, modifier) }
}

@Composable
private fun PlayerTranscriptReading(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier) {
    val matching = state.transcriptEpisodeId == episode.id
    val cues = if (matching) state.transcript else emptyList()
    LaunchedEffect(episode.id) { if (state.transcriptEpisodeId != episode.id) model.loadTranscript(episode) }
    val document by produceState<BrinkTranscriptDocument?>(null, cues) {
        value = withContext(Dispatchers.Default) {
            val context = currentCoroutineContext()
            BrinkTranscriptPresentation.build(cues) { context.ensureActive() }
        }
    }
    // produceState keeps its previous value while restarting. Never show a document belonging
    // to the prior cue list, including while a retry replaces this episode's transcript.
    val ready = remember(document, cues) { document?.takeIf { it.source == cues } }
    val position by rememberUpdatedState(if (state.current?.id == episode.id) state.positionMs else -1L)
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
    Box(modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)) {
            when {
                !matching || state.transcriptLoading -> item {
                    Column(Modifier.fillMaxWidth().padding(vertical = 32.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        CircularProgressIndicator()
                        Text("Loading publisher transcript…", style = MaterialTheme.typography.bodyMedium)
                    }
                }
                state.transcriptError != null -> item {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Text("Transcript could not load", style = MaterialTheme.typography.titleLarge)
                        Text(state.transcriptError, style = MaterialTheme.typography.bodyLarge)
                        PrimaryAction("Retry", Icons.Default.Refresh) { model.loadTranscript(episode) }
                    }
                }
                cues.isEmpty() -> item {
                    EmptyCollection(if (episode.transcriptUrls.isEmpty()) "No publisher transcript" else "No readable transcript",
                        if (episode.transcriptUrls.isEmpty()) "This publisher has not included a transcript in its feed. Episode notes are still available."
                        else "The publisher's transcript does not contain readable text. You can retry or read the episode notes.", Icons.Default.Subtitles)
                    if (episode.transcriptUrls.isNotEmpty()) TextButton(onClick = { feedback(BrinkHaptic.Press); model.loadTranscript(episode) }) { Text("Retry") }
                }
                ready == null -> item { CircularProgressIndicator() }
                ready.paragraphs.isEmpty() -> item {
                    EmptyCollection("No readable transcript", "The publisher's transcript contains no readable text. Episode notes are still available.", Icons.Default.Subtitles)
                    TextButton(onClick = { feedback(BrinkHaptic.Press); model.loadTranscript(episode) }) { Text("Retry") }
                }
                else -> {
                    item(key = "reading-label") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Transcript", style = MaterialTheme.typography.titleLarge)
                            Text(if (ready.timed) "Publisher timing · Tap a passage to seek" else "Publisher text · This transcript has no timing information",
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(ready.paragraphs, key = { it.index }) { paragraph ->
                        TranscriptParagraph(paragraph, if (paragraph.phrases.any { it.cueIndex == activeCue }) activeCue else -1,
                            onActiveBounds = { bounds -> if (bounds.paragraph == activeParagraph) cueBounds = bounds },
                            seek = { start -> feedback(BrinkHaptic.Selection); model.seek(start) })
                    }
                }
            }
        }
        val background = MaterialTheme.colorScheme.background
        if (list.canScrollBackward) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(32.dp)
            .background(Brush.verticalGradient(listOf(background, background.copy(alpha = 0f)))))
        if (list.canScrollForward) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(40.dp)
            .background(Brush.verticalGradient(listOf(background.copy(alpha = 0f), background))))
        AnimatedVisibility(visible = !following && ready?.timed == true && activeCue >= 0,
            modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp)) {
            FilledTonalButton(onClick = { feedback(BrinkHaptic.Selection); following = true }) {
                Icon(Icons.Default.MyLocation, null); Spacer(Modifier.width(8.dp)); Text("Follow playback")
            }
        }
    }
}

@Composable
private fun TranscriptParagraph(paragraph: BrinkTranscriptParagraph, activeCue: Int, onActiveBounds: (TranscriptCueBounds) -> Unit, seek: (Long) -> Unit) {
    val seekNow by rememberUpdatedState(seek)
    val colors = MaterialTheme.colorScheme
    val text = remember(paragraph, activeCue, colors) {
        buildAnnotatedString {
            paragraph.phrases.forEachIndexed { index, phrase ->
                if (index > 0) append(' ')
                val active = phrase.cueIndex == activeCue
                val style = SpanStyle(
                    color = colors.onSurface.copy(alpha = if (active) 1f else .22f),
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Normal,
                )
                if (phrase.startMs != null) {
                    withLink(LinkAnnotation.Clickable("transcript:${phrase.cueIndex}",
                        styles = TextLinkStyles(style = style), linkInteractionListener = LinkInteractionListener { seekNow(phrase.startMs) })) {
                        append(phrase.text)
                    }
                } else {
                    pushStyle(style); append(phrase.text); pop()
                }
            }
        }
    }
    SelectionContainer {
        Text(text, style = MaterialTheme.typography.bodyLarge.copy(fontSize = 18.sp, lineHeight = 29.sp), modifier = Modifier.fillMaxWidth(),
            onTextLayout = { layout ->
                paragraph.phraseRange(activeCue)?.let { range ->
                    val first = layout.getLineForOffset(range.first)
                    val last = layout.getLineForOffset(range.last)
                    onActiveBounds(TranscriptCueBounds(activeCue, paragraph.index, layout.getLineTop(first), layout.getLineBottom(last)))
                }
            })
    }
}
