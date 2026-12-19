@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun rememberBrinkContinueListening(state: BrinkState, model: BrinkViewModel, limit: Int? = null,
    enabled: Boolean = true, initial: List<Episode>? = null, memory: String? = null): List<Episode>? {
    val current = state.current?.id
    val memoryKey = memory?.let(BrinkPageMemory::key)
    val items by produceState(initial ?: memoryKey?.let { BrinkPageMemory.get<List<Episode>>(it) }, enabled, limit, state.catalogVersion, state.restoring, state.resumes, state.completed, state.archived, current) {
        try {
            value = (if (!enabled) emptyList() else model.readCatalog { app, check ->
                BrinkInboxPolicy.continueListening(state.resumes, state.completed, state.archived, current, limit,
                    preview = { BrinkCatalogStore.preview(app, it) }, checkActive = check)
            }).also { loaded -> memoryKey?.let { BrinkPageMemory.remember(it, loaded) } }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A catalog change restarts the read. */ }
    }
    return items
}

@Composable
internal fun BrinkContinueListeningHeading(onOpen: () -> Unit, afterCarousel: Boolean) {
    TextButton(onClick = onOpen, modifier = Modifier.padding(start = BrinkSpacing.space200, end = BrinkSpacing.space200,
        top = if (afterCarousel) BrinkSpacing.space400 else BrinkSpacing.space100), contentPadding = PaddingValues(0.dp),
        shapes = ButtonDefaults.shapes()) {
        Text(stringResource(R.string.brink_ui_continue_listening_7d9d58), Modifier.weight(1f, fill = false),
            style = MaterialTheme.typography.headlineSmallEmphasized, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.width(BrinkSpacing.space50))
        Icon(BrinkSymbols.KeyboardArrowRight, null, tint = MaterialTheme.colorScheme.onSurface)
    }
}

internal class BrinkContinueCardActions(
    private val episode: Episode,
    private val open: (String) -> Unit,
    private val play: (Episode) -> Unit,
) {
    fun openDetails() = open(episode.id)
    fun resumePlayback() = play(episode)
}

@Composable
internal fun BrinkContinueListeningRail(episodes: List<Episode>, state: BrinkState, model: BrinkViewModel,
    open: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = (maxWidth - BrinkSpacing.space200 * 2 - BrinkSpacing.space100).coerceIn(1.dp, 328.dp)
        LazyRow(contentPadding = PaddingValues(horizontal = BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            itemsIndexed(episodes, key = { _, episode -> episode.id }) { index, episode ->
                var menu by remember { mutableStateOf(false) }
                val canOpen = !state.restoring
                val canResume = state.connected && canOpen && episode.id != state.current?.id
                val actions = BrinkContinueCardActions(episode, open) { selected ->
                    feedback(BrinkHaptic.Press)
                    play(selected)
                }
                val position = state.resumes[episode.id]?.positionMs ?: 0
                val duration = BrinkQueueListeningTime.duration(episode.durationSeconds)
                val progress = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
                val showArtwork = remember(state.shows, episode.showId) {
                    state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty()
                }
                BrinkContinueCard(episode, showArtwork, cover = BrinkShapes.ContinueCovers[index.mod(BrinkShapes.ContinueCovers.size)],
                    // Time left follows "Adjust remaining time" through the same helper as the player and Up Next.
                    progress = progress, timeLeft = if (duration > position) BrinkQueueListeningTime.remaining(
                        BrinkQueueDuration(episode.id, episode.showId, duration), state.resumes, emptySet(),
                        state.playbackSettings.speed, state.showPreferences, state.playbackSettings.adjustRemainingTime,
                    )?.let(::brinkDuration) else null,
                    canOpen = canOpen, open = actions::openDetails, canResume = canResume,
                    resume = actions::resumePlayback, showMenu = { menu = true },
                    modifier = Modifier.width(width)) {
                    BrinkContinueEpisodeMenu(menu, { menu = false }, episode, state, model, open, show)
                }
            }
        }
    }
}

/**
 * One resume card: a pastel surface taken from the cover, the cover cut to a library shape, and the
 * saturated accent kept for the play button and its progress ring.
 */
