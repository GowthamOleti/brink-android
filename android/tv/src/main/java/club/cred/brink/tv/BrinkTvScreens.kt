package club.cred.brink.tv

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import club.cred.brink.BrinkAutoPlaySource
import club.cred.brink.BrinkArtworkSurface
import club.cred.brink.BrinkCatalogStore
import club.cred.brink.BrinkRepository
import club.cred.brink.BrinkState
import club.cred.brink.BrinkViewModel
import club.cred.brink.R
import club.cred.brink.Episode
import club.cred.brink.Show
import club.cred.brink.brinkEpisodeArtwork
import club.cred.brink.rememberArtworkColors
import club.cred.brink.rememberBrinkShowEpisodes
import club.cred.brink.rememberBrinkLocalNetworkAccess
import club.cred.brink.rememberEdgeArtworkTheme
import coil3.compose.AsyncImage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.material3.CircularProgressIndicator as PhoneProgress
import androidx.compose.material3.OutlinedTextField as PhoneTextField
import androidx.compose.material3.Text as PhoneText

@Composable
internal fun BrinkTvApp(model: BrinkViewModel, state: BrinkState, route: TvRoute, navigate: (TvRoute) -> Unit, back: () -> Unit) {
    when {
        state.loadFailed -> TvMessage("Your library could not be opened. Restart Brink to try again.")
        !state.loaded -> TvLoading()
        state.streamWarning != null -> TvStreamWarning(model, state.streamWarning!!, navigate)
        else -> key(route) {
            when (route) {
                TvRoute.Home -> TvHome(model, state, navigate)
                TvRoute.Search -> TvSearch(model, state, navigate)
                TvRoute.NowPlaying -> TvNowPlaying(model, state, navigate)
                TvRoute.About -> TvAbout()
                is TvRoute.Show -> TvShow(model, state, route.showId, navigate)
                is TvRoute.EpisodeDetails -> TvEpisode(model, state, route, navigate, back)
            }
        }
    }
}

@Composable
private fun TvLoading() = Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { PhoneProgress(color = MaterialTheme.colorScheme.onSurface) }

@Composable
private fun TvMessage(text: String) = Box(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin), contentAlignment = Alignment.Center) {
    Text(text, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Request initial D-pad focus once the target is laid out; never crash if it is gone. */
@Composable
private fun rememberInitialFocus(key: Any = Unit): FocusRequester {
    val requester = remember { FocusRequester() }
    LaunchedEffect(key) { runCatching { requester.requestFocus() } }
    return requester
}

private fun minutes(seconds: Long): String = when {
    seconds <= 0 -> ""
    seconds < 3600 -> "${(seconds + 59) / 60} min"
    else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
}

private fun clock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

private fun episodeStatus(episode: Episode, state: BrinkState): String {
    if (episode.id in state.completed) return "Played"
    val position = state.resumes[episode.id]?.positionMs ?: 0
    val total = episode.durationSeconds * 1000
    return if (position > 0 && total > position) "${minutes((total - position) / 1000)} left" else minutes(episode.durationSeconds)
}

@Composable
private fun Artwork(model: Any?, modifier: Modifier, corner: Int = 16) {
    AsyncImage(model = model, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(corner.dp)).background(MaterialTheme.colorScheme.surfaceVariant))
}

private fun Show.art(): Any = artworkUrl.ifBlank { null } ?: artwork
private fun Episode.art(): Any = artworkUrl.ifBlank { null } ?: artwork

/** TV form of the phone's "Stream on mobile data?" dialog (L04 cellular streaming warning). */
@Composable
private fun TvStreamWarning(model: BrinkViewModel, warning: club.cred.brink.BrinkStreamWarning, navigate: (TvRoute) -> Unit) {
    androidx.activity.compose.BackHandler { model.dismissStreamWarning() }
    val focus = rememberInitialFocus(warning)
    Column(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
        verticalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterVertically)) {
        Text("Stream on mobile data?", style = MaterialTheme.typography.headlineMedium)
        Text("${warning.episode.title} isn't downloaded. Streaming uses mobile data.", style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            TvAction("Stream", {
                if (model.confirmStreamWarning(warning)) navigate(TvRoute.NowPlaying)
            }, Modifier.focusRequester(focus), primary = true)
            if (club.cred.brink.BrinkPublisherVideo.canDownload(warning.episode)) {
                TvAction("Download", { model.dismissStreamWarning(); model.download(warning.episode) })
            }
            TvAction("Cancel", { model.dismissStreamWarning() })
        }
    }
}

