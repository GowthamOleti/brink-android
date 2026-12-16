package club.cred.brink.tv

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import club.cred.brink.BrinkDevices
import club.cred.brink.BrinkPeer
import club.cred.brink.displayTime
import club.cred.brink.BrinkInboxPolicy
import club.cred.brink.BrinkSpacing
import club.cred.brink.BrinkState
import club.cred.brink.BrinkViewModel
import club.cred.brink.BrinkYouTubeFeedUrl
import club.cred.brink.Episode
import club.cred.brink.Show
import club.cred.brink.rememberBrinkContinueListening
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What the hero area describes: the focused card, or the current episode before anything is focused. */
private data class Featured(val key: String, val label: String, val title: String, val subtitle: String, val meta: String, val art: Any?)

private fun Episode.canPlayFromShelf(state: BrinkState) =
    state.connected && !state.restoring && !state.loadFailed && !BrinkYouTubeFeedUrl.isWatch(this)

private fun Episode.featured(label: String, state: BrinkState, quickPlay: Boolean = false): Featured {
    val hint = if (quickPlay && canPlayFromShelf(state))
        "Hold Select to play" else ""
    return Featured("e:$id", label, title, showTitle, listOf(episodeMeta(this, state), hint).filter { it.isNotBlank() }.joinToString(" · "), art())
}
private fun Show.featured() = Featured("s:$id", "Podcast", title, publisher, category, art())

private const val NewEpisodeDays = 14L
private const val ShelfLimit = 24

/**
 * Immersive home, in the Google TV style: the focused card's artwork fills the top of the screen behind
 * its title, and shelves of Continue listening, Up Next, new episodes and followed podcasts sit below.
 * Catalog reads run off the main thread and each shelf holds at most [ShelfLimit] previews.
 */
