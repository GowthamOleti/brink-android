@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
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
    // iPhone Hide Played and Archived also applies to Liked; the likes themselves are kept.
    val hideFinished = title == "Liked" && state.playbackSettings.hidePlayedArchived
    val relevantCompleted = if (hideFinished) state.completed else emptySet()
    val filesSort = state.librarySettings.filesSort
    var sortMenu by remember { mutableStateOf(false) }
    var restoreAll by rememberSaveable(title) { mutableStateOf(false) }
    var deletingFiles by remember(title) { mutableStateOf<List<String>?>(null) }
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val pageMemory = BrinkPageMemory.key("saved:$title")
    var retry by remember(title) { mutableIntStateOf(0) }
    var failed by remember(title) { mutableStateOf(false) }
    val page by produceState<SavedCollectionPage?>(BrinkPageMemory.get(pageMemory), title, query, state.shows, state.catalogVersion, state.archived, relevantLiked, relevantCompleted, hideFinished, limit, filesSort, readable, retry) {
        failed = false
        if (!readable) { value = null; return@produceState }
        if (query.isNotEmpty()) delay(200)
        try { value = BrinkPageMemory.remember(pageMemory, model.readCatalog { app, check ->
            val context = BrinkSmartPlaylistContext(state.shows.mapTo(HashSet()) { it.id }, emptyList(), relevantCompleted, emptySet(),
                emptySet(), relevantLiked, System.currentTimeMillis(), state.archived)
            val rules = BrinkSmartRules(showIds = if (title == "Files") setOf("local-files") else emptySet(), likedOnly = title == "Liked",
                sort = if (title == "Files") brinkFilesSmartSort(filesSort) else BrinkSmartSort.Newest,
                // Likes stay when an episode is archived; hiding those made the list shorter than the Liked count.
                includeArchived = title == "Archive" || (title == "Liked" && !hideFinished),
                status = if (hideFinished) BrinkSmartStatus.Unfinished else BrinkSmartStatus.Any)
            val catalog = when (title) {
                "Archive" -> batchedPreviews(app, state.archived, check)
                "Liked" -> batchedPreviews(app, relevantLiked, check)
                else -> BrinkCatalogStore.browsePreviews(app, "local-files", check)
            }
            // Liked also matches the stored description preview (iPhone), which the catalog already caps in length.
            val candidates = if (query.isEmpty()) catalog else catalog.filter { check()
                it.matchesCollectionQuery(query) || (liked && it.description.contains(query, ignoreCase = true)) }
            val result = BrinkSmartPlaylistEngine.evaluate(candidates, rules, context, if (liked) maxOf(limit, 100) else limit) { check() }
            SavedCollectionPage(title, query, result.episodes, result.totalCount)
        }) } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        // Keep the last page until the catalog settles. With no page to keep, the list offers Retry instead of a
        // skeleton that never resolved.
        catch (_: Exception) { failed = true }
    }
    val ready = page?.takeIf { it.title == title && it.query == query && readable }
    val episodes = remember(ready, limit) { ready?.episodes.orEmpty().take(limit) }
    val shownIds = remember(episodes) { episodes.map { it.id } }
    val selection = rememberBrinkEpisodeSelection("saved:$title:$query")
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    val listState = rememberLazyListState()
    val likedHero = liked && episodes.isNotEmpty() && !selection.active && query.isEmpty()
    val headerActions = buildList {
        if (episodes.isNotEmpty()) add(BrinkIconAction(BrinkSymbols.Checklist,
            stringResource(R.string.brink_ui_select_2a7802), !state.bulkWorking) { selection.start() })
        if (title == "Files") add(BrinkIconAction(BrinkSymbols.Sort, brinkUiLabel(filesSort.label)) { sortMenu = true })
        // iPhone Archive: "Restore all" puts every archived episode back, after a confirmation.
        if (title == "Archive" && state.archived.isNotEmpty()) add(BrinkIconAction(BrinkSymbols.Unarchive,
            stringResource(R.string.brink_p15_lib_restore_all), !state.bulkWorking) { restoreAll = true })
    }
    val headerActionGroup: @Composable () -> Unit = {
        if (headerActions.isNotEmpty()) BrinkIconActionGroup(headerActions) {
            DropdownMenuPopup(sortMenu, { sortMenu = false }) {
                DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 1)) {
                    BrinkFilesSort.entries.forEachIndexed { index, option ->
                        SelectableDropdownMenuItem(selected = option == filesSort, text = { Text(brinkUiLabel(option.label)) },
                            shapes = MenuDefaults.itemShape(index, BrinkFilesSort.entries.size),
                            selectedLeadingIcon = { Icon(BrinkSymbols.Check, null, Modifier.size(MenuDefaults.LeadingIconSize)) },
                            onClick = { sortMenu = false; model.updateLibrarySettings { it.copy(filesSort = option) } })
                    }
                }
            }
        }
    }
    // Pushed collections keep Back and their actions in a flexible top bar; Liked scrolls its own bar with the hero.
    val pushedBar = onBack != null && !liked && !selection.active
    BrinkPushedPage(brinkUiLabel(title), onBack, Modifier.imePadding(), showBar = pushedBar,
        actions = headerActionGroup.takeIf { headerActions.isNotEmpty() }) { listModifier ->
    val pagePadding = brinkPageContentPadding(additionalBottom = selection.toolbarInset())
    Box(listModifier.fillMaxSize()) {
        // Liked scrolls as one page under floating Back and Select, with a progressive blur behind them.
        // The hero carries the title, so the bar leaves it out until searching hides the hero.
        val floatingBar = liked && !selection.active
        BrinkFloatingTopBarPage(rememberBrinkScrollEdge(listState), Modifier.fillMaxSize(), bar = {
            if (floatingBar) BrinkCollectionTopBar(if (likedHero) "" else brinkUiLabel(title), onBack) {
                if (episodes.isNotEmpty()) ActionIcon(BrinkSymbols.Checklist, stringResource(R.string.brink_ui_select_2a7802),
                    enabled = !state.bulkWorking) { selection.start() }
            }
        }) { scroll, barHeight ->
        LazyColumn(Modifier.fillMaxSize().then(if (floatingBar) scroll else Modifier), state = listState, contentPadding =
            if (floatingBar) PaddingValues(top = barHeight,
                bottom = pagePadding.calculateBottomPadding()) else pagePadding) {
            if (onBack == null && !selection.active && !liked) item(key = "collection-header") {
                BrinkPageHeader(brinkUiLabel(title),
                    Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space100)) { headerActionGroup() }
            }
            if (!selection.active) item(key = "collection-search") {
                Box(Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space200)) {
                    BrinkPageSearchField(search, stringResource(if (liked) R.string.brink_search_liked else R.string.brink_search_collection)) { search = it.take(120) }
                }
            }
            if (likedHero) item(key = "liked-hero") {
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
                    upNext = BrinkCollectionUpNext({ model.bulkEpisodes(queueIds, BrinkBulkAction.PlayNext) },
                        { model.bulkEpisodes(queueIds, BrinkBulkAction.PlayLast) },
                        queueIds.filter { it in state.queueSet }.takeIf { it.isNotEmpty() }?.let { queued ->
                            { model.bulkEpisodes(queued, BrinkBulkAction.RemoveFromQueue) }
                        }),
                    backdrop = BrinkLibraryCollection.Liked.shape,
                    // The blush of the Liked card in Library, behind the covers and on the badge and Up Next button.
                    accent = brinkPastelPair(BrinkLibraryCollection.Liked.accent),
                )
            }
            if (title == "Files" && query.isEmpty()) item {
                PrimaryAction(stringResource(R.string.brink_ui_import_audio_77fd62), BrinkSymbols.AudioFile,
                    Modifier.padding(horizontal = BrinkSpacing.space200).padding(bottom = BrinkSpacing.space100)) { show("__import_audio__") }
            }
            if (ready == null && failed) item(key = "collection-error") {
                EmptyCollection(stringResource(R.string.brink_empty_show_load_failed), "", icon = BrinkSymbols.CloudOff,
                    style = BrinkEmptyStyle.Offline, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_retry_942087), BrinkSymbols.Refresh) { retry++ }
                }
            }
            else if (ready == null) item {
                BrinkRowSkeletons(episode = true)
            }
            else if (episodes.isEmpty()) item {
                if (query.isNotEmpty()) EmptyCollection(stringResource(R.string.brink_ui_no_results_a43619),
                    stringResource(R.string.brink_empty_search_support), icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { search = "" }
                } else {
                    val (emptyTitle, message, icon) = when (title) {
                        "Liked" -> Triple(R.string.brink_empty_liked, R.string.brink_empty_liked_support, BrinkLibraryCollection.Liked.icon)
                        "Archive" -> Triple(R.string.brink_empty_archived, R.string.brink_empty_archived_support, BrinkSymbols.Archive)
                        else -> Triple(R.string.brink_empty_files, R.string.brink_empty_files_support, BrinkSymbols.AudioFile)
                    }
                    EmptyCollection(stringResource(emptyTitle), stringResource(message), icon = icon, centerInList = true)
                }
            }
            items(episodes, key = { it.id }) { episode ->
                EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                    { model.like(episode.id) }, onPlaylist = { model.requestPlaylist(episode.id) }, model = model, selection = selection,
                    openDetails = if (liked) ({ openEpisode(episode.id) }) else null,
                    preferPlayback = liked, tapSurface = BrinkEpisodeTapSurface.Library,
                    extraMenu = if (title != "Files") null else { dismiss ->
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.brink_ui_episode_details_8476bd)) },
                            leadingIcon = { Icon(BrinkSymbols.Info, contentDescription = null) },
                            onClick = { dismiss(); openEpisode(episode.id) },
                        )
                    })
            }
            if ((ready?.total ?: 0) > episodes.size) item {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { limit = (limit + 50).coerceAtMost(1000) }, enabled = limit < 1000,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) {
                    Text(if (limit < 1000) stringResource(R.string.brink_label_load_more_of, episodes.size, ready?.total ?: 0)
                        else androidx.compose.ui.res.pluralStringResource(R.plurals.brink_ui2_showing_first_episodes, 1000, 1000))
                }
            }
        }
        }
        BrinkBulkSelectionBar(selection, state, model, shownIds,
            onDeleteFiles = if (title == "Files") ({ ids -> deletingFiles = ids }) else null)
    }
    }
    if (restoreAll) BrinkAlertDialog(onDismissRequest = { restoreAll = false },
        title = { Text(stringResource(R.string.brink_p15_lib_restore_all_title)) },
        text = { Text(stringResource(R.string.brink_p15_lib_restore_all_body)) },
        confirmButton = { TextButton(onClick = { restoreAll = false; model.unarchiveAll() }, enabled = !state.bulkWorking,
            shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_unarchive_all)) } },
        dismissButton = { TextButton(onClick = { restoreAll = false }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    deletingFiles?.let { ids ->
        BrinkAlertDialog(onDismissRequest = { deletingFiles = null },
            title = { Text(pluralStringResource(R.plurals.brink_p15_lib_delete_files_title, ids.size, ids.size)) },
            text = { Text(stringResource(R.string.brink_p15_lib_delete_files_body)) },
            confirmButton = { TextButton(onClick = {
                deletingFiles = null; model.deleteFiles(ids); selection.clear()
            }, shapes = ButtonDefaults.shapes()) { Text(pluralStringResource(R.plurals.brink_p15_lib_delete_files, ids.size, ids.size)) } },
            dismissButton = { TextButton(onClick = { deletingFiles = null }, shapes = ButtonDefaults.shapes()) {
                Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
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

/**
 * Smart playlist candidates. A Liked-only rule starts from the liked IDs (bounded batches) instead of every catalog
 * episode, as iPhone does since 12-11: faster on 4 GB phones and the results are the same.
 */
internal fun smartPlaylistCandidates(app: android.content.Context, rules: BrinkSmartRules, liked: Set<String>, check: () -> Unit): Sequence<Episode> =
    if (rules.likedOnly) batchedPreviews(app, liked, check) else BrinkCatalogStore.browsePreviews(app, checkCurrent = check)
