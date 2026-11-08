@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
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
    AlertDialog(onDismissRequest = onDismiss, title = { Text("New playlist") },
        text = { OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text("Playlist name") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { haptic(true); onCreate(name) }, enabled = name.isNotBlank()) { Text("Create") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } })
}

@Composable
internal fun PlaylistPicker(state: BrinkState, model: BrinkViewModel, onClose: () -> Unit = { model.requestPlaylist(null) }) {
    var creating by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(top = LocalBrinkPageTopInset.current + 16.dp, bottom = LocalBrinkPageBottomInset.current + 32.dp)) {
        item { FilledTonalIconButton(onClick = onClose, shapes = IconButtonDefaults.shapes(), modifier = Modifier.padding(start = 16.dp).size(48.dp)) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") } }
        item { SectionHeading("Add to playlist") }
        item { PrimaryAction("New playlist", Icons.Default.Add, Modifier.padding(horizontal = 24.dp)) { creating = true } }
        items(state.playlists, key = { it.id }) { playlist ->
            Card(onClick = { haptic(true); model.addToPlaylist(playlist.id) }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)) {
                ListItem(headlineContent = { Text(playlist.name) }, supportingContent = { Text("${playlist.episodeIds.size} episodes") },
                    leadingContent = { Icon(Icons.Default.QueueMusic, null) })
            }
        }
    }
    if (creating) CreatePlaylistDialog({ creating = false }) { model.createPlaylist(it); creating = false }
}

private data class SmartMembership(val inProgress: Set<String>, val downloaded: Set<String>)
private data class ManualPlaylistPage(val episodes: List<Episode>, val positions: Map<String, Int>)
private data class PlaylistPlaybackRequest(val ids: List<String>, val name: String, val matchingCount: Int)