@Composable
internal fun TvHome(model: BrinkViewModel, state: BrinkState, navigate: (TvRoute) -> Unit,
    signIn: (() -> Unit)?, findPodcasts: () -> Unit) {
    val current = state.current
    fun playFromShelf(episode: Episode) {
        if (!episode.canPlayFromShelf(state)) return
        if (episode.id == current?.id) {
            if (!state.playing && !state.buffering) model.togglePlayback()
        } else model.play(episode)
        if (model.state.value.streamWarning == null) navigate(TvRoute.NowPlaying)
    }
    val continueListening = rememberBrinkContinueListening(state, model, limit = 12).orEmpty()
    val upNext by produceState(emptyList<Episode>(), state.queue, current?.id, state.catalogVersion) {
        value = try { model.readEpisodePreviews(state.queue.asSequence().filter { it != current?.id }.take(ShelfLimit).toList()) }
            catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { value }
    }
    // loadingShows: a just-followed feed is saved after the follow itself, so read again once it finishes loading.
    val latest by produceState(emptyList<Episode>(), state.shows, state.followed, state.catalogVersion, state.loadingShows,
        state.completed, state.archived) {
        value = try {
            val since = System.currentTimeMillis() - NewEpisodeDays * 86_400_000
            val recent = model.recentShowPreviews(state.shows, state.followed, since, includeUndated = false)
            withContext(Dispatchers.Default) {
                BrinkInboxPolicy.followedEpisodes(recent, state.followed, since).asSequence()
                    .filter { it.id !in state.completed && it.id !in state.archived }.take(ShelfLimit).toList()
            }
        } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { value }
    }
    val followed = remember(state.shows, state.followed) {
        state.shows.filter { it.id in state.followed && it.id != "local-files" }.sortedBy { it.title.lowercase() }
    }
    val empty = followed.isEmpty() && current == null && continueListening.isEmpty() && upNext.isEmpty()
    if (empty) {
        LaunchedEffect(Unit) { model.loadDiscover() }
    }

    var focused by remember { mutableStateOf<Featured?>(null) }
    val fallback = current?.featured(if (state.playing) "Now playing" else "Continue listening", state)
        ?: continueListening.firstOrNull()?.featured("Continue listening", state)
        ?: latest.firstOrNull()?.featured("New episode", state)
        ?: followed.firstOrNull()?.featured()
    // Let focus settle before swapping the backdrop, so holding the D-pad doesn't decode every cover.
    val hero by produceState(focused ?: fallback, focused, fallback) { delay(if (focused == null) 0 else 160); value = focused ?: fallback }
    val page = MaterialTheme.colorScheme.background
    val decode = backdropDecodePx()

    Box(Modifier.fillMaxSize()) {
        Crossfade(hero?.art, Modifier.align(Alignment.TopEnd).fillMaxWidth(.58f).fillMaxHeight(.72f),
            animationSpec = tween(220), label = "home-backdrop") { art ->
            if (art != null) Box(Modifier.fillMaxSize()) {
                Artwork(art, Modifier.fillMaxSize(), corner = 0.dp, decodePx = decode)
                backdropScrims(page).forEach { Box(Modifier.matchParentSize().background(it)) }
            }
        }
        Column(Modifier.fillMaxSize()) {
            if (empty) TvWelcome(signIn, findPodcasts, Modifier.height(TvHeroHeight))
            else TvHero(hero, Modifier.height(TvHeroHeight))
            val shows = if (empty) state.discoveryShows.take(ShelfLimit) else followed
            // First run focuses the welcome buttons; otherwise the first card (or the card focused before leaving).
            val firstShelf = if (empty) remember { FocusRequester() } else rememberInitialFocus()
            val firstKey = when {
                current != null -> "now"
                continueListening.isNotEmpty() -> "continue"
                upNext.isNotEmpty() -> "upnext"
                latest.isNotEmpty() -> "latest"
                shows.isNotEmpty() -> "shows"
                else -> null
            }
            fun first(key: String): Modifier = if (key == firstKey) Modifier.focusRequester(firstShelf) else Modifier
            val devices by BrinkDevices.state.collectAsState()
            LazyColumn(Modifier.weight(1f).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space400),
                contentPadding = PaddingValues(top = BrinkSpacing.space100, bottom = BrinkSpacing.space600)) {
                if (current != null) item(key = "now") {
                    EpisodeShelf("Now playing", listOf(current), state, first("now"), open = { navigate(TvRoute.NowPlaying) },
                        onFocus = { focused = it.featured(if (state.playing) "Now playing" else "Paused", state) })
                }
                if (devices.peers.size > 1) {
                    item(key = "devices") {
                        TvShelfTitle(devices.message.ifEmpty { "Devices" }, Modifier.padding(start = TvHorizontalMargin))
                    }
                    items(devices.peers, key = { "device-" + it.id }) { peer ->
                        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            val name = if (peer.id == devices.self) "This TV" else peer.name
                            TvDeviceStatus(name, peer)
                            if (peer.title.isNotBlank() || peer.sleeping) {
                                if (!peer.sleeping) Text(peer.title, Modifier.padding(horizontal = TvHorizontalMargin), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
                                    contentPadding = PaddingValues(horizontal = TvHorizontalMargin, vertical = BrinkSpacing.space100)) {
                                    items(devices.actions(peer)) { action ->
                                        TvAction(action.label, { BrinkDevices.control(action) }, primary = action.to == devices.self)
                                    }
                                }
                            }
                        }
                    }
                }
                if (continueListening.isNotEmpty()) item(key = "continue") {
                    EpisodeShelf("Continue listening", continueListening, state, first("continue"),
                        play = ::playFromShelf, open = { navigate(TvRoute.EpisodeDetails(it.id, it)) },
                        onFocus = { focused = it.featured("Continue listening", state, quickPlay = true) })
                }
                if (upNext.isNotEmpty()) item(key = "upnext") {
                    EpisodeShelf("Up Next", upNext, state, first("upnext"),
                        play = ::playFromShelf, open = { navigate(TvRoute.EpisodeDetails(it.id, it)) },
                        onFocus = { focused = it.featured("Up Next", state, quickPlay = true) })
                }
                if (latest.isNotEmpty()) item(key = "latest") {
                    EpisodeShelf("New episodes", latest, state, first("latest"),
                        play = ::playFromShelf, open = { navigate(TvRoute.EpisodeDetails(it.id, it)) },
                        onFocus = { focused = it.featured("New episode", state, quickPlay = true) })
                }
                if (shows.isNotEmpty()) item(key = "shows") {
                    val requester = first("shows")
                    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
                        TvShelfTitle(if (empty) "Popular podcasts" else "Your podcasts")
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space250),
                            contentPadding = PaddingValues(horizontal = TvHorizontalMargin, vertical = BrinkSpacing.space100)) {
                            items(shows, key = { it.id }) { show ->
                                ShowCard(show, { model.openShow(show.id)?.let { navigate(TvRoute.Show(it)) } },
                                    Modifier.width(152.dp).then(if (show === shows.first()) requester else Modifier),
                                    onFocus = { focused = show.featured() })
                            }
                        }
                    }
                }
            }
        }
    }
}

