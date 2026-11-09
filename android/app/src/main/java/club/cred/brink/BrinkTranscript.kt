@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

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
            state.transcriptLoading -> item { BrinkLoadingIndicator() }
            state.transcriptError != null -> item {
                Text(state.transcriptError)
                PrimaryAction("Retry", Icons.Default.Refresh) { model.loadTranscript(episode) }
            }
            state.transcript.isEmpty() -> item { EmptyCollection("No publisher transcript", "This publisher does not provide a transcript in its feed. You can still read the episode notes.", Icons.Default.Subtitles) }
            else -> {
                item { OutlinedTextField(value = query, onValueChange = { query = it }, label = { Text("Find in transcript") }, leadingIcon = { Icon(Icons.Default.Search, null) }, singleLine = true, modifier = Modifier.fillMaxWidth()) }
                if (matches.isEmpty()) item { Text("No matching text") }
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
            state.chaptersLoading -> item { BrinkLoadingIndicator() }
            state.chaptersError != null -> item { Text(state.chaptersError); PrimaryAction("Retry", Icons.Default.Refresh) { model.loadChapters(episode) } }
            state.chapters.isEmpty() -> item { EmptyCollection("No chapters provided", "This publisher has not included chapter markers for this episode.", Icons.Default.Segment) }
            else -> itemsIndexed(state.chapters, key = { index, chapter -> "${chapter.startMs}-$index" }) { _, chapter ->
                Card(onClick = { haptic(false); model.seek(chapter.startMs) }, modifier = Modifier.fillMaxWidth()) {
                    ListItem(headlineContent = { Text(chapter.title) }, supportingContent = { Text(timestamp(chapter.startMs)) }, leadingContent = { Icon(Icons.Default.PlayArrow, null) })
                }
            }
        }
    }
}
