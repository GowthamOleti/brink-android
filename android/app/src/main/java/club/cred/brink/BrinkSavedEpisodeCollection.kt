package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

private data class SavedCollectionPage(val title: String, val episodes: List<Episode>, val total: Int)

@Composable
internal fun BrinkSavedEpisodeCollection(title: String, state: BrinkState, model: BrinkViewModel,
    play: (Episode) -> Unit, show: (String) -> Unit) {
    if (title !in setOf("History", "Liked", "Files")) { EmptyCollection(stringResource(R.string.brink_ui_nothing_here_yet_49abaf), stringResource(R.string.brink_ui_choose_a_collection_from_library_ff305d)); return }
    var limit by rememberSaveable(title) { mutableIntStateOf(50) }
    val historyIds = remember(state.history) { state.history.map { it.episodeId } }
    val relevantHistory = if (title == "History") historyIds else emptyList()
    val relevantLiked = if (title == "Liked") state.liked else emptySet()
    val filesSort = state.librarySettings.filesSort
    var sortMenu by remember { mutableStateOf(false) }
    val page by produceState<SavedCollectionPage?>(null, title, state.shows, state.archived, relevantHistory, relevantLiked, limit, filesSort) {
        value = withContext(Dispatchers.Default) {
            if (title == "History") {
                val episodes = relevantHistory.mapNotNull(model::episodePreview)
                SavedCollectionPage(title, episodes.take(limit), episodes.size)
            } else {
                val scope = coroutineContext
                val context = BrinkSmartPlaylistContext(state.shows.mapTo(HashSet()) { it.id }, emptyList(), emptySet(), emptySet(), emptySet(), relevantLiked, System.currentTimeMillis(), state.archived)
                val rules = BrinkSmartRules(showIds = if (title == "Files") setOf("local-files") else emptySet(), likedOnly = title == "Liked",
                    sort = if (title == "Files") brinkFilesSmartSort(filesSort) else BrinkSmartSort.Newest)
                val result = BrinkSmartPlaylistEngine.evaluate(state.shows.asSequence().flatMap { it.episodes.asSequence() }, rules, context, limit) { scope.ensureActive() }
                SavedCollectionPage(title, result.episodes, result.totalCount)
            }
        }
    }
    val ready = page?.takeIf { it.title == title }
    val episodes = ready?.episodes.orEmpty()
    val shownIds = remember(episodes) { episodes.map { it.id } }
    val selection = rememberBrinkEpisodeSelection("saved:$title")
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    Column(Modifier.fillMaxSize()) {
        if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
            BrinkBulkSelectionBar(selection, state, model, shownIds)
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(top = if (selection.active) 0.dp else LocalBrinkPageTopInset.current,
            bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium)
                    if (title == "Files") Box {
                        TextButton(onClick = { sortMenu = true }) { Text(brinkUiLabel(filesSort.label)) }
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            BrinkFilesSort.entries.forEach { option -> DropdownMenuItem(text = { Text(brinkUiLabel(option.label)) },
                                onClick = { sortMenu = false; model.updateLibrarySettings { it.copy(filesSort = option) } },
                                trailingIcon = { if (option == filesSort) Icon(Icons.Default.Check, null) }) }
                        }
                    }
                    if (!selection.active) TextButton(onClick = { selection.start() }, enabled = episodes.isNotEmpty() && !state.bulkWorking) { Text(stringResource(R.string.brink_ui_select_2a7802)) }
                }
            }
            if (title == "Files") item { PrimaryAction(stringResource(R.string.brink_ui_import_audio_77fd62), Icons.Default.AudioFile, Modifier.padding(horizontal = 24.dp)) { show("__import_audio__") } }
            if (ready == null) item { Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            else if (episodes.isEmpty()) item { EmptyCollection(stringResource(R.string.brink_ui_nothing_here_yet_49abaf), stringResource(R.string.brink_ui_your_saved_episodes_will_appear_here_2493c4)) }
            items(episodes, key = { it.id }) { episode ->
                EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                    { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
            }
            if ((ready?.total ?: 0) > episodes.size) item {
                TextButton(onClick = { limit = (limit + 50).coerceAtMost(1000) }, enabled = limit < 1000,
                    modifier = Modifier.fillMaxWidth().padding(16.dp)) {
                    Text(if (limit < 1000) "Load more · ${episodes.size} of ${ready?.total}" else "Showing the first 1000 episodes")
                }
            }
        }
    }
}

internal fun brinkFilesSmartSort(sort: BrinkFilesSort): BrinkSmartSort = when (sort) {
    BrinkFilesSort.Newest -> BrinkSmartSort.Newest; BrinkFilesSort.Oldest -> BrinkSmartSort.Oldest
    BrinkFilesSort.TitleAscending -> BrinkSmartSort.TitleAscending; BrinkFilesSort.TitleDescending -> BrinkSmartSort.TitleDescending
    BrinkFilesSort.Shortest -> BrinkSmartSort.Shortest; BrinkFilesSort.Longest -> BrinkSmartSort.Longest
}