// ---------------------------------------------------------------- Home / library

@Composable
private fun TvHome(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit) {
    val followed = remember(state.shows, state.followed) {
        state.shows.filter { it.id in state.followed && it.id != "local-files" }.sortedBy { it.title.lowercase() }
    }
    val current = state.current
    val upNext = remember(state.queue, current?.id, state.shows) {
        state.queue.asSequence().filter { it != current?.id }.take(12).mapNotNull(model::episodePreview).toList()
    }
    val focus = rememberInitialFocus()
    LazyVerticalGrid(GridCells.Adaptive(168.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
        horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Brink", style = MaterialTheme.typography.displaySmall, modifier = Modifier.weight(1f))
                TvAction("Search", { navigate(TvRoute.Search) }, Modifier.then(if (current == null) Modifier.focusRequester(focus) else Modifier))
                TvAction("About", { navigate(TvRoute.About) })
            }
        }
        if (current != null) item(span = { GridItemSpan(maxLineSpan) }) {
            TvTile(onClick = { navigate(TvRoute.NowPlaying) }, Modifier.fillMaxWidth().focusRequester(focus), focusedScale = 1.02f) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    Artwork(current.art(), Modifier.size(96.dp), corner = 12)
                    Column(Modifier.weight(1f)) {
                        Text(if (state.playing) "Now playing" else "Continue listening", style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(current.title, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(current.showTitle, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
        if (upNext.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text("Up Next", style = MaterialTheme.typography.titleLarge)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(20.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
                    items(upNext, key = { it.id }) { episode ->
                        Column(Modifier.width(220.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            TvTile(onClick = { navigate(TvRoute.EpisodeDetails(episode.id, episode)) }, Modifier.size(220.dp, 124.dp)) {
                                Artwork(episode.art(), Modifier.fillMaxSize(), corner = 0)
                            }
                            Text(episode.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) { Text("Your podcasts", style = MaterialTheme.typography.titleLarge) }
        if (followed.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) {
            Text("You aren't following any podcasts yet. Use Search to find shows to follow.",
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        items(followed, key = { it.id }) { show -> ShowCard(show) { navigate(TvRoute.Show(show.id)) } }
    }
}

@Composable
private fun ShowCard(show: Show, onClick: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TvTile(onClick = onClick, Modifier.fillMaxWidth().aspectRatio(1f)) { Artwork(show.art(), Modifier.fillMaxSize(), corner = 0) }
        Text(show.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

// ---------------------------------------------------------------- Search / follow

@Composable
private fun TvSearch(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(Unit) {
        if (query.trim().length >= 2) model.searchRemote(query, immediate = true) else model.loadDiscover()
    }
    DisposableEffect(Unit) { onDispose { model.stopSearch() } }
    val searching = query.trim().length >= 2
    val rows = if (searching) state.searchShows else state.discoveryShows
    val focus = rememberInitialFocus()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LazyVerticalGrid(GridCells.Adaptive(168.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
        horizontalArrangement = Arrangement.spacedBy(24.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            PhoneTextField(query, { query = it; model.searchRemote(it) }, Modifier.fillMaxWidth().focusRequester(focus)
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    if (key.action != KeyEvent.ACTION_DOWN || key.keyCode != KeyEvent.KEYCODE_DPAD_DOWN || rows.isEmpty())
                        return@onPreviewKeyEvent false
                    keyboard?.hide()
                    focusManager.moveFocus(FocusDirection.Down)
                },
                label = { PhoneText("Search podcasts") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { model.searchRemote(query, immediate = true) }))
        }
        val error = if (searching) state.searchError else state.discoveryError
        val busy = if (searching) state.searching else state.discovering
        item(span = { GridItemSpan(maxLineSpan) }) {
            when {
                busy && rows.isEmpty() -> PhoneProgress(color = MaterialTheme.colorScheme.onSurface)
                error != null && rows.isEmpty() -> Text(stringResource(error), style = MaterialTheme.typography.bodyLarge)
                rows.isEmpty() -> Text(if (searching) "No podcasts match \"${query.trim()}\"." else "Popular podcasts appear here.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Text(if (searching) "Results" else "Discover", style = MaterialTheme.typography.titleLarge)
            }
        }
        items(rows.take(60), key = { it.id }) { show ->
            ShowCard(show) { model.openShow(show.id)?.let { navigate(TvRoute.Show(it)) } }
        }
    }
}

// ---------------------------------------------------------------- Show

@Composable
private fun TvShow(model: BrinkViewModel, state: BrinkState, showId: String, navigate: (TvRoute) -> Unit) {
    var resolved by remember(showId) { mutableStateOf(showId) }
    DisposableEffect(showId) {
        resolved = model.openShow(showId) ?: showId
        onDispose { model.closeShowExcept() }
    }
    val show = state.shows.find { it.id == resolved } ?: return TvMessage("This podcast is unavailable.")
    val colors = rememberEdgeArtworkTheme(show.artwork, show.artworkUrl).colors
    ArtworkTheme(colors) {
        val listState = rememberLazyListState()
        val episodes = rememberBrinkShowEpisodes(show, "Episodes", state, model, listState, firstEpisodeRow = 1, includeGroupHeaders = false)
        val index = episodes.index
        val focus = rememberInitialFocus()
        Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
            horizontalArrangement = Arrangement.spacedBy(40.dp)) {
            Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Artwork(show.art(), Modifier.size(260.dp), corner = 20)
                Text(show.title, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val following = show.id in state.followed
                TvAction(if (following) "Following" else "Follow", { model.follow(show.id) }, Modifier.focusRequester(focus), primary = !following)
                if (show.id in state.loadingShows) Text("Checking for new episodes…", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.showLoadErrors[show.id]?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            }
            LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = listState, verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = PaddingValues(vertical = 8.dp, horizontal = 8.dp)) {
                item { Text(if (episodes.total > 0) "${episodes.total} episodes" else "Episodes", style = MaterialTheme.typography.titleLarge) }
                if (index != null) items(episodes.visibleCount, key = index::idAt) { position ->
                    val episode = episodes.previewAt(position)
                    if (episode == null) Spacer(Modifier.fillMaxWidth().height(80.dp))
                    else EpisodeTile(episode, state) { navigate(TvRoute.EpisodeDetails(episode.id, episode, BrinkAutoPlaySource.Show(show.id))) }
                }
                when {
                    episodes.error != null -> item { TvAction("Retry", episodes.retry) }
                    episodes.loading -> item { PhoneProgress(color = MaterialTheme.colorScheme.onSurface) }
                    episodes.hasMore -> item { TvAction("Load more episodes", episodes.more) }
                    episodes.visibleCount == 0 -> item { Text("No episodes yet.", style = MaterialTheme.typography.bodyLarge) }
                }
            }
        }
    }
}

@Composable
private fun EpisodeTile(episode: Episode, state: BrinkState, onClick: () -> Unit) {
    TvTile(onClick = onClick, Modifier.fillMaxWidth(), container = MaterialTheme.colorScheme.primaryContainer, focusedScale = 1.02f) {
        Row(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Column(Modifier.weight(1f)) {
                Text(episode.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onPrimaryContainer)
                Text(listOf(episode.date, episodeStatus(episode, state)).filter { it.isNotBlank() }.joinToString(" · "),
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = .72f))
            }
            if (episode.id == state.current?.id) Text(if (state.playing) "Playing" else "Paused", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onPrimaryContainer)
        }
    }
}

// ---------------------------------------------------------------- Episode

@Composable
private fun TvEpisode(model: BrinkViewModel, state: BrinkState, route: TvRoute.EpisodeDetails, navigate: (TvRoute) -> Unit, back: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val episode by produceState(route.preview ?: model.episodePreview(route.episodeId), route.episodeId) {
        if (value == null) value = try { withContext(Dispatchers.IO) { BrinkCatalogStore.preview(context, route.episodeId) } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    val preview = episode ?: return TvMessage("This episode is unavailable.")
    // Notes load once, on demand, off main; only plain paragraphs are retained.
    val notes by produceState<List<String>?>(null, preview.id) {
        value = try {
            withContext(Dispatchers.IO) {
                val full = if (preview.detailsLoaded) preview else BrinkRepository(context).episodeDetails(preview.id)
                plainParagraphs(full?.notesHtml?.ifBlank { null } ?: full?.description.orEmpty())
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { listOf("Episode notes could not load.") }
    }
    val isCurrent = state.current?.id == preview.id
    val queued = preview.id in state.queue
    val focus = rememberInitialFocus()
    Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
        horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        Column(Modifier.width(320.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Artwork(preview.art(), Modifier.size(240.dp), corner = 20)
            Text(preview.showTitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(preview.title, style = MaterialTheme.typography.headlineSmall, maxLines = 4, overflow = TextOverflow.Ellipsis)
            Text(listOf(preview.date, episodeStatus(preview, state)).filter { it.isNotBlank() }.joinToString(" · "),
                style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                val playLabel = when {
                    isCurrent && state.playing -> "Pause"
                    isCurrent -> "Resume"
                    preview.id in state.completed -> "Play again"
                    (state.resumes[preview.id]?.positionMs ?: 0) > 0 -> "Resume"
                    else -> "Play"
                }
                TvAction(playLabel, {
                    if (isCurrent) model.togglePlayback() else {
                        model.play(preview, source = route.source)
                        // A metered-network warning replaces playback until the viewer chooses.
                        if (model.state.value.streamWarning == null) navigate(TvRoute.NowPlaying)
                    }
                }, Modifier.focusRequester(focus), primary = true,
                    icon = { Icon(if (isCurrent && state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null) })
                if (!isCurrent && !queued) {
                    TvAction("Play next", { model.enqueue(preview, next = true) })
                    TvAction("Play last", { model.enqueue(preview) })
                } else if (queued) TvAction("Remove from Up Next", { model.removeQueued(preview.id) })
                TvAction(if (preview.id in state.completed) "Mark unplayed" else "Mark played", { model.markCompleted(preview.id) })
                TvAction("Show", { navigate(TvRoute.Show(preview.showId)) })
            }
            ReadableText(notes, Modifier.weight(1f))
        }
    }
}

private fun plainParagraphs(html: String): List<String> {
    if (html.isBlank()) return listOf("No episode notes.")
    val text = HtmlCompat.fromHtml(html.take(200_000), HtmlCompat.FROM_HTML_MODE_LEGACY).toString()
    return text.split(Regex("\\n\\s*\\n")).map { it.replace(Regex("[ \\t\\x0B\\f\\r]+"), " ").trim() }
        .filter { it.isNotBlank() && it != "￼" }.take(80).map { it.take(1_500) }.ifEmpty { listOf("No episode notes.") }
}

/**
 * D-pad cannot scroll plain text, so each paragraph is a focusable stop. Moving focus down the
 * list scrolls it; a light border shows where the reader is.
 */
@Composable
private fun ReadableText(paragraphs: List<String>?, modifier: Modifier = Modifier, monospace: Boolean = false) {
    if (paragraphs == null) { Box(modifier) { PhoneProgress(color = MaterialTheme.colorScheme.onSurface) }; return }
    LazyColumn(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp), contentPadding = PaddingValues(4.dp)) {
        items(paragraphs.size) { index ->
            val interaction = remember { MutableInteractionSource() }
            val focused by interaction.collectIsFocusedAsState()
            Text(paragraphs[index], style = MaterialTheme.typography.bodyLarge, fontFamily = if (monospace) FontFamily.Monospace else null,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .then(if (focused) Modifier.border(BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .5f)), RoundedCornerShape(12.dp)) else Modifier)
                    .focusable(interactionSource = interaction).padding(12.dp))
        }
    }
}

// ---------------------------------------------------------------- Now playing

@Composable
private fun TvNowPlaying(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit) {
    val episode = state.current ?: return TvMessage("Nothing is playing. Choose an episode from your podcasts.")
    val colors = rememberArtworkColors(episode.artwork, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player))
    ArtworkTheme(colors) {
        val focus = rememberInitialFocus(episode.id)
        val back = state.playbackSettings.skipBackSeconds
        val forward = state.playbackSettings.skipForwardSeconds
        Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
            horizontalArrangement = Arrangement.spacedBy(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Artwork(episode.art(), Modifier.size(340.dp), corner = 24)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text(episode.showTitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(episode.title, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                val position by model.playbackPosition.collectAsStateWithLifecycle()
                SeekBar(position, state.durationMs, onSeek = { delta -> model.skip(delta) }, back = back, forward = forward)
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvAction("${back}s", { model.skip(-back) }, icon = { Icon(Icons.Filled.FastRewind, "Skip back $back seconds") })
                    TvAction(if (state.playing || state.buffering) "Pause" else "Play", { model.togglePlayback() }, Modifier.focusRequester(focus),
                        primary = true, minWidth = 140.dp,
                        icon = { Icon(if (state.playing || state.buffering) Icons.Filled.Pause else Icons.Filled.PlayArrow, null) })
                    TvAction("${forward}s", { model.skip(forward) }, icon = { Icon(Icons.Filled.FastForward, "Skip forward $forward seconds") })
                    TvAction("%.1f×".format(state.speed).replace(".0×", "×"), {
                        val speeds = listOf(.8f, 1f, 1.2f, 1.5f, 2f)
                        model.setSpeed(speeds.firstOrNull { it > state.speed + .01f } ?: speeds.first())
                    })
                    TvAction("Episode", { navigate(TvRoute.EpisodeDetails(episode.id, episode)) })
                }
                if (state.buffering) Text("Buffering…", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.playbackError?.let { error ->
                    Text(error, style = MaterialTheme.typography.bodyLarge)
                    TvAction("Try again", { model.retryPlayback() })
                }
                val next = remember(state.queue, episode.id) {
                    state.queue.asSequence().filter { it != episode.id }.take(3).mapNotNull(model::episodePreview).toList()
                }
                if (next.isNotEmpty()) {
                    Text("Up Next", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 8.dp))
                    next.forEach { Text("${it.title} — ${it.showTitle}", style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        }
    }
}

/** Focusable progress bar: D-pad left/right skips by the configured intervals. */
@Composable
private fun SeekBar(positionMs: Long, durationMs: Long, onSeek: (Int) -> Unit, back: Int, forward: Int) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val fraction = if (durationMs > 0) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val ink = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth().onPreviewKeyEvent { event ->
            if (event.nativeKeyEvent.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
            when (event.nativeKeyEvent.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { onSeek(-back); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { onSeek(forward); true }
                else -> false
            }
        }.focusable(interactionSource = interaction), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.fillMaxWidth().height(if (focused) 12.dp else 6.dp).clip(RoundedCornerShape(50)).background(ink.copy(alpha = .2f))) {
            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary))
        }
        Row {
            Text(clock(positionMs), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            if (focused) Text("◀ ▶ to skip", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f))
            Text(if (durationMs > 0) "-" + clock(durationMs - positionMs) else "", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

// ---------------------------------------------------------------- About / licences

private val tvLicenses = listOf(
    "Notices" to "licenses/pocketcasts/NOTICES.txt", "MPL 2.0" to "licenses/pocketcasts/MPL-2.0.txt",
    "Google Sans Flex" to "licenses/google-sans/OFL.txt", "Haze" to "licenses/haze/LICENSE.txt", "Haze notices" to "licenses/haze/NOTICE.txt",
    "ZXing" to "licenses/zxing/LICENSE.txt", "ZXing notices" to "licenses/zxing/NOTICE.txt")

/** TV notices and local network access. */
@Composable
private fun TvAbout() {
    val context = LocalContext.current
    val (networkAllowed, requestNetwork) = rememberBrinkLocalNetworkAccess()
    var open by remember { mutableStateOf<Pair<String, String>?>(null) }
    val sources by produceState(emptyList<Pair<String, String>>()) {
        value = withContext(Dispatchers.IO) {
            context.assets.list("licenses/pocketcasts/sources").orEmpty().filter { it.endsWith(".kt.txt") }.sorted()
                .map { it.removeSuffix(".kt.txt") to "licenses/pocketcasts/sources/$it" }
        }
    }
    val version = remember { runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull().orEmpty() }
    Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin), horizontalArrangement = Arrangement.spacedBy(40.dp)) {
        val focus = rememberInitialFocus()
        LazyColumn(Modifier.width(340.dp).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(10.dp), contentPadding = PaddingValues(8.dp)) {
            item { Text("Brink for TV $version", style = MaterialTheme.typography.titleLarge) }
            item { Text("No account needed. Podcasts, progress and downloads stay on this TV.", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant) }
            if (!networkAllowed) item {
                TvAction(stringResource(R.string.brink_local_network_allow), requestNetwork)
            }
            item { Text("Open source licences", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp)) }
            items((tvLicenses + sources).size) { index ->
                val entry = (tvLicenses + sources)[index]
                TvTile(onClick = { open = entry }, Modifier.fillMaxWidth().then(if (index == 0) Modifier.focusRequester(focus) else Modifier)) {
                    Text(entry.first, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp))
                }
            }
        }
        val document = open
        if (document == null) Text("Choose a document.", style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        else {
            val paragraphs by produceState<List<String>?>(null, document) {
                value = try { withContext(Dispatchers.IO) {
                    context.assets.open(document.second).bufferedReader().use { it.readText() }.split(Regex("\\n\\s*\\n")).filter { it.isNotBlank() }
                } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { listOf("This document could not be loaded.") }
            }
            ReadableText(paragraphs, Modifier.weight(1f).fillMaxHeight(), monospace = document.second.endsWith(".kt.txt"))
        }
    }
}
