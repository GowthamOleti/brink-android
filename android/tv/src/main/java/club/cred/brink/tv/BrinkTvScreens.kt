package club.cred.brink.tv

import android.view.KeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import club.cred.brink.BrinkSearchPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.text.HtmlCompat
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import club.cred.brink.BrinkAutoPlaySource
import club.cred.brink.BrinkCatalogStore
import club.cred.brink.BrinkRepository
import club.cred.brink.BrinkShowFilter
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkState
import club.cred.brink.BrinkQueueListeningTime
import club.cred.brink.BrinkQueueDuration
import club.cred.brink.BrinkViewModel
import club.cred.brink.Episode
import club.cred.brink.Show
import club.cred.brink.rememberBrinkDeviceProfile
import club.cred.brink.rememberBrinkShowEpisodes
import club.cred.brink.rememberEdgeArtworkTheme
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.material3.CircularProgressIndicator as PhoneProgress
import androidx.compose.material3.OutlinedTextField as PhoneTextField
import androidx.compose.material3.Text as PhoneText

// ---------------------------------------------------------------- Shared pieces

@Composable
internal fun TvLoading(modifier: Modifier = Modifier) =
    Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) { PhoneProgress(color = MaterialTheme.colorScheme.onSurface) }

@Composable
internal fun TvMessage(text: String) = Box(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin), contentAlignment = Alignment.Center) {
    Text(text, style = MaterialTheme.typography.headlineSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** False while the top tab row has focus: a page opened by focusing its tab must not pull focus off the tabs. */
internal val LocalTvContentFocus = compositionLocalOf { true }

/**
 * Remembers which card had focus on a page, so Back returns to it. One instance per route key, held by
 * the shell for as long as the route is on the stack; requesters are created as cards compose.
 */
internal class TvFocusRestore {
    private val requesters = HashMap<String, FocusRequester>()
    var saved: String? = null
        private set
    fun requester(key: String): FocusRequester = requesters.getOrPut(key) { FocusRequester() }
    fun focused(key: String) { saved = key }
    fun savedRequester(): FocusRequester? = saved?.let(requesters::get)
}

internal val LocalTvFocusRestore = staticCompositionLocalOf<TvFocusRestore?> { null }

/** Marks a card as the one to refocus when the viewer comes back to this page. */
@Composable
internal fun Modifier.tvRestorable(key: String): Modifier {
    val restore = LocalTvFocusRestore.current ?: return this
    return focusRequester(restore.requester(key)).onFocusChanged { if (it.isFocused) restore.focused(key) }
}

/**
 * Initial D-pad focus for a page: the card focused before leaving it, else [requester]'s target. Skipped while the
 * tab row has focus. Never crashes if the target is gone.
 */
@Composable
internal fun rememberInitialFocus(key: Any = Unit): FocusRequester {
    val requester = remember { FocusRequester() }
    val allowed = LocalTvContentFocus.current
    val restore = LocalTvFocusRestore.current
    LaunchedEffect(key) {
        if (!allowed) return@LaunchedEffect
        val saved = restore?.savedRequester()
        if (saved != null && saved.focusWhenAttached(tries = 10)) return@LaunchedEffect
        requester.focusWhenAttached()
    }
    return requester
}

/** Lazy rows attach their items a frame or two after composition; retry briefly instead of losing focus. */
internal suspend fun FocusRequester.focusWhenAttached(tries: Int = 30): Boolean {
    // TV Material surfaces collect focus interactions in an effect; focus that arrives before it starts collecting
    // leaves the control focused but drawn unfocused. Two frames lets those collectors start first.
    repeat(2) { androidx.compose.runtime.withFrameNanos { } }
    repeat(tries) {
        if (runCatching { requestFocus() }.getOrDefault(false)) return true
        kotlinx.coroutines.delay(50)
    }
    return false
}

internal fun minutes(seconds: Long): String = when {
    seconds <= 0 -> ""
    seconds < 3600 -> "${(seconds + 59) / 60} min"
    else -> "${seconds / 3600} h ${(seconds % 3600) / 60} min"
}

internal fun clock(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

internal fun episodeStatus(episode: Episode, state: BrinkState): String {
    if (episode.id in state.completed) return "Played"
    val position = state.resumes[episode.id]?.positionMs ?: 0
    val total = BrinkQueueListeningTime.duration(episode.durationSeconds)
    if (position <= 0) return minutes(episode.durationSeconds)
    if (total <= position) return "Resume at ${clock(position)}"
    val left = BrinkQueueListeningTime.remaining(BrinkQueueDuration(episode.id, episode.showId, total),
        state.resumes, state.completed, state.playbackSettings.speed, state.showPreferences,
        state.playbackSettings.adjustRemainingTime) ?: return ""
    return "${minutes((left / 1000).coerceAtLeast(1))} left"
}

/** Listening progress for a card bar; null when the episode is unstarted or finished. */
internal fun progressOf(episode: Episode, state: BrinkState): Float? {
    if (episode.id in state.completed) return null
    val position = state.resumes[episode.id]?.positionMs ?: return null
    val total = BrinkQueueListeningTime.duration(episode.durationSeconds)
    return if (total <= 0 || position <= 0) null else (position.toFloat() / total).coerceIn(.02f, 1f)
}

internal fun episodeMeta(episode: Episode, state: BrinkState) =
    listOf(episode.date, episodeStatus(episode, state)).filter { it.isNotBlank() }.joinToString(" · ")

/** Artwork decoded at a bounded size: TV panels are large but many TVs have 1–2 GB of RAM. */
@Composable
internal fun Artwork(model: Any?, modifier: Modifier, corner: Dp = 16.dp, decodePx: Int = 320) {
    val context = LocalPlatformContext.current
    val request = remember(model, decodePx) { ImageRequest.Builder(context).data(model).size(decodePx, decodePx).build() }
    AsyncImage(model = request, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = modifier.clip(RoundedCornerShape(corner)).background(MaterialTheme.colorScheme.surfaceVariant))
}

internal fun Show.art(): Any = artworkUrl.ifBlank { null } ?: artwork
internal fun Episode.art(): Any = artworkUrl.ifBlank { null } ?: artwork

/** Thin listening-progress bar; the saturated accent is reserved for progress. */
@Composable
internal fun TvProgress(fraction: Float, modifier: Modifier = Modifier) {
    Box(modifier.height(4.dp).clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = .24f))) {
        Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().clip(RoundedCornerShape(50)).background(MaterialTheme.colorScheme.primary))
    }
}

