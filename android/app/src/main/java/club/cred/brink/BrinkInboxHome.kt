@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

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
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.carousel.HorizontalCenteredHeroCarousel
import androidx.compose.material3.carousel.rememberCarouselState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import android.os.Build
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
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
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val inboxFilters = listOf("All", "Today", "Yesterday", "This week", "Priority")

@Composable
internal fun BrinkInboxHome(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit,
    show: (String) -> Unit, discover: () -> Unit, openEpisode: (String) -> Unit) {
    val smallLibrary = BrinkLibraryPolicy.hasFewFollowedShows(state.followed)
    val byId = remember(state.shows, state.archived) { state.shows.asSequence().flatMap { it.episodes.asSequence() }.filterNot { it.id in state.archived }.associateBy { it.id } }
    val releases = remember(state.shows, state.followed) { BrinkInboxPolicy.followedEpisodes(state.shows, state.followed) }
    val episodes = remember(releases, state.archived) { releases.filterNot { it.id in state.archived } }
    val priorities = remember(state.showPreferences) { state.showPreferences.filterValues { it.priority }.keys }
    val now by produceState(System.currentTimeMillis()) {
        while (true) { delay(60_000); value = System.currentTimeMillis() }
    }
    val hero = if (smallLibrary) emptyList() else remember(releases, state.resumes, state.completed, state.archived, now) {
        BrinkInboxPolicy.carousel(releases, state.resumes, state.completed, now, state.archived)
    }
    val currentId = state.current?.id
    val livePosition = LocalBrinkPlaybackPosition.current
    val startedCurrent by remember(livePosition) { derivedStateOf { livePosition.value > 0 } }
    val unfinished = remember(byId, state.resumes, state.completed, currentId, startedCurrent) {
        BrinkInboxPolicy.continueListening(byId, state.resumes, state.completed, currentId, if (startedCurrent) 1 else 0)
    }
    var filter by rememberSaveable { mutableStateOf("All") }
    val haptic = LocalBrinkHaptic.current
    val zone = ZoneId.systemDefault()
    val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val followedShows = if (!smallLibrary) emptyList() else remember(state.shows, state.followed, locale) {
        val collator = java.text.Collator.getInstance(locale)
        state.shows.filter { it.id in state.followed && it.id != "local-files" }
            .sortedWith(compareBy(collator) { it.title })
    }
    val filtered = remember(episodes, filter, priorities, today, zone, locale) {
        BrinkInboxPolicy.filter(episodes, filter, priorities, today, zone, locale)
    }
    var visibleCount by rememberSaveable(filter, state.followed) { mutableIntStateOf(80) }
    val listState = rememberLazyListState()
    val backdrop = LocalBrinkHomeBackdrop.current
    DisposableEffect(backdrop, listState) {
        backdrop?.attach(listState)
        onDispose { backdrop?.detach(listState) }
    }
    LaunchedEffect(backdrop, hero.isEmpty()) { if (hero.isEmpty()) backdrop?.selectHero(null) }
    val paged = remember(filtered, visibleCount) { filtered.take(visibleCount) }
    LaunchedEffect(filter, filtered.size, listState) {
        snapshotFlow { (listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) to listState.layoutInfo.totalItemsCount }
            .collect { (last, total) -> if (visibleCount < filtered.size && BrinkEpisodePaging.nearEnd(last, total)) visibleCount = BrinkEpisodePaging.next(visibleCount, filtered.size) }
    }
    val groups = if (smallLibrary) emptyList() else remember(paged, today, zone, locale) { BrinkInboxPolicy.groups(paged, today, zone, locale) }
    val releaseDateFormat = if (!smallLibrary) null else remember(locale, zone) {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale).withZone(zone)
    }
    LazyColumn(Modifier.fillMaxSize(), state = listState, contentPadding = PaddingValues(top = LocalBrinkPageTopInset.current + 8.dp, bottom = LocalBrinkPageBottomInset.current + 28.dp)) {
        if (hero.isNotEmpty()) item(key = "hero") {
            InboxHeroRail(hero, state, model, openEpisode, show, play)
        }
        if (unfinished.isNotEmpty()) {
            item(key = "continue-heading") {
                SectionHeading(stringResource(R.string.brink_ui_continue_listening_7d9d58), topSpacing = if (smallLibrary) 8.dp else BrinkSpacing.section)
            }
            item(key = "continue-rail") {
                if (smallLibrary && unfinished.size == 1) {
                    val episode = unfinished.single()
                    InboxResume(episode, state, model, { openEpisode(episode.id) }, { show(episode.showId) }, { play(episode) },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                } else BoxWithConstraints(Modifier.fillMaxWidth()) {
                    val visibleCards = if (maxWidth >= 836.dp) 3 else 2
                    val cardWidth = if (maxWidth < 600.dp) 244.dp else
                        ((maxWidth - 32.dp - 12.dp * (visibleCards - 1)) / visibleCards).coerceIn(260.dp, 300.dp)
                    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(unfinished, key = { "resume-${it.id}" }) { episode ->
                            InboxResume(episode, state, model, { openEpisode(episode.id) }, { show(episode.showId) }, { play(episode) },
                                modifier = Modifier.width(cardWidth))
                        }
                    }
                }
            }
        }
        if (followedShows.isNotEmpty()) item(key = "followed-shows") {
            Column {
                SectionHeading(stringResource(R.string.brink_library_your_podcasts), topSpacing = if (unfinished.isEmpty()) 8.dp else BrinkSpacing.section)
                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerLow, Modifier.fillMaxWidth().padding(horizontal = 16.dp)) {
                    followedShows.forEach { podcast ->
                        ListItem(onClick = { haptic(false); show(podcast.id) },
                            content = { Text(podcast.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            leadingContent = { Cover(podcast.artwork, size = 40.dp, artworkUrl = podcast.artworkUrl) },
                            trailingContent = { Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null) },
                            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
                    }
                }
            }
        }
        item(key = "inbox-heading") {
            if (smallLibrary) InboxReleaseHeading(filter) { filter = it }
            else SectionHeading(stringResource(R.string.brink_ui_new_releases_136dfb), topSpacing = BrinkSpacing.section)
        }
        if (!smallLibrary && state.followed.isNotEmpty()) item(key = "inbox-filters") {
            LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(inboxFilters, key = { it }) { label ->
                    BrinkSelectionChip(selected = filter == label, onClick = { filter = label },
                        label = { Text(brinkUiLabel(label), style = MaterialTheme.typography.titleSmall) },
                        modifier = Modifier.heightIn(min = 48.dp))
                }
            }
        }
        when {
            state.followed.isEmpty() -> item(key = "no-follows") {
                Column(Modifier.padding(horizontal = 24.dp, vertical = 20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.brink_ui_your_next_good_listen_starts_here_7c52b1), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
                    Text(stringResource(R.string.brink_ui_follow_a_podcast_to_see_its_releases_in_your_inbox_db4cec), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    PrimaryAction(stringResource(R.string.brink_ui_find_podcasts_6701cc), Icons.Default.Search, onClick = discover)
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
                    if (!state.refreshing) TextButton(onClick = { haptic(false); model.refreshLibrary() }) { Text(stringResource(R.string.brink_ui_refresh_shows_05a228)) }
                }
            }
            else -> {
                if (smallLibrary) items(paged, key = { "inbox-${it.id}" }) { episode ->
                    val date = episode.publishedAt.takeIf { it > 0 }?.let { releaseDateFormat?.format(Instant.ofEpochMilli(it)) }
                        ?: episode.date.takeIf { it.isNotBlank() }
                    InboxEpisodeCard(episode, state, model, { openEpisode(episode.id) }, { show(episode.showId) }, { play(episode) },
                        compact = true, releaseDate = date)
                } else groups.forEachIndexed { index, group ->
                    item(key = "day-${group.id}") {
                        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = if (index == 0) 12.dp else 28.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(brinkUiLabel(group.label), style = MaterialTheme.typography.titleLargeEmphasized)
                        }
                    }
                    items(group.episodes, key = { "inbox-${it.id}" }) { episode ->
                        InboxEpisodeCard(episode, state, model, { openEpisode(episode.id) }, { show(episode.showId) }, { play(episode) })
                    }
                }
                if (visibleCount < filtered.size) item(key = "inbox-more") {
                    TextButton(onClick = { haptic(false); visibleCount = BrinkEpisodePaging.next(visibleCount, filtered.size) }, modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                        Text("Load more releases · ${paged.size} of ${filtered.size}")
                    }
                } else if (!smallLibrary) item(key = "inbox-end") {
                    Text(stringResource(R.string.brink_ui_that_s_it_for_now_852ea0), Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 24.dp),
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun InboxReleaseHeading(filter: String, onFilterChanged: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 16.dp, top = BrinkSpacing.section, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(stringResource(R.string.brink_ui_new_releases_136dfb), style = MaterialTheme.typography.titleLargeEmphasized)
            if (filter != "All") Text(brinkUiLabel(filter), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box {
            ActionIcon(Icons.Default.FilterList, stringResource(R.string.brink_home_filter_releases)) { expanded = true }
            DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
                inboxFilters.forEach { label ->
                    DropdownMenuItem(text = { Text(brinkUiLabel(label)) }, onClick = {
                        feedback(BrinkHaptic.Selection)
                        onFilterChanged(label)
                        expanded = false
                    }, modifier = Modifier.semantics { selected = filter == label },
                        trailingIcon = if (filter == label) ({ Icon(Icons.Default.Check, null) }) else null)
                }
            }
        }
    }
}

@Composable
private fun InboxHeroRail(hero: List<Episode>, state: BrinkState, model: BrinkViewModel,
    openEpisode: (String) -> Unit, show: (String) -> Unit, play: (Episode) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        val heroWidth = (maxWidth - 32.dp).coerceAtMost(420.dp)
        if (hero.size == 1) {
            val episode = hero.single()
            val backdrop = LocalBrinkHomeBackdrop.current
            val weight = remember { { 1f } }
            DisposableEffect(backdrop, episode.id) {
                backdrop?.selectHero(episode.id)
                backdrop?.observeHero(episode.id, weight)
                onDispose { backdrop?.forgetHero(episode.id, weight) }
            }
            InboxHero(episode, state, model, Modifier.width(heroWidth), artworkHeight = heroWidth,
                openEpisode = { openEpisode(episode.id) }, openShow = { show(episode.showId) }, play = { play(episode) })
        } else InboxHeroCarousel(hero, state, model, heroWidth, openEpisode, show, play)
    }
}

@Composable
private fun InboxHeroCarousel(hero: List<Episode>, state: BrinkState, model: BrinkViewModel,
    heroWidth: androidx.compose.ui.unit.Dp, openEpisode: (String) -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit) {
    val device = rememberBrinkDeviceProfile()
    val carouselState = rememberCarouselState { hero.size }
    val backdrop = LocalBrinkHomeBackdrop.current
    LaunchedEffect(backdrop, carouselState, hero) {
        if (carouselState.currentItem !in hero.indices) carouselState.scrollToItem(hero.lastIndex)
        snapshotFlow { carouselState.currentItem }.distinctUntilChanged().collect { index ->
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
            val weight = remember(drawInfo) { { BrinkHomeBackdropPolicy.expansion(drawInfo.size, drawInfo.minSize, drawInfo.maxSize) } }
            DisposableEffect(backdrop, episode.id, weight) {
                backdrop?.observeHero(episode.id, weight)
                onDispose { backdrop?.forgetHero(episode.id, weight) }
            }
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
                }, openEpisode = { openEpisode(episode.id) }, openShow = { show(episode.showId) }, play = { play(episode) },
                front = carouselState.currentItem == index, expansion = weight, artworkHeight = heroWidth)
        }
    }

}