internal val TvHeroHeight = 224.dp

@Composable
private fun TvHero(hero: Featured?, modifier: Modifier) {
    Column(modifier.fillMaxWidth(.55f).padding(start = TvHorizontalMargin, top = BrinkSpacing.space200),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
        if (hero == null) return@Column
        Text(hero.label.uppercase(), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(hero.title, style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (hero.subtitle.isNotBlank()) Text(hero.subtitle, style = MaterialTheme.typography.titleMedium, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        if (hero.meta.isNotBlank()) Text(hero.meta, style = MaterialTheme.typography.bodyLarge, maxLines = 1,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** First run: bring the phone library over with Google, or start following shows here. */
@Composable
private fun TvWelcome(signIn: (() -> Unit)?, findPodcasts: () -> Unit, modifier: Modifier) {
    val focus = rememberInitialFocus()
    Column(modifier.fillMaxWidth(.6f).padding(start = TvHorizontalMargin, top = BrinkSpacing.space200),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        Text("Your podcasts, on the big screen", style = MaterialTheme.typography.headlineLarge, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
        Text(if (signIn != null) "Sign in with the Google account you use with Brink on your phone to bring over your podcasts, Up Next and progress."
            else "Search for podcasts to follow. Progress and Up Next stay on this TV.",
            style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
            overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
            if (signIn != null) TvAction("Sign in with Google", signIn, Modifier.focusRequester(focus), primary = true)
            TvAction("Find podcasts", findPodcasts, if (signIn == null) Modifier.focusRequester(focus) else Modifier, primary = signIn == null)
        }
    }
}

@Composable
private fun EpisodeShelf(title: String, episodes: List<Episode>, state: BrinkState, modifier: Modifier,
    play: ((Episode) -> Unit)? = null, open: (Episode) -> Unit, onFocus: (Episode) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        TvShelfTitle(title)
        LazyRow(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space250),
            contentPadding = PaddingValues(horizontal = TvHorizontalMargin, vertical = BrinkSpacing.space100)) {
            items(episodes, key = { it.id }) { episode ->
                val quickPlay = play?.takeIf { episode.canPlayFromShelf(state) }
                EpisodeCard(episode, state, { open(episode) }, if (episode === episodes.first()) modifier else Modifier,
                    width = 152.dp, onLongClick = quickPlay?.let { action -> { action(episode) } },
                    onFocus = { onFocus(episode) }, restoreKey = "$title:${episode.id}")
            }
        }
    }
}

@Composable
private fun TvDeviceStatus(name: String, peer: BrinkPeer) {
    Text("$name · ${peer.status(peer.displayTime())}", Modifier.padding(start = TvHorizontalMargin),
        style = MaterialTheme.typography.labelLarge)
}
