@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import android.app.DownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

@Composable
private fun CreatePlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val haptic = LocalBrinkHaptic.current
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_new_playlist_b5db70)) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text(stringResource(R.string.brink_ui_playlist_name_159728)) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { haptic(true); onCreate(name) }, enabled = name.isNotBlank(), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_create_475949)) } },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
internal fun PlaylistPicker(state: BrinkState, model: BrinkViewModel, onClose: () -> Unit = { model.requestPlaylist(null) }) {
    var creating by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = brinkPageContentPadding()) {
        item {
            BrinkCollectionToolbar(stringResource(R.string.brink_ui_add_to_playlist_5d0200), onClose,
                Modifier.padding(horizontal = BrinkSpacing.space200))
        }
        item {
            PrimaryAction(stringResource(R.string.brink_ui_new_playlist_b5db70), BrinkSymbols.Add,
                Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) { creating = true }
        }
        items(state.playlists, key = { it.id }) { playlist ->
            val count = playlist.episodeIds.size
            PlaylistListRow(playlist.name, pluralStringResource(R.plurals.brink_queue_episodes, count, count),
                BrinkSymbols.QueueMusic) {
                haptic(true)
                model.addToPlaylist(playlist.id)
            }
        }
    }
    if (creating) CreatePlaylistDialog({ creating = false }) { model.createPlaylist(it); creating = false }
}

private data class SmartMembership(val inProgress: Set<String>, val downloaded: Set<String>)
private data class ManualPlaylistPage(val episodes: List<Episode>, val positions: Map<String, Int>, val total: Int)

/** Newest-first top K with the same order as a stable full sort, without sorting the whole library. */
internal object BrinkTopEpisodes {
    fun newest(episodes: Sequence<Episode>, limit: Int, checkActive: () -> Unit = {}): List<Episode> {
        if (limit <= 0) return emptyList()
        // Weakest kept candidate on top: oldest date, then latest encounter (ties keep encounter order).
        val heap = java.util.PriorityQueue<IndexedValue<Episode>>(limit + 1,
            compareBy<IndexedValue<Episode>> { it.value.publishedAt }.thenByDescending { it.index })
        episodes.forEachIndexed { index, episode ->
            if (index % 256 == 0) checkActive()
            heap.add(IndexedValue(index, episode))
            if (heap.size > limit) heap.poll()
        }
        return heap.sortedWith(compareByDescending<IndexedValue<Episode>> { it.value.publishedAt }.thenBy { it.index }).map { it.value }
    }
}
private data class PlaylistPlaybackRequest(val ids: List<String>, val name: String, val matchingCount: Int,
    val source: BrinkAutoPlaySource? = null)

