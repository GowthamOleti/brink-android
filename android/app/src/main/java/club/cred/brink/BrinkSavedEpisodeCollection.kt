@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private data class SavedCollectionPage(val title: String, val query: String, val episodes: List<Episode>, val total: Int)

internal fun Episode.matchesCollectionQuery(query: String): Boolean =
    title.contains(query, ignoreCase = true) || showTitle.contains(query, ignoreCase = true)

@Composable
internal fun BrinkSavedEpisodeCollection(title: String, state: BrinkState, model: BrinkViewModel,
    play: (Episode) -> Unit, show: (String) -> Unit, onBack: (() -> Unit)?) {
    if (title !in setOf("History", "Liked", "Files", "Archive")) { EmptyCollection(stringResource(R.string.brink_ui_nothing_here_yet_49abaf), stringResource(R.string.brink_ui_choose_a_collection_from_library_ff305d)); return }
    var search by rememberSaveable(title) { mutableStateOf("") }
    val query = search.trim()
    var limit by rememberSaveable(title, query) { mutableIntStateOf(50) }
    val relevantHistory = remember(title, state.history) {
        if (title == "History") state.history.map { it.episodeId } else emptyList()
    }
    val relevantLiked = if (title == "Liked") state.liked else emptySet()
    val filesSort = state.librarySettings.filesSort
    var sortMenu by remember { mutableStateOf(false) }
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val page by produceState<SavedCollectionPage?>(null, title, query, state.shows, state.catalogVersion, state.archived, relevantHistory, relevantLiked, limit, filesSort, readable) {
        if (!readable) { value = null; return@produceState }
        if (query.isNotEmpty()) delay(200)
        try { value = model.readCatalog { app, check ->
            if (title == "History") {
                val pageRows = ArrayList<Episode>(limit)
                var total = 0
                for (episode in batchedPreviews(app, relevantHistory, check)) {
                    if (episode.matchesCollectionQuery(query)) {
                        total++
                        if (pageRows.size < limit) pageRows.add(episode)
                    }
                }
                SavedCollectionPage(title, query, pageRows, total)
            } else {
                val context = BrinkSmartPlaylistContext(state.shows.mapTo(HashSet()) { it.id }, emptyList(), emptySet(), emptySet(),
                    emptySet(), relevantLiked, System.currentTimeMillis(), state.archived)
                val rules = BrinkSmartRules(showIds = if (title == "Files") setOf("local-files") else emptySet(), likedOnly = title == "Liked",
                    sort = if (title == "Files") brinkFilesSmartSort(filesSort) else BrinkSmartSort.Newest,
                    includeArchived = title == "Archive")
                val catalog = when (title) {
                    "Archive" -> batchedPreviews(app, state.archived, check)
                    "Liked" -> batchedPreviews(app, relevantLiked, check)
                    else -> BrinkCatalogStore.browsePreviews(app, "local-files", check)
                }
                val candidates = if (query.isEmpty()) catalog else catalog.filter { check(); it.matchesCollectionQuery(query) }
                val result = BrinkSmartPlaylistEngine.evaluate(candidates, rules, context, limit) { check() }
                SavedCollectionPage(title, query, result.episodes, result.totalCount)
            }
        } } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last page until the catalog settles. */ }
    }
    val ready = page?.takeIf { it.title == title && it.query == query && readable }
    val episodes = ready?.episodes.orEmpty()
    val shownIds = remember(episodes) { episodes.map { it.id } }
    val selection = rememberBrinkEpisodeSelection("saved:$title:$query")
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    val pagePadding = brinkPageContentPadding()
    Column(Modifier.fillMaxSize().imePadding()) {
        if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
            BrinkBulkSelectionBar(selection, state, model, shownIds)
        }
        LazyColumn(Modifier.weight(1f), contentPadding =
            if (selection.active) PaddingValues(bottom = pagePadding.calculateBottomPadding()) else pagePadding) {
            if (!selection.active) item(key = "collection-header") {
                BrinkPageHeader(if (title == "History") brinkUiLabel("Listening history") else brinkUiLabel(title),
                    Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium), onBack = onBack) {
                    val actions = buildList {
                        if (episodes.isNotEmpty()) add(BrinkIconAction(Icons.Default.Checklist,
                            stringResource(R.string.brink_ui_select_2a7802), !state.bulkWorking) { selection.start() })
                        if (title == "Files") add(BrinkIconAction(Icons.AutoMirrored.Filled.Sort, brinkUiLabel(filesSort.label)) { sortMenu = true })
                    }
                    if (actions.isNotEmpty()) BrinkIconActionGroup(actions) {
                        DropdownMenu(sortMenu, { sortMenu = false }) {
                            BrinkFilesSort.entries.forEach { option -> DropdownMenuItem(text = { Text(brinkUiLabel(option.label)) },
                                onClick = { sortMenu = false; model.updateLibrarySettings { it.copy(filesSort = option) } },
                                trailingIcon = { if (option == filesSort) Icon(Icons.Default.Check, null) }) }
                        }
                    }
                }
            }
            if (!selection.active) item(key = "collection-search") {
                Box(Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.large)) {
                    BrinkPageSearchField(search, stringResource(R.string.brink_search_collection)) { search = it.take(120) }
                }
            }
            if (title == "Files" && query.isEmpty()) item {
                PrimaryAction(stringResource(R.string.brink_ui_import_audio_77fd62), Icons.Default.AudioFile,
                    Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium)) { show("__import_audio__") }
            }
            if (ready == null) item {
                Box(Modifier.fillMaxWidth().padding(BrinkSpacing.gutter), contentAlignment = Alignment.Center) { BrinkLoadingIndicator() }
            }
            else if (episodes.isEmpty()) item {
                if (query.isNotEmpty()) EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619), "", Icons.Default.Search)
                else EmptyCollection(stringResource(R.string.brink_ui_nothing_here_yet_49abaf),
                    stringResource(R.string.brink_ui_your_saved_episodes_will_appear_here_2493c4))
            }
            items(episodes, key = { it.id }) { episode ->
                EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                    { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
            }
            if ((ready?.total ?: 0) > episodes.size) item {
                TextButton(onClick = { limit = (limit + 50).coerceAtMost(1000) }, enabled = limit < 1000,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium)) {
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

/** Saved IDs (up to 500 history entries, every archived episode) in batches: one read transaction and one
 * show-record parse per show per batch, instead of four reads and a show-record parse for every ID. */
private fun batchedPreviews(app: android.content.Context, ids: Iterable<String>, check: () -> Unit): Sequence<Episode> =
    ids.asSequence().chunked(64).flatMap { chunk ->
        check()
        BrinkCatalogStore.previews(app, chunk).asSequence().filterNotNull()
    }
