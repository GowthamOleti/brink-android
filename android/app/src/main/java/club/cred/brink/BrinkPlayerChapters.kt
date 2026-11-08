@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private fun chapterSource(episode: Episode, state: BrinkState): List<Chapter> =
    if (state.chaptersEpisodeId == episode.id) state.chapters else episode.chapters

private fun chapterDuration(episode: Episode, state: BrinkState): Long =
    if (state.current?.id == episode.id && state.durationMs > 0) state.durationMs
    else episode.durationSeconds.coerceIn(0L, Long.MAX_VALUE / 1000) * 1000

/** Only the active episode's current chapter may supply its artwork. Root owns episode fallback. */
internal fun playerChapterArtworkUrl(episode: Episode, state: BrinkState): String? {
    if (state.current?.id != episode.id) return null
    return BrinkChapterArtworkPolicy.activeArtwork(chapterSource(episode, state), state.positionMs, chapterDuration(episode, state))
}

internal fun hasPlayerChapters(episode: Episode, state: BrinkState): Boolean =
    chapterSource(episode, state).any { it.startMs >= 0 && (chapterDuration(episode, state) <= 0 || it.startMs < chapterDuration(episode, state)) }

/** Use in the episode-title fallback branch. Navigation and sheet also guard their own loader. */
@Composable
internal fun BrinkPlayerChapterLoader(episode: Episode, state: BrinkState, model: BrinkViewModel) {
    LaunchedEffect(episode.id) { if (state.chaptersEpisodeId != episode.id) model.loadChapters(episode) }
}

@Composable
internal fun BrinkChapterNavigation(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier = Modifier) {
    BrinkPlayerChapterLoader(episode, state, model)
    val source = chapterSource(episode, state)
    val duration = chapterDuration(episode, state)
    val timeline = remember(source, duration) { BrinkChapterTimeline(source, duration) }
    val progress = timeline.at(if (state.current?.id == episode.id) state.positionMs else 0L)
    var sheet by remember(episode.id) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val title = progress.current?.title?.ifBlank { "Chapter ${progress.index + 1}" } ?: episode.title
    val loading = state.chaptersEpisodeId != episode.id || state.chaptersLoading
    val error = state.chaptersError.takeIf { state.chaptersEpisodeId == episode.id }
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ChapterArrow(previous = true, enabled = state.connected && progress.previous != null,
            progress = progress.elapsed, chapter = progress.previous) {
            progress.previous?.let { feedback(BrinkHaptic.Selection); model.seek(it.startMs) }
        }
        TextButton(onClick = { feedback(BrinkHaptic.Press); sheet = true }, modifier = Modifier.weight(1f)
            .semantics { stateDescription = if (progress.current != null) "Chapter ${progress.index + 1} of ${timeline.chapters.size}" else "Open chapters" }) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleLarge, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(when {
                    error != null -> "Chapters unavailable · retry"
                    loading && timeline.chapters.isEmpty() -> "Loading chapters…"
                    timeline.chapters.isEmpty() -> "No publisher chapters"
                    progress.current == null -> "Before chapter 1 · ${timeline.chapters.size} chapters"
                    else -> "Chapter ${progress.index + 1} of ${timeline.chapters.size}"
                }, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center)
            }
        }
        ChapterArrow(previous = false, enabled = state.connected && progress.next != null,
            progress = progress.elapsed, chapter = progress.next) {
            progress.next?.let { feedback(BrinkHaptic.Selection); model.seek(it.startMs) }
        }
    }
    if (sheet) BrinkPlayerChapterSheet(episode, state, model, onDismiss = { sheet = false })
}

@Composable
private fun ChapterArrow(previous: Boolean, enabled: Boolean, progress: Float,
    chapter: Chapter?, onClick: () -> Unit) {
    Box(Modifier.size(64.dp), contentAlignment = Alignment.Center) {
        if (!previous) CircularProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxSize().clearAndSetSemantics { },
            color = MaterialTheme.colorScheme.primary.copy(alpha = if (enabled) 1f else .38f),
            trackColor = MaterialTheme.colorScheme.primaryContainer)
        FilledTonalIconButton(onClick = onClick, enabled = enabled, modifier = Modifier.size(48.dp)
            .semantics { contentDescription = if (chapter != null) "${if (previous) "Previous" else "Next"} chapter: ${chapter.title}" else "No ${if (previous) "previous" else "next"} chapter" },
            shapes = IconButtonDefaults.shapes()) {
            Icon(if (previous) Icons.AutoMirrored.Filled.ArrowBack else Icons.AutoMirrored.Filled.ArrowForward, null)
        }
    }
}

/** Public slot for the player's Chapters pill; the native sheet owns drag, scrim and back dismissal. */
@Composable
internal fun BrinkPlayerChapterSheet(episode: Episode, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    BrinkPlayerChapterLoader(episode, state, model)
    val source = chapterSource(episode, state)
    val duration = chapterDuration(episode, state)
    val timeline = remember(source, duration) { BrinkChapterTimeline(source, duration) }
    val progress = timeline.at(if (state.current?.id == episode.id) state.positionMs else 0L)
    val loading = state.chaptersEpisodeId != episode.id || state.chaptersLoading
    val error = state.chaptersError.takeIf { state.chaptersEpisodeId == episode.id }
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    val height = LocalConfiguration.current.screenHeightDp.dp * .8f
    ModalBottomSheet(onDismissRequest = onDismiss, sheetState = sheet,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.fillMaxWidth().heightIn(max = height)) {
            Text("Chapters", style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.padding(horizontal = 24.dp).padding(bottom = 16.dp))
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false),
                contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (loading) item(key = "loading") {
                    Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CircularProgressIndicator(Modifier.size(24.dp)); Text("Loading chapters…")
                    }
                }
                if (error != null) item(key = "error") {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(error, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); model.loadChapters(episode) }, shapes = ButtonDefaults.shapes()) {
                            Icon(Icons.Default.Refresh, null); Spacer(Modifier.width(8.dp)); Text("Retry")
                        }
                    }
                }
                if (!loading && error == null && timeline.chapters.isEmpty()) item(key = "empty") {
                    Text("This publisher has not included chapter markers for this episode.",
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(timeline.chapters, key = { _, chapter -> chapter.startMs }) { index, chapter ->
                    ListItem(selected = index == progress.index,
                        onClick = {
                            feedback(BrinkHaptic.Selection)
                            model.seek(chapter.startMs)
                            scope.launch { sheet.hide(); onDismiss() }
                        }, enabled = state.connected,
                        leadingContent = {
                            if (BrinkChapterArtworkPolicy.remoteUrl(chapter.artworkUrl) != null) {
                                Cover(episode.artwork, artworkUrl = chapter.artworkUrl, size = 48.dp)
                            } else Text((index + 1).toString(), style = MaterialTheme.typography.labelLarge)
                        },
                        supportingContent = { Text(timestamp(chapter.startMs)) },
                        trailingContent = { if (index == progress.index) Icon(Icons.Default.Check, "Current chapter") },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
                        Text(chapter.title.ifBlank { "Chapter ${index + 1}" }, color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}
