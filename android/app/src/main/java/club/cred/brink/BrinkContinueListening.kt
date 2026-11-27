@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun rememberBrinkContinueListening(state: BrinkState, model: BrinkViewModel, limit: Int? = null,
    enabled: Boolean = true, initial: List<Episode>? = null): List<Episode>? {
    val current = state.current?.id
    val items by produceState(initial, enabled, limit, state.catalogVersion, state.restoring, state.resumes, state.completed, state.archived, current) {
        try {
            value = if (!enabled) emptyList() else model.readCatalog { app, check ->
                BrinkInboxPolicy.continueListening(state.resumes, state.completed, state.archived, current, limit,
                    preview = { BrinkCatalogStore.preview(app, it) }, checkActive = check)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A catalog change restarts the read. */ }
    }
    return items
}

@Composable
internal fun BrinkContinueListeningHeading(onOpen: () -> Unit, smallLibrary: Boolean) {
    TextButton(onClick = onOpen, modifier = Modifier.fillMaxWidth().padding(start = BrinkSpacing.large, end = BrinkSpacing.large,
        top = if (smallLibrary) 0.dp else BrinkSpacing.gutter), contentPadding = PaddingValues(0.dp)) {
        Text(stringResource(R.string.brink_ui_continue_listening_7d9d58), Modifier.weight(1f),
            style = MaterialTheme.typography.titleLargeEmphasized, color = MaterialTheme.colorScheme.onSurface)
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
internal fun BrinkContinueListeningRail(episodes: List<Episode>, state: BrinkState, model: BrinkViewModel,
    open: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = (maxWidth - BrinkSpacing.large * 2 - BrinkSpacing.medium).coerceIn(1.dp, 328.dp)
        LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.large), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
            items(episodes, key = Episode::id) { episode ->
                var menu by remember { mutableStateOf(false) }
                val canResume = state.connected && !state.restoring && episode.id != state.current?.id
                val resume = { feedback(BrinkHaptic.Press); play(episode) }
                val position = state.resumes[episode.id]?.positionMs ?: 0
                val duration = BrinkQueueListeningTime.duration(episode.durationSeconds)
                val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                Surface(Modifier.width(width), shape = RoundedCornerShape(20.dp), color = MaterialTheme.colorScheme.surfaceContainerLow) {
                    Row(Modifier.fillMaxWidth().combinedClickable(enabled = canResume, onClickLabel = "Resume",
                        onLongClickLabel = "Episode actions", onClick = resume, onLongClick = { menu = true })
                        .padding(BrinkSpacing.medium),
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
                        Cover(episode.artwork, size = 56.dp, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home),
                            onClick = { show(episode.showId) })
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                            Text(episode.title, style = MaterialTheme.typography.titleSmallEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            Text(episode.showTitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                        Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(progress = { progress }, Modifier.size(36.dp), strokeWidth = 3.dp,
                                trackColor = MaterialTheme.colorScheme.outlineVariant)
                            IconButton(onClick = resume, enabled = canResume, shapes = IconButtonDefaults.shapes()) {
                                Icon(Icons.Default.PlayArrow, "Resume ${episode.title}", Modifier.size(20.dp))
                            }
                            BrinkContinueEpisodeMenu(menu, { menu = false }, episode, state, model, open, show)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkContinueListeningScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit,
    open: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    val episodes = rememberBrinkContinueListening(state, model)
    val listState = rememberLazyListState()
    var limit by rememberSaveable { mutableIntStateOf(BrinkEpisodePaging.PAGE_SIZE) }
    val total = episodes?.size ?: 0
    val count = minOf(total, limit)
    LaunchedEffect(listState, count, total) {
        if (count >= total) return@LaunchedEffect
        snapshotFlow {
            val info = listState.layoutInfo
            BrinkEpisodePaging.nearEnd(info.visibleItemsInfo.lastOrNull()?.index ?: -1, info.totalItemsCount)
        }.collect { nearEnd -> if (nearEnd) limit = BrinkEpisodePaging.next(limit, total) }
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = brinkPageContentPadding(top = 0.dp),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        item(key = "continue-toolbar") { BrinkDetailTopBar(stringResource(R.string.brink_continue_in_progress), onBack) }
        if (episodes == null) item("loading") {
            Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { BrinkLoadingIndicator() }
        } else if (episodes.isEmpty()) item("empty") {
            EmptyCollection(stringResource(R.string.brink_continue_empty), stringResource(R.string.brink_continue_empty_support),
                icon = Icons.Default.PauseCircleOutline)
        }
        if (episodes != null) items(count, key = { episodes[it].id }, contentType = { "resume" }) {
            val episode = episodes[it]
            var menu by remember { mutableStateOf(false) }
            BrinkFeedEpisodeCard(episode, state, BrinkArtworkSurface.Home, onOpen = { open(episode.id) },
                onShow = { show(episode.showId) }, modifier = Modifier.padding(horizontal = BrinkSpacing.large),
                trailing = {
                    Box {
                        FilledTonalIconButton(onClick = { menu = true }, shapes = IconButtonDefaults.shapes()) {
                            Icon(Icons.Default.MoreHoriz, "Options for ${episode.title}")
                        }
                        BrinkContinueEpisodeMenu(menu, { menu = false }, episode, state, model, open, show)
                    }
                }, footer = { BrinkEpisodeButtons(episode, state, model, { play(episode) }, playLabel = "Resume", showQueue = false, height = 48.dp) })
        }
    }
}

@Composable
private fun BrinkContinueEpisodeMenu(expanded: Boolean, close: () -> Unit, episode: Episode, state: BrinkState,
    model: BrinkViewModel, open: (String) -> Unit, show: (String) -> Unit) {
    val editable = state.loaded && !state.loadFailed && !state.restoring && !state.bulkWorking
    DropdownMenu(expanded, onDismissRequest = close) {
        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) }, enabled = editable && state.connected,
            leadingIcon = { Icon(Icons.Default.PlaylistPlay, null) }, onClick = { close(); model.enqueue(episode, true) })
        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) }, enabled = editable && state.connected,
            leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) }, onClick = { close(); model.enqueue(episode) })
        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_add_to_playlist_5d0200)) }, enabled = editable,
            onClick = { close(); model.requestPlaylist(episode.id) })
        DropdownMenuItem(text = { Text(brinkUiLabel("Mark played")) }, enabled = editable, onClick = { close(); model.markCompleted(episode.id) })
        if (episode.showId != "local-files") DropdownMenuItem(text = { Text(brinkUiLabel("Archive")) }, enabled = editable,
            onClick = { close(); model.archiveFromInbox(listOf(episode.id)) })
        DropdownMenuItem(text = { Text(brinkUiLabel("Episode info")) }, onClick = { close(); open(episode.id) })
        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) }, onClick = { close(); show(episode.showId) })
        DropdownMenuItem(text = { Text(stringResource(R.string.brink_continue_remove)) }, enabled = editable,
            leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null) }, onClick = { close(); model.removeFromContinueListening(episode.id) })
    }
}