@Composable
private fun BrinkContinueCard(episode: Episode, showArtwork: String, cover: androidx.graphics.shapes.RoundedPolygon, progress: Float, timeLeft: String?,
    canOpen: Boolean, open: () -> Unit, canResume: Boolean, resume: () -> Unit, showMenu: () -> Unit, modifier: Modifier = Modifier,
    menu: @Composable () -> Unit) {
    val url = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home).ifBlank { showArtwork }
    val fallback = showArtwork.takeUnless { it == url }.orEmpty()
    val palette = rememberArtworkCardColors(episode.artwork, url, fallback)
    val wavy = rememberBrinkDeviceProfile().decorativeEffects
    MaterialTheme(colorScheme = palette) {
        Surface(modifier, shape = RoundedCornerShape(28.dp), color = palette.background, contentColor = palette.onSurface) {
            Row(Modifier.fillMaxWidth().brinkContextClick(onContextClick = showMenu).combinedClickable(
                enabled = canOpen, role = Role.Button, onClickLabel = stringResource(R.string.brink_ui_episode_details_8476bd),
                onLongClickLabel = stringResource(R.string.brink_ui_episode_actions_5fdaa4), onClick = open, onLongClick = showMenu)
                .padding(start = BrinkSpacing.space100 + BrinkSpacing.space50, top = BrinkSpacing.space100 + BrinkSpacing.space50,
                    bottom = BrinkSpacing.space100 + BrinkSpacing.space50, end = BrinkSpacing.space100),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100 + BrinkSpacing.space50), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(68.dp).clip(cover.toShape())) {
                    Cover(episode.artwork, size = 68.dp, artworkUrl = url, fallbackArtworkUrl = fallback,
                        cornerRadius = 0.dp, sampleColorsFromImage = true)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                    Text(episode.showTitle.uppercase(androidx.compose.ui.platform.LocalConfiguration.current.locales[0]),
                        style = MaterialTheme.typography.labelSmall, color = palette.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(episode.title, style = MaterialTheme.typography.titleMediumEmphasized, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (timeLeft != null) Text(stringResource(R.string.brink_queue_row_time_left, timeLeft),
                        style = MaterialTheme.typography.labelMedium, color = palette.onSurfaceVariant, maxLines = 1)
                }
                Box(Modifier.size(60.dp), contentAlignment = Alignment.Center) {
                    val track = palette.onSurface.copy(alpha = .14f)
                    // A still wave: the ring keeps its expressive outline without animating on every Home frame.
                    if (wavy) CircularWavyProgressIndicator(progress = { progress }, modifier = Modifier.size(60.dp),
                        color = palette.primary, trackColor = track, waveSpeed = 0.dp)
                    else CircularProgressIndicator(progress = { progress }, Modifier.size(56.dp), color = palette.primary,
                        trackColor = track, strokeWidth = 3.dp)
                    FilledIconButton(onClick = resume, enabled = canResume, shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.size(44.dp)) {
                        Icon(BrinkSymbols.PlayArrow, stringResource(R.string.brink_ui_resume_83da73, episode.title), Modifier.size(22.dp))
                    }
                    menu()
                }
            }
        }
    }
}

@Composable
private fun BrinkContinuePageCard(episode: Episode, state: BrinkState, model: BrinkViewModel, open: (String) -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit, modifier: Modifier) {
    val feedback = LocalBrinkFeedback.current
    var menu by remember { mutableStateOf(false) }
    val actions = BrinkContinueCardActions(episode, open, play)
    val duration = BrinkQueueListeningTime.duration(episode.durationSeconds)
    val remaining = if (duration > (state.resumes[episode.id]?.positionMs ?: 0L)) BrinkQueueListeningTime.remaining(
        BrinkQueueDuration(episode.id, episode.showId, duration), state.resumes, emptySet(),
        state.playbackSettings.speed, state.showPreferences, state.playbackSettings.adjustRemainingTime) else null
    BrinkFeedEpisodeCard(episode, state, BrinkArtworkSurface.Home, onOpen = actions::openDetails,
        onShow = { show(episode.showId) }, modifier = modifier, useShowFallback = true, enabled = !state.restoring,
        metadata = remaining?.let { stringResource(R.string.brink_queue_row_time_left, brinkDuration(it)) },
        onContextMenu = { menu = true }) { colors ->
        Box(contentAlignment = Alignment.BottomEnd) {
            MaterialTheme(colorScheme = colors) {
                BrinkEpisodeButtons(episode, state, model, actions::resumePlayback,
                    playLabel = stringResource(R.string.brink_ui_resume_b3bd0b),
                    onMore = { feedback(BrinkHaptic.Press); menu = true })
            }
            if (menu) Box { BrinkContinueEpisodeMenu(menu, { menu = false }, episode, state, model, open, show) }
        }
    }
}