@Composable
internal fun PlaylistsScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    onBack: (() -> Unit)?, openEpisode: (String) -> Unit, playFrom: ((Episode, BrinkAutoPlaySource) -> Unit)? = null,
    opening: Int = 0) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingSmart by rememberSaveable { mutableStateOf(false) }
    val plusPaywall = LocalBrinkPlusPaywall.current
    // Smart playlists are Brink+. Existing ones keep updating and playing; creating and editing rules need Brink+.
    val editSmart = { if (brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartPlaylists)) editingSmart = true }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    // A fresh open from Library or Profile ([opening]) shows the playlists, not the one left open on an
    // earlier visit; coming back from a show or episode page keeps it.
    var seenOpening by rememberSaveable { mutableIntStateOf(opening) }
    var detailMenu by remember(selected) { mutableStateOf(false) }
    var choosingFolderColor by rememberSaveable(selected) { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var rename by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    if (seenOpening != opening) {
        seenOpening = opening; selected = null; creating = false; editingSmart = false; renaming = false; deleting = false
    }
    var detailSearch by rememberSaveable(selected) { mutableStateOf("") }
    val detailQuery = detailSearch.trim()
    var visibleCount by rememberSaveable(selected, detailQuery) { mutableIntStateOf(BrinkSmartPlaylistEngine.PAGE_SIZE) }
    var pendingPlayback by remember { mutableStateOf<PlaylistPlaybackRequest?>(null) }
    var preparingPlayback by remember(selected) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val scope = rememberCoroutineScope()
    val replacesQueue by rememberUpdatedState(state.current != null || state.queue.isNotEmpty())
    val manual = selected?.takeIf { it.startsWith("manual:") }?.removePrefix("manual:")?.let { id -> state.playlists.firstOrNull { it.id == id } }
    val smart = selected?.takeIf { it.startsWith("smart:") }?.removePrefix("smart:")?.let { id -> state.smartPlaylists.firstOrNull { it.id == id } }
    val hasSelection = manual != null || smart != null
    val writable = state.loaded && !state.bulkWorking && !state.restoring && !state.loadFailed
    var addingEpisodes by rememberSaveable(selected) { mutableStateOf(false) }
    if (addingEpisodes && manual != null) BrinkAddEpisodesSheet(manual, state, model) { addingEpisodes = false }
    val selection = rememberBrinkEpisodeSelection("playlist:${selected.orEmpty()}")
    BackHandler(hasSelection && !selection.active) { selected = null }
    val needsMembership = smart != null
    val membership by produceState<SmartMembership?>(null, needsMembership, state.resumes, state.downloads) {
        if (!needsMembership) {
            value = null
            return@produceState
        }
        value = withContext(Dispatchers.Default) {
            SmartMembership(state.resumes.asSequence().filter { it.value.positionMs > 0 }.map { it.key }.toSet(),
                state.downloads.asSequence().filter { it.value.status == DownloadManager.STATUS_SUCCESSFUL }.map { it.key }.toSet())
        }
    }
    var minute by remember { mutableLongStateOf(System.currentTimeMillis() / 60_000) }
    LaunchedEffect(smart?.rules?.releasedWithinDays) {
        if (smart?.rules?.releasedWithinDays != null) while (true) {
            minute = System.currentTimeMillis() / 60_000
            delay(60_000)
        }
    }
    val relativeMinute = if (smart?.rules?.releasedWithinDays != null) minute else 0L
    val smartContext = remember(state.followed, state.folders, state.completed, state.liked, state.archived, membership, relativeMinute) {
        BrinkSmartPlaylistContext(state.followed, state.folders, state.completed, membership?.inProgress.orEmpty(),
            membership?.downloaded.orEmpty(), state.liked, System.currentTimeMillis(), state.archived)
    }
    // Both results keep their current rows while re-evaluating (likes, completions, Load more):
    // resetting to null would flash the spinner and rebuild every row. Another playlist starts empty.
    // The last result per kind seeds the next visit (tagged with its playlist, so another playlist still starts empty).
    val smartMemory = BrinkPageMemory.key("playlist:smart")
    val manualMemory = BrinkPageMemory.key("playlist:manual")
    val smartRead by produceState<Pair<Pair<String, String>, BrinkSmartPlaylistResult>?>(BrinkPageMemory.get(smartMemory), smart?.id, smart?.rules, state.catalogVersion, smartContext, visibleCount, membership == null, detailQuery) {
        val playlist = smart
        val rules = playlist?.rules
        if (playlist == null || rules == null) { value = null; return@produceState }
        // Membership is still being worked out: keep the rows shown, which cleared on every visit.
        if (membership == null) return@produceState
        if (detailQuery.isNotEmpty()) delay(200)
        try {
            value = BrinkPageMemory.remember(smartMemory, (playlist.id to detailQuery) to model.readCatalog { app, check ->
                val previews = BrinkCatalogStore.browsePreviews(app, checkCurrent = check)
                val candidates = if (detailQuery.isEmpty()) previews else previews.filter { check(); it.matchesCollectionQuery(detailQuery) }
                BrinkSmartPlaylistEngine.evaluate(candidates, rules, smartContext, maxOf(visibleCount, 100), check)
            })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the page while a catalog edit settles. */ }
    }
    val smartResult = smartRead?.takeIf { it.first == (smart?.id to detailQuery) }?.second
    val manualRead by produceState<Pair<Pair<String, String>, ManualPlaylistPage>?>(BrinkPageMemory.get(manualMemory), manual?.id, manual?.episodeIds, state.catalogVersion, visibleCount, detailQuery) {
        val playlist = manual ?: run { value = null; return@produceState }
        if (detailQuery.isNotEmpty()) delay(200)
        try {
            val page = if (detailQuery.isEmpty()) {
                val requested = playlist.episodeIds.take(visibleCount)
                ManualPlaylistPage(model.readEpisodePreviews(requested),
                    requested.withIndex().associate { it.value to it.index }, playlist.episodeIds.size)
            } else model.readCatalog { app, check ->
                var matches = 0
                val previews = buildList {
                    batchedPreviews(app, playlist.episodeIds, check).forEach { episode ->
                        if (episode.matchesCollectionQuery(detailQuery)) {
                            if (matches < visibleCount) add(episode)
                            matches++
                        }
                    }
                }
                ManualPlaylistPage(previews, emptyMap(), matches)
            }
            value = BrinkPageMemory.remember(manualMemory, (playlist.id to detailQuery) to page)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A catalog change restarts the request. */ }
    }
    val manualPage = manualRead?.takeIf { it.first == (manual?.id to detailQuery) }?.second
    val rows = remember(smartResult, manualPage, visibleCount) { (smartResult?.episodes ?: manualPage?.episodes.orEmpty()).take(visibleCount) }
    val loading = if (smart != null) smartResult == null else manual != null && manualPage == null
    val total = smartResult?.totalCount ?: manualPage?.total ?: 0
    var previousRules by remember(selected) { mutableStateOf(smart?.rules) }
    LaunchedEffect(smart?.rules) {
        if (previousRules != smart?.rules) { selection.clear(); visibleCount = BrinkSmartPlaylistEngine.PAGE_SIZE }
        previousRules = smart?.rules
    }
    LaunchedEffect(smartResult, manual?.episodeIds) {
        if (smart != null && smartResult != null) selection.prune(smartResult.ids.toSet())
        else if (manual != null) selection.prune(manual.episodeIds.toSet())
    }
    LaunchedEffect(selected, state.playlists, state.smartPlaylists) {
        if (selected != null && !hasSelection) selected = null
    }
    fun requestPlayback(request: PlaylistPlaybackRequest) {
        if (request.ids.isEmpty()) return
        if (replacesQueue) pendingPlayback = request
        else model.playEpisodeBatch(request.ids, request.source)
    }
    val detailList = key(selected) { rememberLazyListState() }
    val pagePadding = brinkPageContentPadding()
    val collectionState = rememberSaveableStateHolder()
    if (!hasSelection) collectionState.SaveableStateProvider("playlist-grid") {
        BrinkPlaylistGrid(state, model, writable, onBack, onManual = { creating = true },
            onSmart = editSmart, onOpen = { selected = it })
    } else BrinkFloatingTopBarPage(rememberBrinkScrollEdge(detailList), Modifier.fillMaxSize().imePadding(), bar = {
        val name = smart?.name ?: manual?.name.orEmpty()
        if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
            BrinkBulkSelectionBar(selection, state, model, rows.map { it.id })
        } else BrinkCollectionTopBar(name, { selected = null }) {
            BrinkCollectionMenu(stringResource(R.string.brink_ui_more_actions_f8d46c), detailMenu, { detailMenu = it },
                enabled = writable) {
                if (manual != null) {
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.brink_playlist_add_episodes)) },
                        leadingIcon = { Icon(BrinkSymbols.PlaylistAdd, null) },
                        onClick = { detailMenu = false; addingEpisodes = true })
                    DropdownMenuItem(
                        text = { Text(stringResource(if (state.queue.size > 100) R.string.brink_playlist_add_first_queue else R.string.brink_playlist_add_current_queue)) },
                        leadingIcon = { Icon(BrinkSymbols.QueueMusic, null) },
                        enabled = state.queue.isNotEmpty(),
                        onClick = { detailMenu = false; model.bulkAddToPlaylist(state.queue, manual.id) })
                }
                DropdownMenuItem(
                    text = { Text(stringResource(if (smart != null) R.string.brink_playlist_edit_rules else R.string.brink_ui_rename_playlist_b89f2c)) },
                    leadingIcon = { Icon(BrinkSymbols.Edit, null) }, onClick = {
                        detailMenu = false
                        if (smart != null) editSmart() else { rename = name; renaming = true }
                    })
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.brink_ui_colour_3a9dfa)) },
                    leadingIcon = { Icon(BrinkSymbols.Palette, null) },
                    onClick = { detailMenu = false; choosingFolderColor = true },
                )
                if (!loading && rows.isNotEmpty()) DropdownMenuItem(
                    text = { Text(stringResource(R.string.brink_ui_select_2a7802)) },
                    leadingIcon = { Icon(BrinkSymbols.Checklist, null) }, onClick = {
                        detailMenu = false
                        feedback(BrinkHaptic.Selection)
                        selection.start()
                    })
                HorizontalDivider()
                DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) },
                    leadingIcon = { Icon(BrinkSymbols.DeleteOutline, null) },
                    onClick = { detailMenu = false; deleting = true })
            }
        }
    }) { scroll, barHeight ->
        val name = smart?.name ?: manual?.name.orEmpty()
        LazyColumn(Modifier.fillMaxSize().then(scroll), state = detailList,
            contentPadding = PaddingValues(top = barHeight, bottom = pagePadding.calculateBottomPadding())) {
            if (!selection.active) item(key = "playlist-detail-search") {
                BrinkPageSearchField(detailSearch, stringResource(R.string.brink_playlist_search_detail),
                    Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) { detailSearch = it.take(120) }
            }
            if (!loading && !selection.active && detailQuery.isEmpty()) item(key = "playlist-hero") {
                val queueIds = manual?.episodeIds?.take(100) ?: smartResult?.ids.orEmpty().take(100)
                val onPlay: (() -> Unit)? = if (rows.isEmpty()) null else ({
                    // Autoplay continues the playlist past the first 100, as a row tap does.
                    if (manual != null) requestPlayback(PlaylistPlaybackRequest(manual.episodeIds.take(100), name, total,
                        BrinkAutoPlaySource.Playlist(manual.id)))
                    else if (smart != null) {
                        val target = selected
                        val epoch = BrinkStorage.restoreEpoch()
                        preparingPlayback = true
                        scope.launch {
                            try {
                                val result = model.readCatalog { app, check ->
                                    BrinkSmartPlaylistEngine.evaluate(BrinkCatalogStore.browsePreviews(app, checkCurrent = check),
                                        smart.rules, smartContext, 100, check)
                                }
                                if (target == selected && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring)
                                    requestPlayback(PlaylistPlaybackRequest(result.ids, name, result.totalCount,
                                        BrinkAutoPlaySource.Smart(smart.id)))
                            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: Exception) { model.message(R.string.brink_msg_the_playlist_changed_try_again_b5bb2d) }
                            finally { preparingPlayback = false }
                        }
                    }
                })
                BrinkCollectionHero(
                    title = name,
                    category = stringResource(if (smart == null) R.string.brink_playlist_saved else R.string.brink_playlist_smart),
                    summary = pluralStringResource(R.plurals.brink_queue_episodes, total, total),
                    artwork = rows.take(8),
                    icon = if (smart == null) BrinkSymbols.QueueMusic else BrinkSymbols.AutoAwesome,
                    playLabel = stringResource(if (total > 100) R.string.brink_collection_play_first else R.string.brink_collection_play_all),
                    enabled = state.connected && !preparingPlayback && !state.bulkWorking,
                    onPlay = onPlay,
                    onPlayLater = if (queueIds.isEmpty()) null else ({ model.bulkEpisodes(queueIds, BrinkBulkAction.PlayLast) }),
                )
            }
            if (loading) item(key = "playlist-loading") { BrinkRowSkeletons(episode = true) }
            if (!loading && rows.isEmpty() && detailQuery.isNotEmpty()) item(key = "playlist-search-empty") {
                EmptyCollection(stringResource(R.string.brink_ui_no_episodes_match_0af2cf), "",
                    BrinkSymbols.Search, BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { detailSearch = "" }
                }
            }
            if (!loading && rows.isEmpty() && detailQuery.isEmpty()) item(key = "playlist-empty") {
                EmptyCollection(stringResource(if (smart != null) R.string.brink_empty_smart_playlist else R.string.brink_empty_playlist),
                    stringResource(if (smart != null) R.string.brink_empty_smart_playlist_support else R.string.brink_empty_playlist_support),
                    BrinkSymbols.QueueMusic, centerInList = true) {
                    if (writable) {
                        if (smart != null) BrinkEmptyAction(stringResource(R.string.brink_playlist_edit_rules), BrinkSymbols.Edit) {
                            editSmart()
                        } else BrinkEmptyAction(stringResource(R.string.brink_playlist_add_episodes), BrinkSymbols.PlaylistAdd) {
                            addingEpisodes = true
                        }
                    }
                }
            }
            items(rows, key = { it.id }) { episode ->
                EpisodeRow(episode, state, {
                    val source = manual?.let { BrinkAutoPlaySource.Playlist(it.id) } ?: smart?.let { BrinkAutoPlaySource.Smart(it.id) }
                    if (playFrom != null && source != null) playFrom(episode, source) else play(episode)
                }, { show(episode.showId) }, { model.enqueue(episode) },
                    { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection, preferPlayback = true,
                    openDetails = { openEpisode(episode.id) },
                    extraMenu = if (manual == null) null else { dismiss ->
                        val index = manualPage?.positions?.get(episode.id) ?: -1
                        if (detailQuery.isEmpty()) {
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_move_earlier_736612)) },
                                leadingIcon = { Icon(BrinkSymbols.ArrowUpward, null) }, enabled = index > 0,
                                onClick = { dismiss(); model.movePlaylistEpisode(manual.id, episode.id, -1) })
                            DropdownMenuItem(text = { Text(stringResource(R.string.brink_ui_move_later_d6e856)) },
                                leadingIcon = { Icon(BrinkSymbols.ArrowDownward, null) }, enabled = index in 0 until manual.episodeIds.lastIndex,
                                onClick = { dismiss(); model.movePlaylistEpisode(manual.id, episode.id, 1) })
                        }
                        DropdownMenuItem(text = { Text(stringResource(R.string.brink_label_remove_from, manual.name)) },
                            leadingIcon = { Icon(BrinkSymbols.RemoveCircleOutline, null) },
                            onClick = { dismiss(); model.removeFromPlaylist(manual.id, episode.id) })
                    })
            }
            if (!loading && visibleCount < total && visibleCount < BrinkSmartPlaylistEngine.MAX_RESULTS) item {
                TextButton(onClick = { feedback(BrinkHaptic.Selection); visibleCount = (visibleCount + BrinkSmartPlaylistEngine.PAGE_SIZE).coerceAtMost(BrinkSmartPlaylistEngine.MAX_RESULTS) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) {
                    Text(stringResource(R.string.brink_label_load_more_of_shown, rows.size, total))
                }
            }
            if (!loading && total > BrinkSmartPlaylistEngine.MAX_RESULTS && visibleCount >= BrinkSmartPlaylistEngine.MAX_RESULTS) item {
                Text(pluralStringResource(if (smart != null) R.plurals.brink_ui_showing_the_first_of_episodes_narrow_the_fbbf5f
                    else R.plurals.brink_ui_showing_the_first_of_episodes_4fa154, total, BrinkSmartPlaylistEngine.MAX_RESULTS, total),
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(BrinkSpacing.space200))
            }
        }
    }
    val playlistKey = selected
    if (choosingFolderColor && hasSelection && playlistKey != null) {
        val current = state.librarySettings.playlistFolderColors[playlistKey]
        var color by rememberSaveable(playlistKey) { mutableStateOf(current) }
        BrinkBottomSheet(stringResource(R.string.brink_ui_colour_3a9dfa), onDismiss = { choosingFolderColor = false }) { dismiss ->
            BrinkFolderColorPicker(color) { color = it }
            Spacer(Modifier.height(BrinkSpacing.space100))
            val cancel = stringResource(R.string.brink_ui_cancel_19766e)
            val save = stringResource(R.string.brink_ui_save_1509f5)
            ButtonGroup(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
                overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
            ) {
                clickableItem(label = cancel, weight = 1f, onClick = dismiss)
                clickableItem(label = save, weight = 1f, enabled = writable && color != current, onClick = {
                    feedback(BrinkHaptic.Confirm)
                    model.setPlaylistFolderColor(playlistKey, color)
                    dismiss()
                })
            }
        }
    }
    if (creating) CreatePlaylistDialog({ creating = false }) { model.createPlaylist(it); creating = false }
    if (editingSmart) BrinkSmartPlaylistEditor(smart, remember(state.shows, state.followed) { state.shows.filter { it.id in state.followed } }, state.folders,
        onSave = { name, rules -> model.saveSmartPlaylist(smart?.id, name, rules) }, onDismiss = { editingSmart = false })
    if (renaming && manual != null) BrinkAlertDialog(onDismissRequest = { renaming = false }, title = { Text(stringResource(R.string.brink_ui_rename_playlist_b89f2c)) },
        text = { OutlinedTextField(value = rename, onValueChange = { rename = it.take(80) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_name_dcd1d5)) }) },
        confirmButton = { TextButton(enabled = rename.isNotBlank(), onClick = { feedback(BrinkHaptic.Confirm); model.renamePlaylist(manual.id, rename); renaming = false }) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
        dismissButton = { TextButton(onClick = { renaming = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (deleting && hasSelection) BrinkAlertDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.brink_label_delete, smart?.name ?: manual?.name.orEmpty())) },
        text = { Text(stringResource(R.string.brink_ui_your_episodes_downloads_bookmarks_and_listening_hi_ea9393)) },
        confirmButton = { TextButton(onClick = {
            feedback(BrinkHaptic.Confirm)
            if (smart != null) model.deleteSmartPlaylist(smart.id) else manual?.let { model.deletePlaylist(it.id) }
            selected = null; deleting = false
        }) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) } }, dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    pendingPlayback?.let { request ->
        BrinkAlertDialog(onDismissRequest = { pendingPlayback = null }, title = { Text(stringResource(R.string.brink_ui_replace_up_next_59007e)) },
            text = {
                val count = pluralStringResource(R.plurals.brink_queue_episodes, request.ids.size, request.ids.size)
                Text(if (request.matchingCount > request.ids.size) pluralStringResource(R.plurals.brink_ui_start_with_from_its_matches_and_replace_c1adb3,
                    request.matchingCount, request.name, count, request.matchingCount)
                    else stringResource(R.string.brink_ui_start_with_and_replace_the_current_queue_2ba1e6, request.name, count))
            },
            confirmButton = { TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.playEpisodeBatch(request.ids, request.source); pendingPlayback = null }) { Text(stringResource(R.string.brink_ui_play_436e61)) } },
            dismissButton = { TextButton(onClick = { pendingPlayback = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

@Composable
private fun PlaylistListRow(title: String, subtitle: String, icon: ImageVector, onClick: () -> Unit) {
    ListItem(onClick = onClick, content = { Text(title, style = MaterialTheme.typography.titleMediumEmphasized) },
        supportingContent = { Text(subtitle) }, leadingContent = { Icon(icon, null) },
        trailingContent = { Icon(BrinkSymbols.KeyboardArrowRight, null) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent))
    HorizontalDivider(Modifier.padding(start = 56.dp, end = BrinkSpacing.space200),
        color = MaterialTheme.colorScheme.outlineVariant)
}

/** Pocket Casts "Add episodes" for manual playlists: search the loaded library and add several at once. */
@Composable
private fun BrinkAddEpisodesSheet(playlist: Playlist, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val existing = remember(playlist.episodeIds) { playlist.episodeIds.toHashSet() }
    // Library-wide scan: debounce typing and run it off the main thread; keep the last matches meanwhile.
    // Null until the first scan: starting from an empty list showed "No episodes match" before anything was read.
    val read by produceState<List<Episode>?>(null, state.catalogVersion, state.followed, query, existing) {
        if (value != null) delay(200)
        val term = query.trim()
        try {
            value = model.readCatalog { app, check ->
                val candidates = BrinkCatalogStore.browsePreviews(app, checkCurrent = check).filter {
                    (it.showId in state.followed || it.showId == "local-files") && it.id !in existing &&
                        (term.isEmpty() || it.title.contains(term, true) || it.showTitle.contains(term, true))
                }
                BrinkTopEpisodes.newest(candidates, 100, check)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep existing matches while the catalog settles. */ if (value == null) value = emptyList() }
    }
    val matches = read.orEmpty()
    val addLabel = stringResource(R.string.brink_playlist_add_episodes)
    BrinkPlaybackModalSheet(addLabel, onDismiss, centeredTitle = true, fullHeight = true, floatingActions = { dismiss ->
        Button(onClick = { model.bulkAddToPlaylist(chosen, playlist.id); dismiss() },
            enabled = chosen.isNotEmpty() && !state.bulkWorking && !state.restoring && !state.loadFailed,
            shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(if (chosen.isEmpty()) addLabel else stringResource(R.string.brink_collection_count_and_detail,
                addLabel, stringResource(R.string.brink_label_selected, chosen.size)))
        }
    }) {
        item {
            BrinkPageSearchField(query, stringResource(R.string.brink_search_collection),
                Modifier.padding(bottom = BrinkSpacing.space100)) { query = it.take(100) }
        }
        if (read == null) item {
            Box(Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space200).brinkLoadingSemantics(), contentAlignment = Alignment.Center) {
                BrinkInlineLoadingIndicator(size = 24.dp)
            }
        } else if (matches.isEmpty()) item {
            EmptyCollection(stringResource(R.string.brink_ui_no_episodes_match_0af2cf), "", BrinkSymbols.Search,
                BrinkEmptyStyle.Search, compact = true)
        }
        items(matches, key = { it.id }) { episode ->
            val picked = episode.id in chosen
            ListItem(onClick = { chosen = if (picked) chosen - episode.id else (chosen + episode.id).take(100) }, selected = picked,
                content = { Text(episode.title, maxLines = 2) }, overlineContent = { Text(episode.showTitle, maxLines = 1) },
                leadingContent = { Checkbox(checked = picked, onCheckedChange = null) })
        }
    }
}