internal object BrinkHeroReveal {
    /** The first few pixels absorb mask jitter; text then appears with the widening card. */
    fun alpha(expansion: Float): Float = ((expansion - .06f) / .54f).coerceIn(0f, 1f)
}

@Composable
private fun InboxHero(episode: Episode, state: BrinkState, model: BrinkViewModel, modifier: Modifier,
    openEpisode: () -> Unit, openShow: () -> Unit, play: () -> Unit,
    artworkHeight: androidx.compose.ui.unit.Dp, front: Boolean = true, expansion: () -> Float = { 1f }) {
    val url = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home)
    val theme = rememberCarouselArtworkTheme(episode.artwork, url)
    val palette = theme.colors
    val backdrop = LocalBrinkHomeBackdrop.current
    SideEffect { backdrop?.publishHeroColor(episode.id, palette.background) }
    val haptic = LocalBrinkHaptic.current
    val visibility by remember(expansion) { derivedStateOf { BrinkHeroReveal.alpha(expansion()) > 0f } }
    val canUseOverlayActions by remember(expansion) { derivedStateOf { expansion() >= .60f } }
    MaterialTheme(colorScheme = palette) {
        Card(onClick = { haptic(false); openEpisode() }, modifier = modifier.semantics {
            if (!visibility) contentDescription = "${episode.title}, ${episode.showTitle}"
            customActions = listOf(CustomAccessibilityAction("Open ${episode.showTitle}") { openShow(); true })
        }, shape = RoundedCornerShape(28.dp), colors = CardDefaults.cardColors(containerColor = palette.background),
            border = if (front) BorderStroke(1.dp, palette.onSurface.copy(alpha = .12f)) else null) {
            Box(Modifier.fillMaxWidth().height(artworkHeight)) {
                Cover(episode.artwork, artworkUrl = url, size = artworkHeight,
                    modifier = Modifier.matchParentSize(), cornerRadius = 0.dp, contentScale = ContentScale.Crop)
                Spacer(Modifier.matchParentSize().drawWithCache {
                    val fade = Brush.verticalGradient(
                        0f to theme.top, .05f to theme.top.copy(alpha = 0f),
                        .95f to theme.bottom.copy(alpha = 0f), 1f to theme.bottom,
                    )
                    onDrawBehind { drawRect(fade) }
                })
                if (visibility) {
                    Spacer(Modifier.matchParentSize().graphicsLayer { alpha = BrinkHeroReveal.alpha(expansion()) }.drawWithCache {
                        val shade = Brush.verticalGradient(.48f to palette.background.copy(alpha = 0f),
                            .63f to palette.background.copy(alpha = .83f), .79f to palette.background)
                        onDrawBehind { drawRect(shade) }
                    })
                    Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .graphicsLayer { alpha = BrinkHeroReveal.alpha(expansion()) }
                        .padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val showLink = if (canUseOverlayActions) Modifier.clickable(role = Role.Button) { haptic(false); openShow() } else Modifier
                        Text(episode.showTitle, showLink, style = MaterialTheme.typography.labelLarge,
                            maxLines = 1, overflow = TextOverflow.Ellipsis, color = palette.onSurfaceVariant)
                        Text(episode.title, style = MaterialTheme.typography.headlineSmallEmphasized,
                            maxLines = 2, overflow = TextOverflow.Ellipsis)
                        // Keep the layout fixed while the rail is dragged; hidden buttons don't consume touches.
                        if (canUseOverlayActions) BrinkEpisodeButtons(episode, state, model, play, height = 48.dp)
                        else Spacer(Modifier.height(48.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxResume(episode: Episode, state: BrinkState, model: BrinkViewModel, open: () -> Unit, show: () -> Unit, play: () -> Unit,
    modifier: Modifier) {
    val current = episode.id == state.current?.id
    val live = LocalBrinkPlaybackPosition.current
    val saved = state.resumes[episode.id]?.positionMs ?: 0L
    val duration = if (current && state.durationMs > 0) state.durationMs else episode.durationSeconds * 1000
    val position = remember(current, live, saved) { { if (current) live.value else saved } }
    // Whole minutes only change about once a minute; the bar itself reads the position while drawing.
    val minutesLeft by remember(position, duration) { derivedStateOf { position().let { if (duration > it) (duration - it) / 60_000 else -1L } } }
    val haptic = LocalBrinkHaptic.current
    Card(onClick = { haptic(false); open() }, modifier = modifier, shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(BrinkSpacing.large), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Cover(episode.artwork, size = 52.dp, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home), onClick = show)
                Text(episode.showTitle, Modifier.weight(1f).clickable { haptic(false); show() },
                    style = MaterialTheme.typography.labelMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(episode.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            BrinkListeningProgress(position, duration)
            if (minutesLeft >= 0) Text("$minutesLeft min left", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            // Connected Resume + Download, the same native group as Inbox cards, sized for the narrow rail card.
            BrinkEpisodeButtons(episode, state, model, play, playLabel = "Resume", showQueue = false, height = 48.dp)
        }
    }
}

@Composable
private fun InboxEpisodeCard(episode: Episode, state: BrinkState, model: BrinkViewModel, open: () -> Unit, show: () -> Unit, play: () -> Unit,
    compact: Boolean = false, releaseDate: String? = null) {
    val haptic = LocalBrinkHaptic.current
    val feedback = LocalBrinkFeedback.current
    val actionColors = rememberInboxButtonColors(episode.artwork, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home))
    var menu by remember { mutableStateOf(false) }
    val cardRadius = 32.dp
    val cardInset = 12.dp
    Card(onClick = { haptic(false); open() }, shape = RoundedCornerShape(cardRadius),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = BrinkSpacing.small),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = if (compact) 10.dp else 14.dp),
            verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Cover(episode.artwork, size = if (compact) 48.dp else 64.dp, cornerRadius = if (compact) 12.dp else cardRadius - cardInset,
                    artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Home), onClick = show)
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(episode.showTitle, Modifier.clickable { haptic(false); show() }, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(episode.title, style = MaterialTheme.typography.titleMediumEmphasized,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (releaseDate != null) Text(releaseDate, style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Box {
                    FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); menu = true },
                        shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = actionColors.primaryContainer,
                            contentColor = actionColors.onPrimaryContainer)) {
                        Icon(Icons.Default.MoreVert, "Options for ${episode.title}")
                    }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_play_next_994ffa)) }, onClick = { haptic(false); menu = false; model.enqueue(episode, true) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_add_to_playlist_5d0200)) }, onClick = { haptic(false); menu = false; model.requestPlaylist(episode.id) })
                        DropdownMenuItem(text = { Text(if (episode.id in state.completed) "Mark unplayed" else "Mark played") }, onClick = { haptic(true); menu = false; model.markCompleted(episode.id) })
                        DropdownMenuItem(text = { Text(if (episode.id in state.liked) "Unlike" else "Like") }, onClick = { haptic(true); menu = false; model.like(episode.id) })
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_go_to_show_7a36ae)) }, onClick = { haptic(false); menu = false; show() })
                    }
                }
            }
            if (!compact && episode.description.isNotBlank()) Text(episode.description, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3, overflow = TextOverflow.Ellipsis)
            EpisodeListeningProgress(episode, state)
            MaterialTheme(colorScheme = actionColors) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    BrinkEpisodeButtons(episode, state, model, play, height = if (compact) 48.dp else 56.dp)
                    if (episode.id in state.completed) Text(stringResource(R.string.brink_ui_played_900b1e), style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/** Passive pointer observation; never consumes carousel or card gestures. */
private class CarouselDragState {
    var pressed by mutableStateOf(false)
    var movedAt by mutableLongStateOf(0L)
}