@Composable
internal fun BrinkContinueListeningScreen(state: BrinkState, model: BrinkViewModel, onBack: () -> Unit,
    open: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    // Seeded with the last list, so returning from an episode keeps the scroll position.
    val episodes = rememberBrinkContinueListening(state, model, memory = "continue-listening")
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
    // Back stays put over the list, which scrolls the full height beneath a progressive blur.
    BrinkFloatingTopBarPage(rememberBrinkScrollEdge(listState), Modifier.fillMaxSize(), bar = {
        Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
            BrinkDetailTopBar(stringResource(R.string.brink_continue_in_progress), onBack, floating = true)
        }
    }) { scroll, barHeight ->
    CompositionLocalProvider(LocalBrinkPageTopInset provides barHeight) {
    LazyColumn(Modifier.fillMaxSize().then(scroll), state = listState, contentPadding = brinkPageContentPadding(top = 0.dp),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
        if (episodes == null) item("loading") {
            BrinkFeedSkeleton(compact = false)
        } else if (episodes.isEmpty()) item("empty") {
            EmptyCollection(stringResource(R.string.brink_continue_empty), stringResource(R.string.brink_continue_empty_support),
                icon = BrinkSymbols.PauseCircleOutline, centerInList = true)
        }
        if (episodes != null) items(count, key = { episodes[it].id }, contentType = { "resume" }) {
            BrinkContinuePageCard(episodes[it], state, model, open, show, play, Modifier.padding(horizontal = BrinkSpacing.space200))
        }
    }
    }
    }
}

@Composable
private fun BrinkContinueEpisodeMenu(expanded: Boolean, close: () -> Unit, episode: Episode, state: BrinkState,
    model: BrinkViewModel, open: (String) -> Unit, show: (String) -> Unit) {
    val editable = state.loaded && !state.loadFailed && !state.restoring && !state.bulkWorking
    if (!expanded) return
    val showArtwork = state.shows.firstOrNull { it.id == episode.showId }?.artworkUrl.orEmpty()
    val url = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home).ifBlank { showArtwork }
    BrinkEpisodePopup(true, episode, url, showArtwork, close = close) {
        buildList {
            add(BrinkMenuEntry(stringResource(R.string.brink_ui_play_next_994ffa), enabled = editable && state.connected, icon = BrinkSymbols.PlaylistPlay) { close(); model.enqueue(episode, true) })
            add(BrinkMenuEntry(stringResource(R.string.brink_ui_play_last_2b8d5b), enabled = editable && state.connected, icon = BrinkSymbols.PlaylistAdd) { close(); model.enqueue(episode) })
            add(BrinkMenuEntry(stringResource(R.string.brink_ui_add_to_playlist_5d0200), enabled = editable, icon = BrinkSymbols.PlaylistAdd) { close(); model.requestPlaylist(episode.id) })
            // iPhone Continue Listening cards also offer Like, Download and Share.
            val liked = episode.id in state.liked
            add(BrinkMenuEntry(stringResource(if (liked) R.string.brink_ui_unlike_e4fc40 else R.string.brink_ui_like_c7e02c), enabled = editable, icon = if (liked) BrinkSymbols.Favorite else BrinkSymbols.FavoriteBorder) { close(); model.like(episode.id) })
            brinkEpisodeDownloadMenuEntry(episode, state, model, close)?.let { add(it) }
            if (episode.link.startsWith("https://") || episode.audio.startsWith("https://"))
                add(BrinkMenuEntry(stringResource(R.string.brink_ui_share_29887a), icon = BrinkSymbols.Share) { close(); model.shareEpisode(episode, null) })
            add(BrinkMenuEntry(brinkUiLabel("Mark played"), enabled = editable, icon = BrinkSymbols.DoneAll) { close(); model.markCompleted(episode.id) })
            if (episode.showId != "local-files") add(BrinkMenuEntry(brinkUiLabel("Archive"), enabled = editable, icon = BrinkSymbols.Archive) { close(); model.archiveFromInbox(listOf(episode.id)) })
            add(BrinkMenuEntry(brinkUiLabel("Episode info"), icon = BrinkSymbols.Info) { close(); open(episode.id) })
            add(BrinkMenuEntry(stringResource(R.string.brink_ui_go_to_show_7a36ae), icon = BrinkSymbols.Podcasts) { close(); show(episode.showId) })
            add(BrinkMenuEntry(stringResource(R.string.brink_continue_remove), enabled = editable, icon = BrinkSymbols.RemoveCircleOutline) { close(); model.removeFromContinueListening(episode.id) })
        }
    }
}