/** Square show tile with its title underneath. */
@Composable
internal fun ShowCard(show: Show, onClick: () -> Unit, modifier: Modifier = Modifier, onFocus: (() -> Unit)? = null,
    restoreKey: String = "show:${show.id}") {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        TvTile(onClick = onClick, Modifier.fillMaxWidth().aspectRatio(1f).tvRestorable(restoreKey)
            .then(if (onFocus != null) Modifier.onFocusChanged { if (it.isFocused) onFocus() } else Modifier)) {
            Artwork(show.art(), Modifier.fillMaxSize(), corner = 0.dp)
        }
        Text(show.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

/** Square episode tile with progress, title and show underneath. */
@Composable
internal fun EpisodeCard(episode: Episode, state: BrinkState, onClick: () -> Unit, modifier: Modifier = Modifier,
    width: Dp = 176.dp, onFocus: (() -> Unit)? = null, onLongClick: (() -> Unit)? = null, restoreKey: String = "episode:${episode.id}") {
    Column(modifier.width(width), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        TvTile(onClick = onClick, onLongClick = onLongClick, modifier = Modifier.fillMaxWidth().aspectRatio(1f).tvRestorable(restoreKey)
            .then(if (onFocus != null) Modifier.onFocusChanged { if (it.isFocused) onFocus() } else Modifier)) {
            Artwork(episode.art(), Modifier.fillMaxSize(), corner = 0.dp)
            progressOf(episode, state)?.let { fraction ->
                TvProgress(fraction, Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(BrinkSpacing.space100))
            }
        }
        Text(episode.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(episode.showTitle, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** TV form of the phone's "Stream on mobile data?" dialog (L04 cellular streaming warning). */
@Composable
internal fun TvStreamWarning(model: BrinkViewModel, warning: club.cred.brink.BrinkStreamWarning, navigate: (TvRoute) -> Unit) {
    androidx.activity.compose.BackHandler { model.dismissStreamWarning() }
    val focus = rememberInitialFocus(warning)
    Column(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250, Alignment.CenterVertically)) {
        Text("Stream on mobile data?", style = MaterialTheme.typography.headlineMedium)
        Text("${warning.episode.title} isn't downloaded. Streaming uses mobile data.", style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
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

// ---------------------------------------------------------------- Search / follow

/** [query] is hoisted so remote search and "search for … on Brink" can fill it in. */
@Composable
internal fun TvSearch(model: BrinkViewModel, state: BrinkState, query: String, onQuery: (String) -> Unit, navigate: (TvRoute) -> Unit) {
    LaunchedEffect(Unit) {
        if (query.trim().length >= 2) model.searchRemote(query, immediate = true) else model.loadDiscover()
    }
    var resolving by remember { mutableStateOf(false) }
    DisposableEffect(query) { onDispose { if (resolving) { model.cancelEpisodeResolution(); resolving = false } } }
    DisposableEffect(Unit) { onDispose { model.stopSearch() } }
    val searching = query.trim().length >= 2
    val matches = searching && state.searchQuery == BrinkSearchPolicy.requestKey(query)
    val rows = if (!searching) state.discoveryShows else if (matches) state.searchShows else emptyList()
    val results = if (matches) state.searchEpisodes else emptyList()
    var episodesOnly by rememberSaveable(query) { mutableStateOf(false) }
    val showEpisodes = results.isNotEmpty() && (episodesOnly || rows.isEmpty())
    val focus = rememberInitialFocus()
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    // A query that arrived with the page (voice, "search on Brink") shows its results, not the on-screen keyboard
    // that focusing the field raises. The delay outlasts the initial focus request.
    LaunchedEffect(Unit) {
        if (!searching) return@LaunchedEffect
        repeat(3) { delay(150); keyboard?.hide() }
    }
    LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize(),
        contentPadding = PaddingValues(horizontal = TvHorizontalMargin, vertical = BrinkSpacing.space200),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space300), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space250)) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            PhoneTextField(query, { onQuery(it); model.searchRemote(it); if (it.trim().length < 2) model.loadDiscover() }, Modifier.fillMaxWidth().focusRequester(focus)
                .onPreviewKeyEvent { event ->
                    val key = event.nativeKeyEvent
                    if (key.action != KeyEvent.ACTION_DOWN || key.keyCode != KeyEvent.KEYCODE_DPAD_DOWN)
                        return@onPreviewKeyEvent false
                    keyboard?.hide()
                    focusManager.moveFocus(FocusDirection.Down)
                },
                label = { PhoneText("Search podcasts — or use the mic on your keyboard") }, singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { model.searchRemote(query, immediate = true); keyboard?.hide() }))
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(BrinkSpacing.space100),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                if (!searching) {
                    listOf("Comedy", "History", "Science", "True crime", "Business", "Sports", "Technology").forEach { topic ->
                        TvAction(topic, { keyboard?.hide(); onQuery(topic); model.searchRemote(topic, immediate = true) })
                    }
                } else {
                    TvAction("Podcasts (${rows.size})", { episodesOnly = false }, primary = !showEpisodes, enabled = rows.isNotEmpty())
                    TvAction("Episodes (${results.size})", { episodesOnly = true }, primary = showEpisodes, enabled = results.isNotEmpty())
                    TvAction("Clear", { onQuery(""); model.searchRemote(""); model.loadDiscover(); focus.requestFocus() })
                }
            }
        }
        val error = if (searching) state.searchError else state.discoveryError
        val busy = if (searching) state.searching else state.discovering
        item(span = { GridItemSpan(maxLineSpan) }) {
            when {
                showEpisodes -> Text(state.searchCorrection?.let { "Episodes for “$it”" } ?: "Episodes", style = MaterialTheme.typography.titleLarge)
                busy && rows.isEmpty() -> PhoneProgress(color = MaterialTheme.colorScheme.onSurface)
                error != null && rows.isEmpty() -> TvAction("Try again", {
                    if (searching) model.searchRemote(query, immediate = true) else model.loadDiscover(force = true)
                })
                rows.isEmpty() -> Text(if (searching) "No podcasts match \"${query.trim()}\"." else "Popular podcasts appear here.",
                    style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else -> Text(if (searching) "Results" else "Popular podcasts", style = MaterialTheme.typography.titleLarge)
            }
        }
        if (showEpisodes) items(results.size, span = { GridItemSpan(maxLineSpan) }) { index ->
            val result = results[index]
            TvTile(onClick = {
                resolving = true
                model.resolveLink(result.request) { id ->
                    resolving = false
                    navigate(TvRoute.EpisodeDetails(id))
                }
            }, modifier = Modifier.fillMaxWidth().tvRestorable("search:$query:$index"), focusedScale = 1.02f) {
                Row(Modifier.padding(BrinkSpacing.space150), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                    Artwork(result.artworkUrl, Modifier.size(72.dp), decodePx = 160)
                    Column(Modifier.weight(1f)) {
                        Text(result.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(listOf(result.showTitle, minutes(result.durationMs / 1000)).filter(String::isNotBlank).joinToString(" · "),
                            style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } else items(rows.take(60), key = { it.id }) { show ->
            ShowCard(show, { model.openShow(show.id)?.let { navigate(TvRoute.Show(it)) } })
        }
    }
}

// ---------------------------------------------------------------- Show

@Composable
internal fun TvShow(model: BrinkViewModel, state: BrinkState, showId: String, navigate: (TvRoute) -> Unit) {
    var resolved by remember(showId) { mutableStateOf(showId) }
    DisposableEffect(showId) {
        resolved = model.openShow(showId) ?: showId
        onDispose { model.closeShowExcept() }
    }
    val show = state.shows.find { it.id == resolved } ?: return TvMessage("This podcast is unavailable.")
    val colors = rememberEdgeArtworkTheme(show.artwork, show.artworkUrl).colors
    ArtworkTheme(colors) {
        val listState = rememberLazyListState()
        var filter by rememberSaveable(show.id) { mutableStateOf(BrinkShowFilter.Episodes) }
        val episodes = rememberBrinkShowEpisodes(show, filter, state, model, listState, firstEpisodeRow = 1, includeGroupHeaders = false)
        val index = episodes.index
        val focus = rememberInitialFocus()
        Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space500)) {
            Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Artwork(show.art(), Modifier.size(260.dp), corner = 20.dp, decodePx = 520)
                Text(show.title, style = MaterialTheme.typography.headlineSmall, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (show.publisher.isNotBlank()) Text(show.publisher, style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis)
                val following = show.id in state.followed
                Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    TvAction(if (following) "Following" else "Follow", { model.follow(show.id) }, Modifier.focusRequester(focus), primary = !following)
                    if (following) TvAction("Refresh", { model.refreshShow(show.id) }, enabled = show.id !in state.loadingShows)
                }
                if (show.id in state.loadingShows) Text("Checking for new episodes…", style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                state.showLoadErrors[show.id]?.let { Text(stringResource(it), style = MaterialTheme.typography.bodyMedium) }
            }
            LazyColumn(Modifier.weight(1f).fillMaxHeight(), state = listState, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
                contentPadding = PaddingValues(vertical = BrinkSpacing.space100, horizontal = BrinkSpacing.space100)) {
                stickyHeader {
                    Row(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)
                        .horizontalScroll(rememberScrollState()).padding(BrinkSpacing.space100),
                        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                        BrinkShowFilter.entries.forEach { choice ->
                            TvAction(stringResource(choice.label) + if (choice == filter) " (${episodes.total})" else "",
                                { filter = choice; listState.requestScrollToItem(0) }, primary = filter == choice)
                        }
                    }
                }
                if (index != null) items(episodes.visibleCount, key = index::idAt) { position ->
                    val episode = episodes.previewAt(position)
                    if (episode == null) Spacer(Modifier.fillMaxWidth().height(80.dp))
                    else EpisodeRow(episode, state) { navigate(TvRoute.EpisodeDetails(episode.id, episode, BrinkAutoPlaySource.Show(show.id))) }
                }
                when {
                    episodes.error != null -> item { TvAction("Retry", episodes.retry) }
                    episodes.loading -> item { PhoneProgress(color = MaterialTheme.colorScheme.onSurface) }
                    episodes.hasMore -> item { TvAction("Load more episodes", episodes.more) }
                    episodes.visibleCount == 0 && show.id in state.loadingShows -> item { PhoneProgress(color = MaterialTheme.colorScheme.onSurface) }
                    episodes.visibleCount == 0 -> item { Text("No episodes in this view.", style = MaterialTheme.typography.bodyLarge) }
                }
            }
        }
    }
}

/** Compact episode row on show pages. */
@Composable
internal fun EpisodeRow(episode: Episode, state: BrinkState, onClick: () -> Unit) {
    TvTile(onClick = onClick, Modifier.fillMaxWidth().tvRestorable("row:${episode.id}"), container = MaterialTheme.colorScheme.primaryContainer,
        focusedScale = 1.02f) {
        Column(Modifier.padding(horizontal = BrinkSpacing.space250, vertical = BrinkSpacing.space150),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                Column(Modifier.weight(1f)) {
                    Text(episode.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onPrimaryContainer)
                    Text(episodeMeta(episode, state), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = .72f))
                }
                if (episode.id == state.current?.id) Text(if (state.playing) "Playing" else "Paused", style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onPrimaryContainer)
            }
            progressOf(episode, state)?.let { TvProgress(it, Modifier.fillMaxWidth(.4f)) }
        }
    }
}

// ---------------------------------------------------------------- Episode

@Composable
internal fun TvEpisode(model: BrinkViewModel, state: BrinkState, route: TvRoute.EpisodeDetails, navigate: (TvRoute) -> Unit) {
    val context = LocalContext.current.applicationContext
    val episode by produceState(route.preview, route.episodeId) {
        if (value == null) value = try { withContext(Dispatchers.IO) { BrinkCatalogStore.preview(context, route.episodeId) } }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
    }
    val preview = episode ?: return TvLoading()
    // Notes load once, on demand, off main; only plain paragraphs are retained.
    val notes by produceState<List<String>?>(null, preview.id) {
        value = try {
            withContext(Dispatchers.IO) {
                val full = if (preview.detailsLoaded) preview else BrinkRepository(context).episodeDetails(preview.id)
                plainParagraphs(full?.notesHtml?.ifBlank { null } ?: full?.description.orEmpty())
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { listOf("Episode notes could not load.") }
    }
    val colors = rememberEdgeArtworkTheme(preview.artwork, preview.artworkUrl).colors
    ArtworkTheme(colors) {
        val isCurrent = state.current?.id == preview.id
        val queued = preview.id in state.queueSet
        val linkStart = state.linkStart?.takeIf { it.episodeId == preview.id }?.startMs
        val focus = rememberInitialFocus(preview.id)
        Row(Modifier.fillMaxSize().padding(horizontal = TvHorizontalMargin, vertical = TvVerticalMargin),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space500)) {
            Column(Modifier.width(300.dp), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                Artwork(preview.art(), Modifier.size(260.dp), corner = 20.dp, decodePx = 520)
                Text(preview.showTitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(episodeMeta(preview, state), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                progressOf(preview, state)?.let { TvProgress(it, Modifier.fillMaxWidth()) }
                TvAction("Go to podcast", { navigate(TvRoute.Show(preview.showId)) })
            }
            Column(Modifier.weight(1f).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                Text(preview.title, style = MaterialTheme.typography.headlineMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                // Scrolls as focus moves when long labels (a link start, Remove from Up Next) outgrow the column; the
                // padding keeps the focus ring inside the scroll clip, and the offset keeps the buttons aligned with the title.
                Row(Modifier.offset(x = -BrinkSpacing.space150).horizontalScroll(rememberScrollState()).padding(BrinkSpacing.space150),
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                    val playLabel = when {
                        isCurrent && state.playing -> "Pause"
                        isCurrent -> "Resume"
                        preview.id in state.completed -> "Play again"
                        (state.resumes[preview.id]?.positionMs ?: 0) > 0 -> "Resume"
                        else -> "Play"
                    }
                    fun start(position: Long? = null) {
                        model.play(preview, positionMs = position, source = route.source)
                        // A metered-network warning replaces playback until the viewer chooses.
                        if (model.state.value.streamWarning == null) navigate(TvRoute.NowPlaying)
                    }
                    if (linkStart != null && !isCurrent) {
                        TvAction("Play from ${clock(linkStart)}", { start(linkStart) }, Modifier.focusRequester(focus), primary = true,
                            icon = { Icon(Icons.Filled.PlayArrow, null) })
                    }
                    TvAction(playLabel, { if (isCurrent) model.togglePlayback() else start() },
                        if (linkStart != null && !isCurrent) Modifier else Modifier.focusRequester(focus), primary = linkStart == null || isCurrent,
                        icon = { Icon(if (isCurrent && state.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, null) })
                    // One button whose label flips, so focus stays on it after the viewer queues or removes the episode.
                    if (!isCurrent || queued) TvAction(if (queued) "Remove from Up Next" else "Play next",
                        { if (queued) model.removeQueued(preview.id) else model.enqueue(preview, next = true) })
                    if (!isCurrent && !queued) TvAction("Play last", { model.enqueue(preview) })
                    TvAction(if (preview.id in state.completed) "Mark unplayed" else "Mark played", { model.markCompleted(preview.id) })
                    val liked = preview.id in state.liked
                    TvRoundAction(if (liked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder, if (liked) "Liked" else "Like",
                        { model.like(preview.id) })
                }
                ReadableText(notes, Modifier.weight(1f))
            }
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
internal fun ReadableText(paragraphs: List<String>?, modifier: Modifier = Modifier, monospace: Boolean = false) {
    if (paragraphs == null) { TvLoading(modifier); return }
    LazyColumn(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50), contentPadding = PaddingValues(BrinkSpacing.space50)) {
        items(paragraphs.size) { index ->
            val interaction = remember { MutableInteractionSource() }
            val focused by interaction.collectIsFocusedAsState()
            Text(paragraphs[index], style = MaterialTheme.typography.bodyLarge, fontFamily = if (monospace) FontFamily.Monospace else null,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .then(if (focused) Modifier.border(BorderStroke(2.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = .5f)), RoundedCornerShape(12.dp)) else Modifier)
                    .focusable(interactionSource = interaction).padding(BrinkSpacing.space150))
        }
    }
}

/** Fades the page colour over the bottom and start edges of a backdrop image. */
internal fun backdropScrims(page: androidx.compose.ui.graphics.Color) = listOf(
    Brush.horizontalGradient(0f to page, .45f to page.copy(alpha = .55f), 1f to page.copy(alpha = 0f)),
    Brush.verticalGradient(0f to page.copy(alpha = 0f), .6f to page.copy(alpha = .35f), 1f to page),
)

/** Decode size for full-bleed backdrops: half resolution on constrained TVs. */
@Composable
internal fun backdropDecodePx(): Int = if (rememberBrinkDeviceProfile().constrained) 480 else 900
