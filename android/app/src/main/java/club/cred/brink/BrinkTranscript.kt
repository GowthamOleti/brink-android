@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
internal fun TranscriptPanel(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    LaunchedEffect(episode.id) { if (state.transcriptEpisodeId != episode.id) model.loadTranscript(episode) }
    val haptic = LocalBrinkHaptic.current
    var query by rememberSaveable(episode.id) { mutableStateOf("") }
    val matches = remember(state.transcript, query) { state.transcript.filter { query.isBlank() || it.text.contains(query, true) } }
    val live = LocalBrinkPlaybackPosition.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            state.transcriptLoading -> item { BrinkTextSkeleton(paragraphs = 3) }
            state.transcriptError != null -> item {
                Text(state.transcriptError)
                PrimaryAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { model.loadTranscript(episode) }
            }
            state.transcript.isEmpty() -> item { EmptyCollection(stringResource(R.string.brink_ui_no_publisher_transcript_652bd2), stringResource(R.string.brink_ui_this_publisher_does_not_provide_a_transcript_in_it_8f8041), Icons.Default.Subtitles) }
            else -> {
                item { OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text(stringResource(R.string.brink_ui_find_in_transcript_8e56ce)) }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                if (matches.isEmpty()) item { Text(stringResource(R.string.brink_ui_no_matching_text_37256f)) }
                itemsIndexed(matches, key = { index, cue -> "${cue.startMs}-$index" }) { _, cue ->
                    val active by remember(cue, live) { derivedStateOf { live.value >= cue.startMs && live.value < cue.endMs } }
                    Card(onClick = { haptic(false); model.seek(cue.startMs) }, modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = if (active) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(timestamp(cue.startMs), style = MaterialTheme.typography.labelMedium)
                            Text(cue.text, style = MaterialTheme.typography.bodyLarge)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ChaptersPanel(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    LaunchedEffect(episode.id) { if (state.chaptersEpisodeId != episode.id) model.loadChapters(episode) }
    val haptic = LocalBrinkHaptic.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        when {
            state.chaptersLoading -> item { BrinkRowSkeletons(artworkSize = 24.dp) }
            state.chaptersError != null -> item { Text(state.chaptersError); PrimaryAction(stringResource(R.string.brink_ui_retry_942087), Icons.Default.Refresh) { model.loadChapters(episode) } }
            state.chapters.isEmpty() -> item { EmptyCollection(stringResource(R.string.brink_ui_no_chapters_provided_1d1580), stringResource(R.string.brink_ui_this_publisher_has_not_included_chapter_markers_fo_c1ee9f), Icons.Default.Segment) }
            else -> itemsIndexed(state.chapters, key = { index, chapter -> "${chapter.startMs}-$index" }) { _, chapter ->
                Card(onClick = { haptic(false); model.seek(chapter.startMs) }, modifier = Modifier.fillMaxWidth()) {
                    ListItem(headlineContent = { Text(chapter.title) }, supportingContent = { Text(timestamp(chapter.startMs)) }, leadingContent = { Icon(Icons.Default.PlayArrow, null) })
                }
            }
        }
    }
}
