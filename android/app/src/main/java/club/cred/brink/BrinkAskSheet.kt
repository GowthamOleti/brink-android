@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import com.google.mlkit.genai.common.FeatureStatus
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

@Composable
internal fun BrinkAskSheet(episode: Episode, state: BrinkState, model: BrinkViewModel,
                           reader: BrinkTranscriptReaderState, close: () -> Unit) {
    val settings by rememberBrinkTranscriptSettings()
    val plus = rememberBrinkPlusUnlocked()
    val document = reader.document
    BrinkSheet(onDismiss = close) { dismiss ->
        BrinkSheetHeader(stringResource(R.string.brink_ask), dismiss, subtitle = episode.title, headerIcon = BrinkSymbols.AutoAwesome)
        Column(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            when {
                document != null && document.paragraphs.isNotEmpty() -> {
                    val mask = plus && settings.hideExplicitWords
                    val limit = plus && settings.avoidSpoilers && document.timed
                    key(document, mask, limit) {
                        AskConversation(document, mask, limit) { start ->
                            if (state.current?.id == episode.id) { model.seek(start); dismiss() }
                        }
                    }
                }
                state.transcriptEpisodeId != episode.id || state.transcriptLoading ||
                    (reader.cues.isNotEmpty() && document == null) -> LinearProgressIndicator(Modifier.fillMaxWidth())
                else -> {
                    BrinkListeningHint(stringResource(state.transcriptError ?: R.string.brink_ask_missing))
                    TextButton(onClick = { model.loadTranscript(episode) }) { Text(stringResource(R.string.brink_ask_retry)) }
                }
            }
        }
    }
}

@Composable
private fun ColumnScope.AskConversation(document: BrinkTranscriptDocument, mask: Boolean, limit: Boolean, seek: (Long) -> Unit) {
    var status by remember { mutableStateOf<Int?>(null) }
    var draft by remember { mutableStateOf("") }
    var turns by remember { mutableStateOf(emptyList<AskTurn>()) }
    var pending by remember { mutableStateOf<Job?>(null) }
    var downloading by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val position = LocalBrinkPlaybackPosition.current
    val list = rememberLazyListState()
    val ai = status == FeatureStatus.AVAILABLE
    val summary = stringResource(if (ai) R.string.brink_ask_summary else R.string.brink_ask_highlights)
    val topics = stringResource(R.string.brink_ask_topics)
    LaunchedEffect(Unit) { status = BrinkAsk.status() }
    fun send(text: String, overview: Boolean) {
        val question = text.trim()
        if (pending != null || question.isBlank()) return
        val through = if (limit) position.value else null
        val prior = turns.lastOrNull()?.takeIf { !limit }
        focus.clearFocus()
        pending = scope.launch {
            try {
                val turn = BrinkAsk.ask(document, question, overview, prior, through, mask, ai)
                turns = turns.takeLast(5) + turn
                if (!overview) draft = ""
                list.scrollToItem(0)
            } finally { pending = null }
        }
    }
    LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                if (status == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else {
                    Text(stringResource(if (ai) R.string.brink_ask_local else R.string.brink_ask_fallback),
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (limit) Text(stringResource(R.string.brink_ask_so_far), style = MaterialTheme.typography.labelLarge)
                    BrinkConnectedRow(if (ai) 2 else 1) { index, part ->
                        val prompt = if (index == 0) summary else topics
                        FilledTonalButton(onClick = { send(prompt, true) }, enabled = pending == null,
                            modifier = part.modifier.heightIn(min = 56.dp), shapes = part.buttonShapes, interactionSource = part.source,
                            contentPadding = PaddingValues(BrinkSpacing.space100)) {
                            Text(prompt, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                        }
                    }
                    if (downloading) BrinkListeningHint(stringResource(R.string.brink_ask_downloading))
                    else if (status == FeatureStatus.DOWNLOADABLE || status == FeatureStatus.DOWNLOADING) {
                        TextButton(onClick = {
                            downloading = true
                            scope.launch { status = BrinkAsk.status(download = true); downloading = false }
                        }, shapes = ButtonDefaults.shapes()) {
                            Icon(BrinkSymbols.Download, null)
                            Spacer(Modifier.width(BrinkSpacing.space100))
                            Text(stringResource(R.string.brink_ask_download))
                        }
                    }
                }
            }
        }
        items(turns.asReversed()) { turn ->
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                Text(turn.question, style = MaterialTheme.typography.titleLargeEmphasized)
                SelectionContainer {
                    Text(turn.answer ?: stringResource(when {
                        turn.sources.isEmpty() -> R.string.brink_ask_empty
                        ai -> R.string.brink_ask_failed
                        else -> R.string.brink_ask_passages
                    }))
                }
                for (passage in turn.sources) {
                    val time = passage.startMs
                    Surface(onClick = { if (time != null) seek(time) }, enabled = time != null,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium) {
                        Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space150)) {
                            if (time != null) Row(verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                                Icon(BrinkSymbols.PlayArrow, stringResource(R.string.brink_ui_play_436e61), Modifier.size(20.dp))
                                Text(BrinkShareLinks.clock(time), style = MaterialTheme.typography.labelLarge.brinkTabular())
                            }
                            Text(passage.text, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            }
        }
    }
    if (pending != null) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.brink_ask_wait), Modifier.weight(1f))
            TextButton(onClick = { pending?.cancel() }) { Text(stringResource(R.string.brink_ask_stop)) }
        }
    } else if (turns.isNotEmpty()) {
        TextButton(onClick = { turns = emptyList(); draft = "" }) { Text(stringResource(R.string.brink_ask_clear)) }
    }
    OutlinedTextField(draft, { draft = it.take(400) }, Modifier.fillMaxWidth(), enabled = pending == null,
        shape = MaterialTheme.shapes.extraLarge, placeholder = { Text(stringResource(R.string.brink_ask_hint)) }, maxLines = 3,
        trailingIcon = {
            FilledIconButton(onClick = { send(draft, false) }, enabled = draft.isNotBlank() && pending == null && status != null,
                shapes = IconButtonDefaults.shapes()) {
                Icon(BrinkSymbols.ArrowUpward, stringResource(R.string.brink_ask_send))
            }
        })
}
