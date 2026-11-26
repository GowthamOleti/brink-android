@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import android.app.DownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
private fun CreatePlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val haptic = LocalBrinkHaptic.current
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_new_playlist_b5db70)) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text(stringResource(R.string.brink_ui_playlist_name_159728)) }, singleLine = true) },
        confirmButton = { TextButton(onClick = { haptic(true); onCreate(name) }, enabled = name.isNotBlank()) { Text(stringResource(R.string.brink_ui_create_475949)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
internal fun PlaylistPicker(state: BrinkState, model: BrinkViewModel, onClose: () -> Unit = { model.requestPlaylist(null) }) {
    var creating by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = brinkPageContentPadding(horizontal = BrinkSpacing.large),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
        item { BrinkPageHeader(stringResource(R.string.brink_ui_add_to_playlist_5d0200), onBack = onClose) }
        item { PrimaryAction(stringResource(R.string.brink_ui_new_playlist_b5db70), Icons.Default.Add) { creating = true } }
        items(state.playlists, key = { it.id }) { playlist ->
            Card(onClick = { haptic(true); model.addToPlaylist(playlist.id) }, modifier = Modifier.fillMaxWidth()) {
                ListItem(headlineContent = { Text(playlist.name) }, supportingContent = { Text("${playlist.episodeIds.size} episodes") },
                    leadingContent = { Icon(Icons.Default.QueueMusic, null) })
            }
        }
    }
    if (creating) CreatePlaylistDialog({ creating = false }) { model.createPlaylist(it); creating = false }
}

private data class SmartMembership(val inProgress: Set<String>, val downloaded: Set<String>)
private data class ManualPlaylistPage(val episodes: List<Episode>, val positions: Map<String, Int>)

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
private data class PlaylistPlaybackRequest(val ids: List<String>, val name: String, val matchingCount: Int)

@Composable
internal fun PlaylistsScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit,
    onBack: (() -> Unit)?, playFrom: ((Episode, BrinkAutoPlaySource) -> Unit)? = null) {
    var creating by rememberSaveable { mutableStateOf(false) }
    var editingSmart by rememberSaveable { mutableStateOf(false) }
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    var renaming by rememberSaveable { mutableStateOf(false) }
    var rename by rememberSaveable { mutableStateOf("") }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var visibleCount by rememberSaveable(selected) { mutableIntStateOf(BrinkSmartPlaylistEngine.PAGE_SIZE) }
    var pendingPlayback by remember { mutableStateOf<PlaylistPlaybackRequest?>(null) }
    var preparingPlayback by remember(selected) { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    val scope = rememberCoroutineScope()
    val replacesQueue by rememberUpdatedState(state.current != null || state.queue.isNotEmpty())
    val manual = selected?.takeIf { it.startsWith("manual:") }?.removePrefix("manual:")?.let { id -> state.playlists.firstOrNull { it.id == id } }
    val smart = selected?.takeIf { it.startsWith("smart:") }?.removePrefix("smart:")?.let { id -> state.smartPlaylists.firstOrNull { it.id == id } }
    val hasSelection = manual != null || smart != null
    BackHandler(selected != null) { selected = null }
    var addingEpisodes by rememberSaveable(selected) { mutableStateOf(false) }
    if (addingEpisodes && manual != null) BrinkAddEpisodesSheet(manual, state, model) { addingEpisodes = false }
    val selection = rememberBrinkEpisodeSelection("playlist:${selected.orEmpty()}")
    val membership by produceState<SmartMembership?>(null, state.resumes, state.downloads) {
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
    val smartRead by produceState<Pair<String, BrinkSmartPlaylistResult>?>(null, smart?.id, smart?.rules, state.catalogVersion, smartContext, visibleCount, membership == null) {
        val playlist = smart
        val rules = playlist?.rules
        if (playlist == null || rules == null || membership == null) { value = null; return@produceState }
        try {
            value = playlist.id to model.readCatalog { app, check ->
                BrinkSmartPlaylistEngine.evaluate(BrinkCatalogStore.browsePreviews(app, checkCurrent = check), rules,
                    smartContext, visibleCount, check)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the page while a catalog edit settles. */ }
    }
    val smartResult = smartRead?.takeIf { it.first == smart?.id }?.second
    val manualRead by produceState<Pair<String, ManualPlaylistPage>?>(null, manual?.id, manual?.episodeIds, state.catalogVersion, visibleCount) {
        val playlist = manual ?: run { value = null; return@produceState }
        try {
            val requested = playlist.episodeIds.take(visibleCount)
            value = playlist.id to ManualPlaylistPage(model.readEpisodePreviews(requested),
                requested.withIndex().associate { it.value to it.index })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A catalog change restarts the request. */ }
    }
    val manualPage = manualRead?.takeIf { it.first == manual?.id }?.second
    val rows = if (smart != null) smartResult?.episodes.orEmpty() else manualPage?.episodes.orEmpty()
    val loading = if (smart != null) smartResult == null else manual != null && manualPage == null
    val total = smartResult?.totalCount ?: manual?.episodeIds?.size ?: 0
    var previousRules by remember(selected) { mutableStateOf(smart?.rules) }
    LaunchedEffect(smart?.rules) {
        if (previousRules != smart?.rules) { selection.clear(); visibleCount = BrinkSmartPlaylistEngine.PAGE_SIZE }
        previousRules = smart?.rules
    }
    LaunchedEffect(smartResult, manual?.episodeIds) {
        if (smart != null && smartResult != null) selection.prune(smartResult!!.ids.toSet())
        else if (manual != null) selection.prune(manual.episodeIds.toSet())
    }
    LaunchedEffect(selected, state.playlists, state.smartPlaylists) {
        if (selected != null && !hasSelection) selected = null
    }
    fun requestPlayback(request: PlaylistPlaybackRequest) {
        if (request.ids.isEmpty()) return
        if (replacesQueue) pendingPlayback = request
        else model.playEpisodeBatch(request.ids)
    }
    val playlistsList = rememberLazyListState()
    val detailList = key(selected) { rememberLazyListState() }
    val pagePadding = brinkPageContentPadding()
    Column(Modifier.fillMaxSize()) {
        if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
            BrinkBulkSelectionBar(selection, state, model, rows.map { it.id })
        }
        LazyColumn(Modifier.weight(1f), state = if (hasSelection) detailList else playlistsList,
            contentPadding =
                if (selection.active) PaddingValues(bottom = pagePadding.calculateBottomPadding()) else pagePadding) {
        if (!hasSelection) {
            item(key = "playlists-header") {
                BrinkPageHeader(brinkUiLabel("Playlists"), Modifier.padding(horizontal = BrinkSpacing.large), onBack = onBack)
            }
            item {
                ButtonGroup(modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    clickableItem(onClick = { feedback(BrinkHaptic.Press); creating = true }, label = "New playlist", icon = { Icon(Icons.Default.Add, null) }, weight = 1f)
                    clickableItem(onClick = { feedback(BrinkHaptic.Press); editingSmart = true }, label = "Smart playlist", icon = { Icon(Icons.Default.AutoAwesome, null) }, weight = 1f)
                }
            }
            if (state.playlists.isEmpty() && state.smartPlaylists.isEmpty()) item {
                EmptyCollection(stringResource(R.string.brink_ui_a_collection_of_your_own_c7abc8), stringResource(R.string.brink_ui_make_a_playlist_by_hand_or_use_rules_to_keep_one_u_f69dc7), Icons.Default.QueueMusic)
            }
            if (state.smartPlaylists.isNotEmpty()) item { SectionHeading(stringResource(R.string.brink_ui_smart_playlists_0acc0e)) }
            items(state.smartPlaylists, key = { "smart:${it.id}" }) { playlist ->
                Card(onClick = { feedback(BrinkHaptic.Press); selected = "smart:${playlist.id}" },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium)) {
                    ListItem(headlineContent = { Text(playlist.name) }, supportingContent = { Text("${smartStatusLabel(playlist.rules.status)} · ${smartSortLabel(playlist.rules.sort)}") },
                        leadingContent = { Icon(Icons.Default.AutoAwesome, null) })
                }
            }
            if (state.playlists.isNotEmpty()) item { SectionHeading(stringResource(R.string.brink_ui_playlists_dcd0a4)) }
            items(state.playlists, key = { "manual:${it.id}" }) { playlist ->
                Card(onClick = { feedback(BrinkHaptic.Press); selected = "manual:${playlist.id}" },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium)) {
                    ListItem(headlineContent = { Text(playlist.name) }, supportingContent = { Text("${playlist.episodeIds.size} episodes") }, leadingContent = { Icon(Icons.Default.QueueMusic, null) })
                }
            }
        } else {
            val name = smart?.name ?: manual?.name.orEmpty()
            if (!selection.active) item(key = "playlist-header") {
                BrinkPageHeader(name, Modifier.padding(horizontal = BrinkSpacing.large), onBack = { selected = null }) {
                    BrinkIconActionGroup(listOfNotNull(
                        if (manual != null) BrinkIconAction(Icons.Default.PlaylistAdd, "Add episodes", !state.bulkWorking) {
                            feedback(BrinkHaptic.Press); addingEpisodes = true } else null,
                        BrinkIconAction(Icons.Default.Edit, if (smart != null) "Edit smart playlist rules" else "Rename playlist") {
                            feedback(BrinkHaptic.Press)
                            if (smart != null) editingSmart = true else { rename = name; renaming = true }
                        },
                        BrinkIconAction(Icons.Default.DeleteOutline, "Delete playlist") { feedback(BrinkHaptic.Press); deleting = true },
                    ))
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    Text(if (loading) "Finding episodes…" else "$total episodes",
                        Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
                    TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() }, enabled = !loading && rows.isNotEmpty() && !state.bulkWorking) { Text(stringResource(R.string.brink_ui_select_2a7802)) }
                }
            }
            if (!loading && rows.isNotEmpty() && !selection.active) item {
                PrimaryAction(if (total > 100) "Play first 100" else "Play playlist", Icons.Default.PlayArrow,
                    Modifier.padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium),
                    enabled = state.connected && !preparingPlayback && !state.bulkWorking) {
                    feedback(BrinkHaptic.Press)
                    if (manual != null) requestPlayback(PlaylistPlaybackRequest(manual.episodeIds.take(100), name, total))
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
                                    requestPlayback(PlaylistPlaybackRequest(result.ids, name, result.totalCount))
                            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: Exception) { model.message("The playlist changed. Try again.") }
                            finally { preparingPlayback = false }
                        }
                    }
                }
            }
            if (loading || preparingPlayback) item {
                Box(Modifier.fillMaxWidth().padding(BrinkSpacing.section), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            }
            if (!loading && rows.isEmpty()) item {
                EmptyCollection(if (smart != null) "No episodes match yet" else "Ready for a good listen",
                    if (smart != null) "Edit the rules or follow more shows. Matching episodes will appear automatically." else "Use an episode’s menu to add it to this playlist.")
            }
            items(rows, key = { it.id }) { episode ->
                EpisodeRow(episode, state, {
                    val source = manual?.let { BrinkAutoPlaySource.Playlist(it.id) } ?: smart?.let { BrinkAutoPlaySource.Smart(it.id) }
                    if (playFrom != null && source != null) playFrom(episode, source) else play(episode)
                }, { show(episode.showId) }, { model.enqueue(episode) },
                    { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
                if (manual != null && !selection.active) {
                    val index = manualPage?.positions?.get(episode.id) ?: -1
                    Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large).padding(bottom = BrinkSpacing.medium),
                        horizontalArrangement = Arrangement.End) {
                        BrinkIconActionGroup(listOf(
                            BrinkIconAction(Icons.Default.ArrowUpward, "Move earlier", index > 0) { model.movePlaylistEpisode(manual.id, episode.id, -1) },
                            BrinkIconAction(Icons.Default.ArrowDownward, "Move later", index >= 0 && index < manual.episodeIds.lastIndex) { model.movePlaylistEpisode(manual.id, episode.id, 1) },
                            BrinkIconAction(Icons.Default.RemoveCircleOutline, "Remove from playlist") { model.removeFromPlaylist(manual.id, episode.id) },
                        ))
                    }
                }
            }
            if (!loading && visibleCount < total && visibleCount < BrinkSmartPlaylistEngine.MAX_RESULTS) item {
                TextButton(onClick = { feedback(BrinkHaptic.Selection); visibleCount = (visibleCount + BrinkSmartPlaylistEngine.PAGE_SIZE).coerceAtMost(BrinkSmartPlaylistEngine.MAX_RESULTS) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium)) {
                    Text("Load more · ${rows.size} of $total shown")
                }
            }
            if (!loading && total > BrinkSmartPlaylistEngine.MAX_RESULTS && visibleCount >= BrinkSmartPlaylistEngine.MAX_RESULTS) item {
                Text("Showing the first ${BrinkSmartPlaylistEngine.MAX_RESULTS} of $total episodes${if (smart != null) ". Narrow the rules to find other matches." else "."}",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(BrinkSpacing.large))
            }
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
    if (deleting && hasSelection) BrinkAlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete ${smart?.name ?: manual?.name}?") },
        text = { Text(stringResource(R.string.brink_ui_your_episodes_downloads_bookmarks_and_listening_hi_ea9393)) },
        confirmButton = { TextButton(onClick = {
            feedback(BrinkHaptic.Confirm)
            if (smart != null) model.deleteSmartPlaylist(smart.id) else manual?.let { model.deletePlaylist(it.id) }
            selected = null; deleting = false
        }) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) } }, dismissButton = { TextButton(onClick = { deleting = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    pendingPlayback?.let { request ->
        BrinkAlertDialog(onDismissRequest = { pendingPlayback = null }, title = { Text(stringResource(R.string.brink_ui_replace_up_next_59007e)) },
            text = { Text("Start ${request.name} with ${request.ids.size} episodes${if (request.matchingCount > request.ids.size) " from its ${request.matchingCount} matches" else ""} and replace the current queue?") },
            confirmButton = { TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.playEpisodeBatch(request.ids); pendingPlayback = null }) { Text(stringResource(R.string.brink_ui_play_436e61)) } },
            dismissButton = { TextButton(onClick = { pendingPlayback = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

/** Pocket Casts "Add episodes" for manual playlists: search the loaded library and add several at once. */
@Composable
private fun BrinkAddEpisodesSheet(playlist: Playlist, state: BrinkState, model: BrinkViewModel, onDismiss: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var chosen by rememberSaveable { mutableStateOf(emptyList<String>()) }
    val existing = remember(playlist.episodeIds) { playlist.episodeIds.toHashSet() }
    // Library-wide scan: debounce typing and run it off the main thread; keep the last matches meanwhile.
    val matches by produceState(emptyList<Episode>(), state.catalogVersion, state.followed, query, existing) {
        if (value.isNotEmpty()) delay(200)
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
        catch (_: Exception) { /* Keep existing matches while the catalog settles. */ }
    }
    BrinkPlaybackModalSheet("Add to ${playlist.name}", onDismiss) { dismiss ->
        item { OutlinedTextField(query, { query = it.take(100) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(stringResource(R.string.brink_ui_search_your_podcasts_64e224)) },
            leadingIcon = { Icon(Icons.Default.Search, null) }) }
        item { FilledTonalButton(onClick = { model.bulkAddToPlaylist(chosen, playlist.id); dismiss() }, enabled = chosen.isNotEmpty() && !state.bulkWorking,
            shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.medium)) {
            Text(if (chosen.isEmpty()) "Choose episodes" else "Add ${chosen.size} episodes") } }
        if (matches.isEmpty()) item { Text(stringResource(R.string.brink_ui_no_episodes_match_0af2cf), style = MaterialTheme.typography.bodyMedium) }
        items(matches, key = { it.id }) { episode ->
            val picked = episode.id in chosen
            ListItem(onClick = { chosen = if (picked) chosen - episode.id else (chosen + episode.id).take(100) },
                content = { Text(episode.title, maxLines = 2) }, overlineContent = { Text(episode.showTitle, maxLines = 1) },
                leadingContent = { Checkbox(checked = picked, onCheckedChange = null) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
    }
}
