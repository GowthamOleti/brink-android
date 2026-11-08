@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.app.DownloadManager
import androidx.compose.foundation.clickable
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalCenteredHeroCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import android.os.Build
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.delay
import androidx.compose.ui.input.pointer.pointerInput
import kotlinx.coroutines.flow.distinctUntilChanged
import java.time.LocalDate
import java.time.ZoneId

/** Android translation of iOS Home's carousel → unfinished listens → day-grouped Inbox. */
@Composable
internal fun BrinkInboxHome(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit,
    show: (String) -> Unit, queue: () -> Unit, discover: () -> Unit) {
    val device = rememberBrinkDeviceProfile()
    val byId = remember(state.shows, state.archived) { state.shows.asSequence().flatMap { it.episodes.asSequence() }.filterNot { it.id in state.archived }.associateBy { it.id } }
    val episodes = remember(state.shows, state.followed, state.archived) { BrinkInboxPolicy.followedEpisodes(state.shows, state.followed).filterNot { it.id in state.archived } }
    val priorities = remember(state.showPreferences) { state.showPreferences.filterValues { it.priority }.keys }
    val hero = remember(episodes, state.resumes, state.completed, priorities) { BrinkInboxPolicy.carousel(episodes, state.resumes, state.completed, priorities) }
    val currentId = state.current?.id
    val startedCurrent = state.positionMs > 0
    val unfinished = remember(byId, state.resumes, state.completed, currentId, startedCurrent) {
        BrinkInboxPolicy.continueListening(byId, state.resumes, state.completed, currentId, if (startedCurrent) 1 else 0)
    }
    var filter by rememberSaveable { mutableStateOf("All") }
    var selected by remember { mutableStateOf<Episode?>(null) }
    val haptic = LocalBrinkHaptic.current
    val today = LocalDate.now()
    val zone = ZoneId.systemDefault()
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val filtered = remember(episodes, filter, priorities, today, zone, locale) {
        BrinkInboxPolicy.filter(episodes, filter, priorities, today, zone, locale)
    }
    var visibleCount by rememberSaveable(filter, state.followed) { mutableIntStateOf(80) }
    val listState = rememberLazyListState()
    val carouselState = rememberCarouselState { hero.size }
    val backdrop = LocalBrinkHomeBackdrop.current
    DisposableEffect(backdrop, listState) {
        backdrop?.attach(listState)
        onDispose { backdrop?.detach(listState) }
    }
    LaunchedEffect(backdrop, carouselState, hero) {
        if (hero.isEmpty()) backdrop?.selectHero(null)
        else snapshotFlow { carouselState.currentItem }.distinctUntilChanged().collect { index ->
            backdrop?.selectHero(hero.getOrNull(index)?.id)
        }
    }
    val carouselHapticsEnabled by rememberUpdatedState(state.haptics)
    val carouselView = androidx.compose.ui.platform.LocalView.current
    val carouselSweep = remember(carouselView) { BrinkSweepHaptics(carouselView) }
    DisposableEffect(carouselSweep, state.haptics) {
        if (!state.haptics) carouselSweep.stop()
        onDispose { carouselSweep.stop() }
    }
    val carouselDrag = remember { CarouselDragState() }
    LaunchedEffect(carouselDrag, carouselSweep) {
        snapshotFlow { carouselDrag.pressed }.collectLatest { pressed ->
            if (pressed) while (true) {
                if (android.os.SystemClock.uptimeMillis() - carouselDrag.movedAt > 40) carouselSweep.stop()
                delay(16)
            } else carouselSweep.stop()
        }
    }
    val carouselHaptics = remember(carouselState) { BrinkCarouselHaptics() }
    val paged = remember(filtered, visibleCount) { filtered.take(visibleCount) }
    LaunchedEffect(filter, filtered.size, listState) {
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) to listState.layoutInfo.totalItemsCount }
            .collect { (last, total) -> if (visibleCount < filtered.size && BrinkEpisodePaging.nearEnd(last, total)) visibleCount = BrinkEpisodePaging.next(visibleCount, filtered.size) }
    }
    val groups = remember(paged, today, zone, locale) { BrinkInboxPolicy.groups(paged, today, zone, locale) }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(top = LocalBrinkPageTopInset.current + 8.dp, bottom = LocalBrinkPageBottomInset.current + 28.dp)) {
        if (hero.isNotEmpty()) item(key = "hero") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
            val heroWidth = (maxWidth - 32.dp).coerceAtMost(420.dp)
            HorizontalCenteredHeroCarousel(
                state = carouselState,
                modifier = Modifier.fillMaxWidth().pointerInput(carouselDrag, carouselSweep) {
                    try {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                val pointer = event.changes.firstOrNull { it.pressed }
                                if (pointer == null) {
                                    carouselDrag.pressed = false
                                    carouselSweep.stop()
                                } else {
                                    carouselDrag.pressed = true
                                    if (pointer.previousPressed && kotlin.math.abs(pointer.position.x - pointer.previousPosition.x) > .25f)
                                        carouselDrag.movedAt = android.os.SystemClock.uptimeMillis()
                                }
                            }
                        }
                    } finally { carouselDrag.pressed = false; carouselSweep.stop() }
                },
                preferredItemWidth = heroWidth,
                itemSpacing = 8.dp,
                contentPadding = PaddingValues(horizontal = 16.dp),
            ) { index ->
                val episode = hero[index]
                val drawInfo = carouselItemDrawInfo
                key(episode.id) {
                    LaunchedEffect(drawInfo, episode.id, carouselHaptics) {
                        snapshotFlow {
                            val range = (drawInfo.maxSize - drawInfo.minSize).coerceAtLeast(1f)
                            ((drawInfo.size - drawInfo.minSize) / range).coerceIn(0f, 1f) to (carouselDrag.pressed && android.os.SystemClock.uptimeMillis() - carouselDrag.movedAt <= 40)
                        }.collect { (expansion, scrolling) ->
                            carouselHaptics.sample(episode.id, expansion, scrolling, android.os.SystemClock.uptimeMillis())
                                ?.let { if (carouselHapticsEnabled && carouselDrag.pressed && android.os.SystemClock.uptimeMillis() - carouselDrag.movedAt <= 40) carouselSweep.play(it) }
                        }
                    }
                    InboxHero(episode, state, model,
                        Modifier.fillMaxWidth().maskClip(RoundedCornerShape(28.dp)).graphicsLayer {
                            // Read scroll state only in drawing, never in composition.
                            val range = (drawInfo.maxSize - drawInfo.minSize).coerceAtLeast(1f)
                            val compressed = ((drawInfo.maxSize - drawInfo.size) / range).coerceIn(0f, 1f)
                            val radius = compressed * 12.dp.toPx()
                            renderEffect = if (device.decorativeEffects && Build.VERSION.SDK_INT >= 31 && radius > .1f) BlurEffect(radius, radius, TileMode.Clamp) else null
                        }, openEpisode = { selected = episode }, openShow = { show(episode.showId) }, play = { play(episode) })
                }
            }
            }
        }
        if (unfinished.isNotEmpty()) {
            item(key = "continue-heading") { SectionHeading("Continue listening", topSpacing = BrinkSpacing.section) }
            item(key = "continue-rail") {
                LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(unfinished, key = { "resume-${it.id}" }) { episode ->
                        InboxResume(episode, state, model, { selected = episode }, { show(episode.showId) }, { play(episode) })
                    }
                }
            }
        }
        item(key = "inbox-heading") { SectionHeading("Your Inbox", "Available releases from shows you follow.", topSpacing = BrinkSpacing.section) }
        if (state.followed.isNotEmpty()) item(key = "inbox-filters") {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(listOf("All", "Today", "Yesterday", "This week", "Priority"), key = { it }) { label ->
                    BrinkSelectionChip(selected = filter == label, onClick = { filter = label },
                        label = { Text(label, style = MaterialTheme.typography.titleSmall) },
                        modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }
        when {
            state.followed.isEmpty() -> item(key = "no-follows") {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Your next good listen starts here", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text("Follow a podcast to see its releases in your Inbox.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PrimaryAction("Find podcasts", Icons.Default.Search, onClick = discover)
                }
            }
            filtered.isEmpty() -> item(key = "empty-filter") {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (state.refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(when {
                        state.refreshing -> "Checking your followed shows…"
                        filter == "Today" -> "No releases today."
                        filter == "Yesterday" -> "No releases yesterday."
                        filter == "This week" -> "No releases this week."
                        filter == "Priority" -> "No releases from priority shows. Mark a followed show as priority to see it here."
                        else -> "No releases available yet. Refresh your followed shows to check again."
                    }, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (!state.refreshing) TextButton(onClick = { haptic(false); model.refreshLibrary() }) { Text("Refresh shows") }
                }
            }
            else -> {
                groups.forEachIndexed { index, group ->
                    item(key = "day-${group.id}") {
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = if (index == 0) 12.dp else 28.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(group.label, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                            Text("· ${group.episodes.size}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    items(group.episodes, key = { "inbox-${it.id}" }) { episode ->
                        InboxEpisodeCard(episode, state, model, { selected = episode }, { show(episode.showId) }, { play(episode) })
                    }
                }
                if (visibleCount < filtered.size) item(key = "inbox-more") {
                    TextButton(onClick = { haptic(false); visibleCount = BrinkEpisodePaging.next(visibleCount, filtered.size) }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Load more releases · ${paged.size} of ${filtered.size}")
                    }
                } else item(key = "inbox-end") {
                    Text("That's it for now", Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 24.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
    selected?.let { episode ->
        val episodeColors = rememberShowColors(episode.artwork, episode.artworkUrl)
        MaterialTheme(colorScheme = episodeColors) {
        BrinkFullScreen(onDismiss = { selected = null }) { dismiss ->
            Scaffold(topBar = {
                TopAppBar(title = {}, navigationIcon = {
                    FilledTonalIconButton(onClick = dismiss, shapes = IconButtonDefaults.shapes(),
                        modifier = Modifier.padding(start = 12.dp).size(48.dp)) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back")
                    }
                }, actions = { BrinkEpisodePageActions(episode, state, model) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background.copy(alpha = .85f)))
            }, bottomBar = {
                BrinkEpisodeToolbar(episode, state, model, play = { selected = null; play(episode) })
            }) { padding ->
                LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = padding.calculateTopPadding() + 24.dp, bottom = padding.calculateBottomPadding() + 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    item { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        Cover(episode.artwork, size = 88.dp, artworkUrl = episode.artworkUrl, onClick = { show(episode.showId); dismiss() })
                        TextButton(onClick = { show(episode.showId); dismiss() }) { Text(episode.showTitle) }
                    } }
                    item { Text(episode.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis) }
                    item { Text(episode.date, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    item { Text("Episode notes", style = MaterialTheme.typography.titleLarge) }
                    item { BrinkShowNotes(episode) { position -> model.play(episode, position) } }
                }
            }
        }
    }
    }
}

@Composable
private fun InboxHero(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier,
    openEpisode: () -> Unit, openShow: () -> Unit, play: () -> Unit) {
    val palette = rememberCarouselColors(episode.artwork, episode.artworkUrl)
    val backdrop = LocalBrinkHomeBackdrop.current
    SideEffect { backdrop?.publishHeroColor(episode.id, palette.background) }
    val haptic = LocalBrinkHaptic.current
    val edgePadding = 16.dp
    val cardRadius = 28.dp
    MaterialTheme(colorScheme = palette) {
        Card(onClick = { haptic(false); openEpisode() }, modifier = modifier, shape = RoundedCornerShape(cardRadius),
            colors = CardDefaults.cardColors(containerColor = palette.background),
            border = BorderStroke(1.dp, palette.onSurface.copy(alpha = .12f))) {
            Box(Modifier.fillMaxWidth().padding(start = edgePadding, top = edgePadding, end = edgePadding), contentAlignment = Alignment.Center) {
                Cover(episode.artwork, artworkUrl = episode.artworkUrl, size = 340.dp, onClick = openShow,
                    cornerRadius = 20.dp, contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxWidth().aspectRatio(1f))
            }
            Column(Modifier.padding(start = 24.dp, top = 24.dp, end = 24.dp, bottom = BrinkSpacing.medium), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                Text(episode.title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (episode.description.isNotBlank()) {
                    Text(episode.description, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, color = palette.onSurfaceVariant)
                }
            }
            Box(Modifier.fillMaxWidth().padding(start = edgePadding, end = edgePadding, bottom = edgePadding)) {
                BrinkEpisodeButtons(episode, state, model, play)
            }
        }
    }
}

@Composable
private fun InboxResume(episode: Episode, state: BrinkState, model: BrinkViewModel, open: () -> Unit, show: () -> Unit, play: () -> Unit) {
    val position = if (episode.id == state.current?.id) state.positionMs else state.resumes[episode.id]?.positionMs ?: 0
    val duration = if (episode.id == state.current?.id && state.durationMs > 0) state.durationMs else episode.durationSeconds * 1000
    val haptic = LocalBrinkHaptic.current
    Card(onClick = { haptic(false); open() }, modifier = Modifier.width(244.dp), shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Cover(episode.artwork, size = 52.dp, artworkUrl = episode.artworkUrl, onClick = show)
                Text(episode.showTitle, Modifier.weight(1f).clickable { haptic(false); show() },
                    style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(episode.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            BrinkListeningProgress(position, duration)
            FilledTonalButton(onClick = { haptic(false); if (episode.id == state.current?.id && state.playing) model.togglePlayback() else play() },
                shapes = ButtonDefaults.shapes(), enabled = state.connected) {
                Icon(if (episode.id == state.current?.id && state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, null)
                Spacer(Modifier.width(6.dp)); Text(if (episode.id == state.current?.id && state.playing) "Pause" else "Resume")
                if (duration > position) Text(" · ${(duration - position) / 60_000} min left", style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

@Composable
private fun InboxEpisodeCard(episode: Episode, state: BrinkState, model: BrinkViewModel, open: () -> Unit, show: () -> Unit, play: () -> Unit) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val actionColors = rememberInboxButtonColors(episode.artwork, episode.artworkUrl)
    var menu by remember { mutableStateOf(false) }
    val cardRadius = 32.dp
    val cardInset = 12.dp
    Card(onClick = { haptic(false); open() }, shape = RoundedCornerShape(cardRadius),
        modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.small),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(cardInset), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(episode.artwork, size = 64.dp, cornerRadius = cardRadius - cardInset, artworkUrl = episode.artworkUrl, onClick = show)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(episode.showTitle, Modifier.clickable { haptic(false); show() }, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(episode.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Box {
                    FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); menu = true },
                        shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = actionColors.primaryContainer,
                            contentColor = actionColors.onPrimaryContainer)) {
                        Icon(Icons.Default.MoreVert, "Options for ${episode.title}")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text("Play next") }, onClick = { haptic(false); menu = false; model.enqueue(episode, true) })
                        DropdownMenuItem(text = { Text("Add to playlist") }, onClick = { haptic(false); menu = false; model.requestPlaylist(episode.id) })
                        DropdownMenuItem(text = { Text(if (episode.id in state.completed) "Mark unplayed" else "Mark played") }, onClick = { haptic(true); menu = false; model.markCompleted(episode.id) })
                        DropdownMenuItem(text = { Text(if (episode.id in state.liked) "Unlike" else "Like") }, onClick = { haptic(true); menu = false; model.like(episode.id) })
                        DropdownMenuItem(text = { Text("Go to show") }, onClick = { haptic(false); menu = false; show() })
                    }
                }
            }
            if (episode.description.isNotBlank()) Text(episode.description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            EpisodeListeningProgress(episode, state)
            MaterialTheme(colorScheme = actionColors) { InboxActions(episode, state, model, play) }
        }
    }
}

@Composable
private fun InboxActions(episode: Episode, state: BrinkState, model: BrinkViewModel, play: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        BrinkEpisodeButtons(episode, state, model, play)
        if (episode.id in state.completed) Text("Played", style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Passive pointer observation; never consumes carousel or card gestures. */
private class CarouselDragState {
    var pressed by mutableStateOf(false)
    var movedAt by mutableLongStateOf(0L)
}