@Composable
internal fun PlaylistsScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit, show: (String) -> Unit) {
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
    val smartResult by produceState<BrinkSmartPlaylistResult?>(null, smart?.id, smart?.rules, state.shows, smartContext, visibleCount, membership == null) {
        value = null
        val rules = smart?.rules
        if (rules != null && membership != null) value = withContext(Dispatchers.Default) {
            val coroutine = currentCoroutineContext()
            BrinkSmartPlaylistEngine.evaluate(state.shows.asSequence().flatMap { it.episodes.asSequence() }, rules, smartContext,
                visibleCount, { coroutine.ensureActive() })
        }
    }
    val manualPage by produceState<ManualPlaylistPage?>(null, manual?.id, manual?.episodeIds, state.shows, visibleCount) {
        value = null
        manual?.let { playlist -> value = withContext(Dispatchers.Default) {
            val requested = playlist.episodeIds.take(visibleCount)
            if (requested.isEmpty()) return@withContext ManualPlaylistPage(emptyList(), emptyMap())
            val members = requested.toHashSet()
            val coroutine = currentCoroutineContext()
            val found = LinkedHashMap<String, Episode>()
            var inspected = 0
            for (episode in state.shows.asSequence().flatMap { it.episodes.asSequence() }) {
                if (inspected++ % 64 == 0) coroutine.ensureActive()
                if (episode.id in members) found[episode.id] = episode
                if (found.size == members.size) break
            }
            ManualPlaylistPage(requested.mapNotNull(found::get), requested.withIndex().associate { it.value to it.index })
        } }
    }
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
    Column(Modifier.fillMaxSize()) {
        if (selection.active) Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) {
            BrinkBulkSelectionBar(selection, state, model, rows.map { it.id })
        }
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(
            top = if (selection.active) 0.dp else LocalBrinkPageTopInset.current, bottom = LocalBrinkPageBottomInset.current + 24.dp)) {
        if (!hasSelection) {
            item {
                ButtonGroup(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    clickableItem(onClick = { feedback(BrinkHaptic.Press); creating = true }, label = "New playlist", icon = { Icon(Icons.Default.Add, null) }, weight = 1f)
                    clickableItem(onClick = { feedback(BrinkHaptic.Press); editingSmart = true }, label = "Smart playlist", icon = { Icon(Icons.Default.AutoAwesome, null) }, weight = 1f)
                }
            }
            if (state.playlists.isEmpty() && state.smartPlaylists.isEmpty()) item {
                EmptyCollection("A collection of your own", "Make a playlist by hand, or use rules to keep one up to date.", Icons.Default.QueueMusic)
            }
            if (state.smartPlaylists.isNotEmpty()) item { SectionHeading("Smart playlists") }
            items(state.smartPlaylists, key = { "smart:${it.id}" }) { playlist ->
                Card(onClick = { feedback(BrinkHaptic.Press); selected = "smart:${playlist.id}" }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)) {
                    ListItem(headlineContent = { Text(playlist.name) }, supportingContent = { Text("${smartStatusLabel(playlist.rules.status)} · ${smartSortLabel(playlist.rules.sort)}") },
                        leadingContent = { Icon(Icons.Default.AutoAwesome, null) })
                }
            }
            if (state.playlists.isNotEmpty()) item { SectionHeading("Playlists") }
            items(state.playlists, key = { "manual:${it.id}" }) { playlist ->
                Card(onClick = { feedback(BrinkHaptic.Press); selected = "manual:${playlist.id}" }, modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 6.dp)) {
                    ListItem(headlineContent = { Text(playlist.name) }, supportingContent = { Text("${playlist.episodeIds.size} episodes") }, leadingContent = { Icon(Icons.Default.QueueMusic, null) })
                }
            }
        } else {
            val name = smart?.name ?: manual?.name.orEmpty()
            item {
                Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    ActionIcon(Icons.AutoMirrored.Filled.ArrowBack, "Back to playlists") { selected = null }
                    Text(name, Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    BrinkIconActionGroup(listOf(
                        BrinkIconAction(Icons.Default.Edit, if (smart != null) "Edit smart playlist rules" else "Rename playlist") {
                            feedback(BrinkHaptic.Press)
                            if (smart != null) editingSmart = true else { rename = name; renaming = true }
                        },
                        BrinkIconAction(Icons.Default.DeleteOutline, "Delete playlist") { feedback(BrinkHaptic.Press); deleting = true },
                    ))
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(if (loading) "Finding episodes…" else "$total episodes", style = MaterialTheme.typography.labelLarge)
                    TextButton(onClick = { feedback(BrinkHaptic.Selection); selection.start() }, enabled = !loading && rows.isNotEmpty() && !state.bulkWorking) { Text("Select") }
                }
            }
            if (!loading && rows.isNotEmpty() && !selection.active) item {
                PrimaryAction(if (total > 100) "Play first 100" else "Play playlist", Icons.Default.PlayArrow,
                    Modifier.padding(horizontal = 24.dp, vertical = 8.dp), enabled = state.connected && !preparingPlayback && !state.bulkWorking) {
                    feedback(BrinkHaptic.Press)
                    if (manual != null) requestPlayback(PlaylistPlaybackRequest(manual.episodeIds.take(100), name, total))
                    else if (smart != null) {
                        val target = selected
                        val epoch = BrinkStorage.restoreEpoch()
                        preparingPlayback = true
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.Default) {
                                    val coroutine = currentCoroutineContext()
                                    BrinkSmartPlaylistEngine.evaluate(state.shows.asSequence().flatMap { it.episodes.asSequence() }, smart.rules,
                                        smartContext, 100, { coroutine.ensureActive() })
                                }
                                if (target == selected && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring)
                                    requestPlayback(PlaylistPlaybackRequest(result.ids, name, result.totalCount))
                            } finally { preparingPlayback = false }
                        }
                    }
                }
            }
            if (loading || preparingPlayback) item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() } }
            if (!loading && rows.isEmpty()) item {
                EmptyCollection(if (smart != null) "No episodes match yet" else "Ready for a good listen",
                    if (smart != null) "Edit the rules or follow more shows. Matching episodes will appear automatically." else "Use an episode’s menu to add it to this playlist.")
            }
            items(rows, key = { it.id }) { episode ->
                EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) }, { model.enqueue(episode) },
                    { model.like(episode.id) }, { model.requestPlaylist(episode.id) }, model, selection = selection)
                if (manual != null && !selection.active) {
                    val index = manualPage?.positions?.get(episode.id) ?: -1
                    Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp), horizontalArrangement = Arrangement.End) {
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
                    modifier = Modifier.fillMaxWidth()) { Text("Load more · ${rows.size} of $total shown") }
            }
            if (!loading && total > BrinkSmartPlaylistEngine.MAX_RESULTS && visibleCount >= BrinkSmartPlaylistEngine.MAX_RESULTS) item {
                Text("Showing the first ${BrinkSmartPlaylistEngine.MAX_RESULTS} of $total episodes${if (smart != null) ". Narrow the rules to find other matches." else "."}",
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
            }
        }
        }
    }
    if (creating) CreatePlaylistDialog({ creating = false }) { model.createPlaylist(it); creating = false }
    if (editingSmart) BrinkSmartPlaylistEditor(smart, state.shows.filter { it.id in state.followed }, state.folders,
        onSave = { name, rules -> model.saveSmartPlaylist(smart?.id, name, rules) }, onDismiss = { editingSmart = false })
    if (renaming && manual != null) AlertDialog(onDismissRequest = { renaming = false }, title = { Text("Rename playlist") },
        text = { OutlinedTextField(value = rename, onValueChange = { rename = it.take(80) }, singleLine = true, label = { Text("Name") }) },
        confirmButton = { TextButton(enabled = rename.isNotBlank(), onClick = { feedback(BrinkHaptic.Confirm); model.renamePlaylist(manual.id, rename); renaming = false }) { Text("Save") } },
        dismissButton = { TextButton(onClick = { renaming = false }) { Text("Cancel") } })
    if (deleting && hasSelection) AlertDialog(onDismissRequest = { deleting = false }, title = { Text("Delete ${smart?.name ?: manual?.name}?") },
        text = { Text("Your episodes, downloads, bookmarks and listening history stay in the library.") },
        confirmButton = { TextButton(onClick = {
            feedback(BrinkHaptic.Confirm)
            if (smart != null) model.deleteSmartPlaylist(smart.id) else manual?.let { model.deletePlaylist(it.id) }
            selected = null; deleting = false
        }) { Text("Delete") } }, dismissButton = { TextButton(onClick = { deleting = false }) { Text("Cancel") } })
    pendingPlayback?.let { request ->
        AlertDialog(onDismissRequest = { pendingPlayback = null }, title = { Text("Replace Up Next?") },
            text = { Text("Start ${request.name} with ${request.ids.size} episodes${if (request.matchingCount > request.ids.size) " from its ${request.matchingCount} matches" else ""} and replace the current queue?") },
            confirmButton = { TextButton(onClick = { feedback(BrinkHaptic.Confirm); model.playEpisodeBatch(request.ids); pendingPlayback = null }) { Text("Play") } },
            dismissButton = { TextButton(onClick = { pendingPlayback = null }) { Text("Cancel") } })
    }
}
