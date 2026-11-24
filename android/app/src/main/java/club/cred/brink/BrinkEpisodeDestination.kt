@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.BookmarkBorder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** One targeted browse record, never a full-library lookup or a publisher network request. */
internal object BrinkEpisodeDestinationLookup {
    fun load(id: String, checkCurrent: () -> Unit, readPreview: (String) -> Episode?): Episode? {
        require(BrinkEpisodeLaunchIntents.validId(id))
        checkCurrent()
        val episode = readPreview(id)
        checkCurrent()
        require(episode == null || episode.id == id) { "Episode lookup returned another destination" }
        return episode
    }
}

private sealed interface EpisodeDestinationState {
    data object Loading : EpisodeDestinationState
    data object Unavailable : EpisodeDestinationState
    data object Failed : EpisodeDestinationState
    data class Ready(val episode: Episode) : EpisodeDestinationState
}
private data class EpisodeDestinationRead(val id: String, val epoch: Long, val result: EpisodeDestinationState)

/** Both Home and notifications use this saved ID destination. Opening it never requests playback. */
@Composable
internal fun BrinkEpisodeDestination(id: String, state: BrinkState, model: BrinkViewModel,
    onClose: () -> Unit, onShow: (String) -> Unit, onLibrary: () -> Unit, play: (Episode) -> Unit, playAt: (Episode, Long) -> Unit) {
    val context = LocalContext.current.applicationContext
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    var retry by remember(id) { mutableIntStateOf(0) }
    val read by produceState<EpisodeDestinationRead?>(null, id, epoch, readable, retry) {
        value = null
        if (!readable) return@produceState
        value = withContext(Dispatchers.IO) {
            try {
                val task = currentCoroutineContext()
                BrinkStorage.transaction(context) {
                    val revision = BrinkStorage.playbackRevision().library
                    val episode = BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                        task.ensureActive()
                        check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() &&
                            revision == BrinkStorage.playbackRevision().library) { "Library changed while opening episode" }
                    }, readPreview = { BrinkCatalogStore.preview(context, it) })
                    EpisodeDestinationRead(id, epoch, episode?.let(EpisodeDestinationState::Ready) ?: EpisodeDestinationState.Unavailable)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { EpisodeDestinationRead(id, epoch, EpisodeDestinationState.Failed) }
        }
    }
    val destination = if (readable) read?.takeIf { it.id == id && it.epoch == epoch }?.result ?: EpisodeDestinationState.Loading
        else EpisodeDestinationState.Loading
    val colors = (destination as? EpisodeDestinationState.Ready)?.episode?.let { rememberShowColors(it.artwork, it.artworkUrl) }
        ?: MaterialTheme.colorScheme
    MaterialTheme(colorScheme = colors) {
        BrinkFullScreen(onDismiss = onClose) { dismiss ->
            when (destination) {
                is EpisodeDestinationState.Ready -> key(id) {
                    BrinkEpisodePage(destination.episode, state, model, dismiss, onShow, play, playAt)
                }
                else -> Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                        FilledTonalIconButton(onClick = dismiss, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(12.dp).size(48.dp)) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
                        }
                        Column(Modifier.weight(1f).fillMaxWidth().padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                            horizontalAlignment = Alignment.CenterHorizontally) {
                            when (destination) {
                                EpisodeDestinationState.Loading -> { BrinkLoadingIndicator(); Text(stringResource(R.string.brink_ui_opening_episode_9aac60)) }
                                EpisodeDestinationState.Unavailable -> {
                                    Text(stringResource(R.string.brink_ui_episode_unavailable_76c9fe), style = MaterialTheme.typography.titleLarge)
                                    Text(stringResource(R.string.brink_ui_this_episode_is_no_longer_available_in_your_librar_aaee4d))
                                    FilledTonalButton(onClick = onLibrary, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_open_library_11e903)) }
                                }
                                else -> {
                                    Text(stringResource(R.string.brink_ui_the_episode_could_not_load_your_library_is_unchang_fdddb2))
                                    FilledTonalButton(onClick = { retry++ }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_retry_942087)) }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrinkEpisodePage(episode: Episode, state: BrinkState, model: BrinkViewModel, dismiss: () -> Unit,
    show: (String) -> Unit, play: (Episode) -> Unit, playAt: (Episode, Long) -> Unit) {
    val colors = MaterialTheme.colorScheme
    var bookmarks by rememberSaveable(episode.id) { mutableStateOf(false) }
    Scaffold(topBar = {
        TopAppBar(title = {}, navigationIcon = {
            FilledTonalIconButton(onClick = dismiss, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(start = 12.dp).size(48.dp)) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.brink_ui_back_76900f))
            }
        }, actions = { BrinkEpisodePageActions(episode, state, model) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background.copy(alpha = .85f)))
    }, bottomBar = { BrinkEpisodeToolbar(episode, state, model, play = { dismiss(); play(episode) }) }) { padding ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp,
            top = padding.calculateTopPadding() + 24.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            item { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Cover(episode.artwork, size = 88.dp, artworkUrl = brinkEpisodeArtwork(episode, BrinkArtworkSurface.Lists), onClick = { show(episode.showId); dismiss() })
                TextButton(onClick = { show(episode.showId); dismiss() }) { Text(episode.showTitle) }
            } }
            item { Text(episode.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis) }
            item { Text(episode.date, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            state.linkStart?.takeIf { it.first == episode.id }?.let { (_, start) -> item {
                FilledTonalButton(onClick = { dismiss(); playAt(episode, start) }, enabled = state.connected, shapes = ButtonDefaults.shapes()) {
                    Icon(Icons.Default.PlayArrow, null); Spacer(Modifier.width(8.dp)); Text("Play from ${BrinkShareLinks.clock(start)}")
                }
            } }
            item { BrinkEpisodeShareRow(episode, state, model) }
            item { BrinkYouTubeCompanionAction(episode) }
            item { FilledTonalButton(onClick = { bookmarks = true }, shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.BookmarkBorder, null); Spacer(Modifier.width(8.dp)); Text(stringResource(R.string.brink_ui_bookmarks_96316f))
            } }
            item { Text(stringResource(R.string.brink_ui_episode_notes_8ef7ac), style = MaterialTheme.typography.titleLarge) }
            item { BrinkShowNotes(episode) { position -> if (state.connected) { dismiss(); playAt(episode, position) } } }
        }
    }
    if (bookmarks) BrinkPlayerBookmarkSheet(episode, state, model, playerContext = false) { bookmarks = false }
}
