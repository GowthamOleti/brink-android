@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AudioFile
import androidx.compose.material.icons.filled.Archive
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Checklist
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private data class SavedCollectionPage(val title: String, val query: String, val episodes: List<Episode>, val total: Int)

internal fun Episode.matchesCollectionQuery(query: String): Boolean =
    title.contains(query, ignoreCase = true) || showTitle.contains(query, ignoreCase = true)

@Composable
internal fun BrinkSavedEpisodeCollection(title: String, state: BrinkState, model: BrinkViewModel,
    play: (Episode) -> Unit, show: (String) -> Unit, openEpisode: (String) -> Unit, onBack: (() -> Unit)?) {
    val liked = title == "Liked"
    if (title !in setOf("Liked", "Files", "Archive")) { EmptyCollection(stringResource(R.string.brink_ui_nothing_here_yet_49abaf), stringResource(R.string.brink_ui_choose_a_collection_from_library_ff305d)); return }
    var search by rememberSaveable(title) { mutableStateOf("") }
    val query = search.trim()
    var limit by rememberSaveable(title, query) { mutableIntStateOf(50) }
    val relevantLiked = if (title == "Liked") state.liked else emptySet()
    val filesSort = state.librarySettings.filesSort
    var sortMenu by remember { mutableStateOf(false) }
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val pageMemory = BrinkPageMemory.key("saved:$title")
    val page by produceState<SavedCollectionPage?>(BrinkPageMemory.get(pageMemory), title, query, state.shows, state.catalogVersion, state.archived, relevantLiked, limit, filesSort, readable) {
        if (!readable) { value = null; return@produceState }
        if (query.isNotEmpty()) delay(200)
        try { value = BrinkPageMemory.remember(pageMemory, model.readCatalog { app, check ->
            val context = BrinkSmartPlaylistContext(state.shows.mapTo(HashSet()) { it.id }, emptyList(), emptySet(), emptySet(),
                emptySet(), relevantLiked, System.currentTimeMillis(), state.archived)
            val rules = BrinkSmartRules(showIds = if (title == "Files") setOf("local-files") else emptySet(), likedOnly = title == "Liked",
                sort = if (title == "Files") brinkFilesSmartSort(filesSort) else BrinkSmartSort.Newest,
                // Likes stay when an episode is archived; hiding those made the list shorter than the Liked count.
                includeArchived = title == "Archive" || title == "Liked")
            val catalog = when (title) {
                "Archive" -> batchedPreviews(app, state.archived, check)
                "Liked" -> batchedPreviews(app, relevantLiked, check)
                else -> BrinkCatalogStore.browsePreviews(app, "local-files", check)
            }
            val candidates = if (query.isEmpty()) catalog else catalog.filter { check(); it.matchesCollectionQuery(query) }
            val result = BrinkSmartPlaylistEngine.evaluate(candidates, rules, context, if (liked) maxOf(limit, 100) else limit) { check() }
            SavedCollectionPage(title, query, result.episodes, result.totalCount)
        }) } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the last page until the catalog settles. */ }
    }
    val ready = page?.takeIf { it.title == title && it.query == query && readable }
    val episodes = remember(ready, limit) { ready?.episodes.orEmpty().take(limit) }
    val shownIds = remember(episodes) { episodes.map { it.id } }
    val selection = rememberBrinkEpisodeSelection("saved:$title:$query")
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    val pagePadding = brinkPageContentPadding()
    val listState = rememberLazyListState()
    Column(Modifier.fillMaxSize().imePadding()) {
        if (liked && !selection.active) {
            BrinkCollectionTopBar(brinkUiLabel(title), onBack) {
                if (episodes.isNotEmpty()) ActionIcon(Icons.Default.Checklist, stringResource(R.string.brink_ui_select_2a7802),
                    enabled = !state.bulkWorking) { selection.start() }
            }
        }
        if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
            BrinkBulkSelectionBar(selection, state, model, shownIds)
        }
        LazyColumn(Modifier.weight(1f), state = listState, contentPadding =
            if (selection.active || liked) PaddingValues(bottom = pagePadding.calculateBottomPadding()) else pagePadding) {
            if (!selection.active && !liked) item(key = "collection-header") {
                val actions = buildList {
                    if (episodes.isNotEmpty()) add(BrinkIconAction(Icons.Default.Checklist,
                        stringResource(R.string.brink_ui_select_2a7802), !state.bulkWorking) { selection.start() })
                    if (title == "Files") add(BrinkIconAction(Icons.AutoMirrored.Filled.Sort, brinkUiLabel(filesSort.label)) { sortMenu = true })
                }
                BrinkPageHeader(brinkUiLabel(title),
                    Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium), onBack = onBack) {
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
                    BrinkPageSearchField(search, stringResource(if (liked) R.string.brink_search_liked else R.string.brink_search_collection)) { search = it.take(120) }
                }
            }
            if (liked && episodes.isNotEmpty() && !selection.active && query.isEmpty()) item(key = "liked-hero") {
                val count = ready?.total ?: episodes.size
                val queueIds = ready?.episodes.orEmpty().take(100).map { it.id }
                BrinkCollectionHero(
                    title = stringResource(R.string.brink_collection_liked_episodes),
                    category = stringResource(R.string.brink_collection_favourites),
                    summary = pluralStringResource(R.plurals.brink_queue_episodes, count, count),
                    artwork = episodes.take(8),
                    icon = BrinkLibraryCollection.Liked.icon,
                    playLabel = stringResource(R.string.brink_ui_play_latest_146143),
                    enabled = state.connected && !state.bulkWorking,
                    onPlay = { play(episodes.first()) },
                    onPlayLater = { model.bulkEpisodes(queueIds, BrinkBulkAction.PlayLast) },
                    queueIsLimited = count > queueIds.size,
                )
            }
            if (title == "Files" && query.isEmpty()) item {
                PrimaryAction(stringResource(R.string.brink_ui_import_audio_77fd62), Icons.Default.AudioFile,
                    Modifier.padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium)) { show("__import_audio__") }
            }
            if (ready == null) item {
                BrinkRowSkeletons(episode = true)
            }
            else if (episodes.isEmpty()) item {
                if (query.isNotEmpty()) EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619),
                    stringResource(R.string.brink_empty_search_support), Icons.Default.Search, BrinkEmptyStyle.Search) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { search = "" }
                } else {
                    val (emptyTitle, message, icon) = when (title) {
                        "Liked" -> Triple(R.string.brink_empty_liked, R.string.brink_empty_liked_support, BrinkLibraryCollection.Liked.icon)
                        "Archive" -> Triple(R.string.brink_empty_archived, R.string.brink_empty_archived_support, Icons.Default.Archive)
                        else -> Triple(R.string.brink_empty_files, R.string.brink_empty_files_support, Icons.Default.AudioFile)
                    }
                    EmptyCollection(stringResource(emptyTitle), stringResource(message), icon)
                }
            }
            items(episodes, key = { it.id }) { episode ->
                val row: @Composable () -> Unit = { EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                    { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection,
                    showDivider = !liked || selection.active,
                    openDetails = if (liked) ({ openEpisode(episode.id) }) else null,
                    preferPlayback = liked, collectionCard = liked,
                    extraMenu = if (title != "Files") null else { dismiss ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.brink_ui_episode_details_8476bd)) },
                            leadingIcon = { Icon(Icons.Default.Info, contentDescription = null) },
                            onClick = { dismiss(); openEpisode(episode.id) },
                        )
                    }) }
                if (liked && !selection.active) BrinkCollectionEpisodeCard(row) else row()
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
internal fun batchedPreviews(app: android.content.Context, ids: Iterable<String>, check: () -> Unit): Sequence<Episode> =
    ids.asSequence().chunked(64).flatMap { chunk ->
        check()
        BrinkCatalogStore.previews(app, chunk).asSequence().filterNotNull()
    }
