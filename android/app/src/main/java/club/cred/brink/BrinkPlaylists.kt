@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import kotlinx.coroutines.flow.distinctUntilChanged
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
private fun CreatePlaylistDialog(onDismiss: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    val haptic = LocalBrinkHaptic.current
    BrinkAlertDialog(onDismissRequest = onDismiss, title = { Text(stringResource(R.string.brink_ui_new_playlist_b5db70)) },
        text = { OutlinedTextField(value = name, onValueChange = { name = it.take(80) }, label = { Text(stringResource(R.string.brink_ui_playlist_name_159728)) }, singleLine = true, shape = brinkInputShape()) },
        confirmButton = { TextButton(onClick = { haptic(true); onCreate(name) }, enabled = name.isNotBlank(), shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_create_475949)) } },
        dismissButton = { TextButton(onClick = onDismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
internal fun PlaylistPicker(state: BrinkState, model: BrinkViewModel, onClose: () -> Unit = { model.requestPlaylist(null) }) {
    var creating by rememberSaveable { mutableStateOf(false) }
    val haptic = LocalBrinkHaptic.current
    val episodeId = state.playlistEpisodeId
    LazyColumn(Modifier.fillMaxSize(), contentPadding = brinkPageContentPadding()) {
        item {
            BrinkCollectionToolbar(stringResource(R.string.brink_p12_manage_playlists), onClose,
                Modifier.padding(horizontal = BrinkSpacing.space200))
        }
        item {
            Text(stringResource(R.string.brink_p12_manage_playlists_hint), Modifier.padding(horizontal = BrinkSpacing.space200,
                vertical = BrinkSpacing.space50), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item {
            PrimaryAction(stringResource(R.string.brink_ui_new_playlist_b5db70), BrinkSymbols.Add,
                Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) { creating = true }
        }
        items(state.playlists, key = { it.id }) { playlist ->
            val count = playlist.episodeIds.size
            val member = episodeId != null && episodeId in playlist.episodeIds
            ListItem(onClick = { haptic(true); model.togglePlaylistMembership(playlist.id) },
                modifier = Modifier.semantics { selected = member },
                content = { Text(playlist.name, style = MaterialTheme.typography.titleMediumEmphasized) },
                supportingContent = { Text(pluralStringResource(R.plurals.brink_queue_episodes, count, count)) },
                leadingContent = { Icon(BrinkSymbols.Playlists, null) },
                trailingContent = { if (member) Icon(BrinkSymbols.CheckCircle, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent))
            HorizontalDivider(Modifier.padding(start = 56.dp, end = BrinkSpacing.space200),
                color = MaterialTheme.colorScheme.outlineVariant)
        }
    }
    if (creating) CreatePlaylistDialog({ creating = false }) { model.createPlaylist(it); creating = false }
}

private data class SmartMembership(val inProgress: Set<String>, val downloaded: Set<String>)
private data class ManualPlaylistPage(val episodes: List<Episode>, val positions: Map<String, Int>, val total: Int)
private data class PlaylistPageKey(val playlist: String, val query: String, val view: BrinkPlaylistView, val show: String?)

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
    opening: Int = 0, onProfile: (() -> Unit)? = null) {
    var creating by rememberSaveable { mutableStateOf<PlaylistKind?>(null) }
    var editingSmart by rememberSaveable { mutableStateOf(false) }
    val plusPaywall = LocalBrinkPlusPaywall.current
    val smartAllowed = rememberBrinkPlusUnlocked()
    val editSmart: () -> Unit = { if (brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartPlaylists)) editingSmart = true }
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
        seenOpening = opening; selected = null; creating = null; editingSmart = false; renaming = false; deleting = false
    }
    var detailSearch by rememberSaveable(selected) { mutableStateOf("") }
    val detailQuery = detailSearch.trim()
    // iPhone Sort By and Filter by Show: view-only; the saved order and the rules never change.
    val playlistLayout by model.playlistLayout.collectAsStateWithLifecycle()
    val view = selected?.let(playlistLayout::view) ?: BrinkPlaylistView()
    fun updateView(change: (BrinkPlaylistView) -> BrinkPlaylistView) {
        val key = selected ?: return
        model.savePlaylistLayout(playlistLayout.withView(key, change(playlistLayout.view(key))))
    }
    var showFilter by rememberSaveable(selected) { mutableStateOf<String?>(null) }
    var showFilterTitle by rememberSaveable(selected) { mutableStateOf("") }
    var sortSheet by rememberSaveable(selected) { mutableStateOf(false) }
    var showPicker by rememberSaveable(selected) { mutableStateOf(false) }
    var archiveRequest by rememberSaveable(selected) { mutableStateOf<Boolean?>(null) }
    var removeRequest by rememberSaveable(selected) { mutableStateOf<List<String>?>(null) }
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val collator = remember(locale) { java.text.Collator.getInstance(locale) }
    val reordered = view.sort != BrinkPlaylistViewSort.Playlist || showFilter != null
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
    // iPhone hides a manual playlist's archived episodes unless Show Archived is on for it.
    val hideArchived = manual != null && !view.showArchived
    // iPhone Hide Played and Archived: finished episodes leave a manual playlist's list too; they stay saved in it.
    val hidePlayed = hideArchived && state.playbackSettings.hidePlayedArchived
    val manualIds = remember(manual?.episodeIds, hideArchived, hidePlayed, state.archived, if (hidePlayed) state.completed else null) {
        manual?.episodeIds?.let { ids -> if (hideArchived) ids.filterNot { it in state.archived || (hidePlayed && it in state.completed) } else ids }.orEmpty()
    }
    val archivedInManual = remember(manual?.episodeIds, state.archived) {
        manual?.episodeIds?.filter { it in state.archived }.orEmpty()
    }
    if (smartAllowed && !hasSelection && !state.librarySettings.playlistStartersInitialized) {
        val recovery by BrinkGoogleSync.signInRecovery.collectAsStateWithLifecycle()
        val sync by BrinkGoogleSync.status.collectAsStateWithLifecycle()
        val newReleases = stringResource(R.string.brink_collection_new_releases)
        val underAnHour = stringResource(R.string.brink_playlist_under_an_hour)
        LaunchedEffect(writable, state.followed, state.catalogVersion, state.playlists.isEmpty(), state.smartPlaylists.isEmpty(),
            state.pendingRestore, state.iphoneBackupPreparing, recovery, sync, newReleases, underAnHour) {
            if (writable) model.seedPlaylistStarters(newReleases, underAnHour)
        }
    }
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
    LaunchedEffect(smartAllowed, smart?.rules?.releasedWithinDays) {
        if (smartAllowed && smart?.rules?.releasedWithinDays != null) while (true) {
            minute = System.currentTimeMillis() / 60_000
            delay(60_000)
        }
    }
    val relativeMinute = if (smart?.rules?.releasedWithinDays != null) minute else 0L
    val genresForShow = remember(state.shows) { BrinkPlaylistGenres.fromShows(state.shows) }
    val smartContext = remember(state.followed, state.folders, state.completed, state.liked, state.archived, membership, relativeMinute, genresForShow) {
        BrinkSmartPlaylistContext(state.followed, state.folders, state.completed, membership?.inProgress.orEmpty(),
            membership?.downloaded.orEmpty(), state.liked, System.currentTimeMillis(), state.archived, genresForShow)
    }
    // Both results keep their current rows while re-evaluating (likes, completions, Load more):
    // resetting to null would flash the spinner and rebuild every row. Another playlist starts empty.
    // The last result per kind seeds the next visit (tagged with its playlist, so another playlist still starts empty).
    val smartMemory = BrinkPageMemory.key("playlist:smart")
    val manualMemory = BrinkPageMemory.key("playlist:manual")
    val smartRead by produceState<Pair<PlaylistPageKey, BrinkSmartPlaylistResult>?>(BrinkPageMemory.get(smartMemory), smart?.id, smart?.rules, state.catalogVersion, smartContext, visibleCount, membership == null, detailQuery, view, showFilter, smartAllowed) {
        val playlist = smart
        val rules = playlist?.rules
        if (playlist == null || rules == null) { value = null; return@produceState }
        // Membership is still being worked out: keep the rows shown, which cleared on every visit.
        if (membership == null) return@produceState
        if (detailQuery.isNotEmpty()) delay(200)
        try {
            value = BrinkPageMemory.remember(smartMemory, PlaylistPageKey(playlist.id, detailQuery, view, showFilter) to model.readCatalog { app, check ->
                val membershipStore = BrinkSmartPlaylistMembershipStore(app)
                val epoch = BrinkStorage.restoreEpoch()
                val entitled = BrinkPlusAccess.unlocked.value
                val saved = if (entitled) null else membershipStore.read(playlist.id)
                val previews = smartPlaylistCandidates(app, rules, smartContext.liked, check)
                val pageSize = maxOf(visibleCount, 100)
                val ranked = if (saved == null) {
                    val result = BrinkSmartPlaylistEngine.evaluate(previews, rules, smartContext,
                        rules.resultLimit ?: BrinkSmartPlaylistEngine.MAX_RESULTS, check)
                    check()
                    val ids = membershipStore.record(playlist, result.ids, epoch, legacyRead = !entitled)
                    if (ids == result.ids && entitled && BrinkPlusAccess.unlocked.value) result
                    else BrinkSmartPlaylistResult(batchedPreviews(app, ids, check).toList(), ids.size)
                } else BrinkSmartPlaylistResult(batchedPreviews(app, saved, check).toList(), saved.size)
                // Caps that depend on the other matches (limit, length, show limits) and any view order rank the
                // playlist first, then search, filter and sort what it holds, so membership never changes.
                val capped = rules.resultLimit != null || rules.playlistMinutes != null || rules.showLimits.isNotEmpty()
                if (!entitled || !BrinkPlusAccess.unlocked.value || reordered || detailQuery.isNotEmpty() && capped) {
                    val matched = ranked.episodes.filter { (detailQuery.isEmpty() || it.matchesCollectionQuery(detailQuery)) &&
                        (showFilter == null || it.showId == showFilter) }
                    val ordered = BrinkPlaylistViewOrder.sorted(matched, view.sort, collator)
                    BrinkSmartPlaylistResult(ordered.take(pageSize), ordered.size)
                } else {
                    if (detailQuery.isEmpty()) ranked.copy(episodes = ranked.episodes.take(pageSize))
                    else BrinkSmartPlaylistEngine.evaluate(
                        smartPlaylistCandidates(app, rules, smartContext.liked, check).filter { check(); it.matchesCollectionQuery(detailQuery) },
                        rules, smartContext, pageSize, check)
                }
            })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* Keep the page while a catalog edit settles. */ }
    }
    // Keep the last ordered rows while this playlist's filter changes. A different playlist
    // or search query must never borrow them, even during the search debounce.
    val smartPage = smartRead?.takeIf { it.first.playlist == smart?.id && it.first.query == detailQuery }
    val smartResult = smartPage?.second
    val manualRead by produceState<Pair<PlaylistPageKey, ManualPlaylistPage>?>(BrinkPageMemory.get(manualMemory), manual?.id, manualIds, state.catalogVersion, visibleCount, detailQuery, view, showFilter) {
        val playlist = manual ?: run { value = null; return@produceState }
        if (detailQuery.isNotEmpty()) delay(200)
        try {
            val ids = manualIds
            val page = if (detailQuery.isEmpty() && !reordered) {
                val requested = ids.take(visibleCount)
                val wanted = requested.toHashSet()
                ManualPlaylistPage(model.readEpisodePreviews(requested),
                    playlist.episodeIds.withIndex().filter { it.value in wanted }.associate { it.value to it.index }, ids.size)
            } else model.readCatalog { app, check ->
                // A manual playlist holds at most 1000 episodes; the light previews are sorted for this view only.
                val matching = batchedPreviews(app, ids, check).filter { episode ->
                    (detailQuery.isEmpty() || episode.matchesCollectionQuery(detailQuery)) && (showFilter == null || episode.showId == showFilter)
                }.toList()
                val ordered = BrinkPlaylistViewOrder.sorted(matching, view.sort, collator)
                ManualPlaylistPage(ordered.take(visibleCount), emptyMap(), ordered.size)
            }
            value = BrinkPageMemory.remember(manualMemory, PlaylistPageKey(playlist.id, detailQuery, view, showFilter) to page)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { /* A catalog change restarts the request. */ }
    }
    val manualResult = manualRead?.takeIf { it.first.playlist == manual?.id && it.first.query == detailQuery }
    val manualPage = manualResult?.second
    val pageKey = smartPage?.first ?: manualResult?.first
    val changingView = pageKey != null && (pageKey.view != view || pageKey.show != showFilter)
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
    val pagePadding = brinkPageContentPadding(additionalBottom = selection.toolbarInset())
    val collectionState = rememberSaveableStateHolder()
    val arrival = Modifier.fillMaxSize().brinkPageArrival(selected, back = !hasSelection)
    if (!hasSelection) collectionState.SaveableStateProvider("playlist-grid") {
        Box(arrival) {
            BrinkPlaylistGrid(state, model, writable, onBack, onCreate = {
                if (it == PlaylistKind.Manual || brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartPlaylists)) creating = it
            }, onOpen = { selected = it }, onProfile = onProfile, onEdit = { key ->
                if (key.startsWith("smart:")) {
                    if (brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartPlaylists)) { selected = key; editingSmart = true }
                } else { selected = key; renaming = true }
            })
        }
    } else BrinkFloatingTopBarPage(rememberBrinkScrollEdge(detailList), arrival.imePadding(), bar = {
        val name = smart?.name ?: manual?.name.orEmpty()
        BrinkCollectionTopBar(name, { selected = null }) {
            BrinkCollectionMenu(stringResource(R.string.brink_ui_more_actions_f8d46c), detailMenu, { detailMenu = it },
                enabled = writable) {
                if (manual != null) {
                    BrinkMoreItem(
                        text = { Text(stringResource(R.string.brink_playlist_add_episodes)) },
                        leadingIcon = { Icon(BrinkSymbols.PlaylistAdd, null) },
                        onClick = { detailMenu = false; addingEpisodes = true })
                    BrinkMoreItem(
                        text = { Text(stringResource(if (state.queue.size > 100) R.string.brink_playlist_add_first_queue else R.string.brink_playlist_add_current_queue)) },
                        leadingIcon = { Icon(BrinkSymbols.UpNext, null) },
                        enabled = state.queue.isNotEmpty(),
                        onClick = { detailMenu = false; model.bulkAddToPlaylist(state.queue, manual.id) })
                }
                BrinkMoreItem(
                    text = { Text(stringResource(R.string.brink_p15_playlist_sort_by)) },
                    leadingIcon = { Icon(BrinkSymbols.Sort, null) },
                    onClick = { detailMenu = false; sortSheet = true })
                val filtered = showFilter
                if (filtered == null) BrinkMoreItem(
                    text = { Text(stringResource(R.string.brink_p15_filter_by_show)) },
                    leadingIcon = { Icon(BrinkSymbols.FilterList, null) }, enabled = total > 0,
                    onClick = { detailMenu = false; showPicker = true })
                else BrinkMoreItem(
                    text = { Text(stringResource(R.string.brink_p15_clear_filter, showFilterTitle)) },
                    leadingIcon = { Icon(BrinkSymbols.Close, null) },
                    onClick = { detailMenu = false; showFilter = null; feedback(BrinkHaptic.Selection) })
                if (manual != null) {
                    BrinkMoreItem(
                        text = { Text(stringResource(if (view.showArchived) R.string.brink_p15_hide_archived else R.string.brink_p15_show_archived)) },
                        leadingIcon = { Icon(if (view.showArchived) Icons.Default.VisibilityOff else Icons.Default.Visibility, null) },
                        onClick = { detailMenu = false; feedback(BrinkHaptic.Selection); updateView { it.copy(showArchived = !it.showArchived) } })
                    BrinkMoreItem(
                        text = { Text(stringResource(R.string.brink_p15_archive_all)) },
                        leadingIcon = { Icon(BrinkSymbols.Archive, null) },
                        enabled = manual.episodeIds.any { it !in state.archived && it != state.current?.id },
                        onClick = { detailMenu = false; archiveRequest = true })
                    BrinkMoreItem(
                        text = { Text(stringResource(R.string.brink_p15_unarchive_all)) },
                        leadingIcon = { Icon(BrinkSymbols.Unarchive, null) }, enabled = archivedInManual.isNotEmpty(),
                        onClick = { detailMenu = false; archiveRequest = false })
                }
                val downloadKey = selected
                if (downloadKey != null) {
                    val automatic = downloadKey in state.downloadAutomation.playlistIds
                    BrinkMoreItem(
                        text = { Text(stringResource(R.string.brink_p15_download_automatically)) },
                        leadingIcon = { Icon(BrinkSymbols.Download, null) },
                        trailingIcon = if (automatic) ({ Icon(BrinkSymbols.Check, null) }) else null,
                        onClick = {
                            detailMenu = false
                            if (automatic || brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartDownloads)) {
                                feedback(BrinkHaptic.Selection)
                                model.updateDownloadAutomation { it.copy(playlistIds = if (automatic) it.playlistIds - downloadKey else it.playlistIds + downloadKey,
                                    playlistLimits = if (automatic) it.playlistLimits - downloadKey else it.playlistLimits) }
                            }
                        })
                }
                HorizontalDivider()
                BrinkMoreItem(
                    text = { Text(stringResource(if (smart != null) R.string.brink_playlist_edit_rules else R.string.brink_ui_rename_playlist_b89f2c)) },
                    leadingIcon = { Icon(BrinkSymbols.Edit, null) }, onClick = {
                        detailMenu = false
                        if (smart != null) editSmart() else { rename = name; renaming = true }
                    })
                BrinkMoreItem(
                    text = { Text(stringResource(R.string.brink_ui_colour_3a9dfa)) },
                    leadingIcon = { Icon(BrinkSymbols.Palette, null) },
                    onClick = { detailMenu = false; choosingFolderColor = true },
                )
                if (!loading && rows.isNotEmpty()) BrinkMoreItem(
                    text = { Text(stringResource(R.string.brink_ui_select_2a7802)) },
                    leadingIcon = { Icon(BrinkSymbols.Checklist, null) }, onClick = {
                        detailMenu = false
                        feedback(BrinkHaptic.Selection)
                        selection.start()
                    })
                HorizontalDivider()
                BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) },
                    leadingIcon = { Icon(BrinkSymbols.DeleteOutline, null) },
                    onClick = { detailMenu = false; deleting = true })
            }
        }
    }) { scroll, barHeight ->
        val name = smart?.name ?: manual?.name.orEmpty()
        val pullState = rememberPullToRefreshState()
        val expressivePull = !rememberBrinkDeviceProfile().constrained
        LaunchedEffect(pullState) {
            snapshotFlow { pullState.distanceFraction >= 1f && !pullState.isAnimating }.distinctUntilChanged()
                .collect { armed -> if (armed) feedback(BrinkHaptic.Reorder) }
        }
        // iPhone pulls to refresh a smart playlist: its matches come from the shows' feeds.
        PullToRefreshBox(isRefreshing = smartAllowed && smart != null && state.refreshing,
            onRefresh = { if (brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartPlaylists)) model.refreshLibrary() },
            enabled = smartAllowed && smart != null && writable && state.connected && state.followed.isNotEmpty(), modifier = Modifier.fillMaxSize(),
            state = pullState, indicator = {
                Box(Modifier.align(Alignment.TopCenter).padding(top = barHeight)) {
                    if (expressivePull) PullToRefreshDefaults.LoadingIndicator(
                        state = pullState, isRefreshing = smart != null && state.refreshing, modifier = Modifier.align(Alignment.TopCenter))
                    else PullToRefreshDefaults.Indicator(
                        state = pullState, isRefreshing = smart != null && state.refreshing, modifier = Modifier.align(Alignment.TopCenter))
                }
            }) {
        LazyColumn(Modifier.fillMaxSize().then(scroll), state = detailList,
            contentPadding = PaddingValues(top = barHeight, bottom = pagePadding.calculateBottomPadding())) {
            if (!selection.active) item(key = "playlist-detail-search") {
                BrinkPageSearchField(detailSearch, stringResource(R.string.brink_playlist_search_detail),
                    Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) { detailSearch = it.take(120) }
            }
            if (!loading && rows.isNotEmpty() && !selection.active && detailQuery.isEmpty()) item(key = "playlist-hero") {
                val queueIds = if (manual != null) manualIds.take(100) else smartResult?.ids.orEmpty().take(100)
                val onPlay: () -> Unit = {
                    // Autoplay continues the playlist past the first 100, as a row tap does.
                    if (manual != null) requestPlayback(PlaylistPlaybackRequest(manualIds.take(100), name, total,
                        BrinkAutoPlaySource.Playlist(manual.id)))
                    else if (smart != null && !BrinkPlusAccess.unlocked.value) {
                        requestPlayback(PlaylistPlaybackRequest(queueIds, name, total, BrinkAutoPlaySource.Smart(smart.id)))
                    } else if (smart != null) {
                        val target = selected
                        val epoch = BrinkStorage.restoreEpoch()
                        preparingPlayback = true
                        scope.launch {
                            try {
                                val result = model.readCatalog { app, check ->
                                    BrinkSmartPlaylistEngine.evaluate(smartPlaylistCandidates(app, smart.rules, smartContext.liked, check),
                                        smart.rules, smartContext, 100, check)
                                }
                                if (target == selected && epoch == BrinkStorage.restoreEpoch() && !BrinkStorage.restoring &&
                                    BrinkPlusAccess.unlocked.value)
                                    requestPlayback(PlaylistPlaybackRequest(result.ids, name, result.totalCount,
                                        BrinkAutoPlaySource.Smart(smart.id)))
                            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                            catch (_: Exception) { model.message(R.string.brink_msg_the_playlist_changed_try_again_b5bb2d) }
                            finally { preparingPlayback = false }
                        }
                    }
                }
                BrinkCollectionHero(
                    title = name,
                    category = stringResource(if (smart == null) R.string.brink_playlist_saved else R.string.brink_playlist_smart),
                    summary = playlistSummary(total, rows.takeIf { rows.size >= total }?.sumOf { it.durationSeconds.coerceAtLeast(0) }),
                    artwork = rows.take(8),
                    accent = brinkPastelPair(if (smart == null) 0 else 1),
                    icon = if (smart == null) BrinkSymbols.Playlists else BrinkSymbols.AutoAwesome,
                    playLabel = stringResource(if (total > 100) R.string.brink_collection_play_first else R.string.brink_collection_play_all),
                    enabled = state.connected && !preparingPlayback && !state.bulkWorking && !changingView,
                    onPlay = onPlay,
                    onPlayLater = if (queueIds.isEmpty()) null else ({ model.bulkEpisodes(queueIds, BrinkBulkAction.PlayLast) }),
                    upNext = if (queueIds.isEmpty()) null else BrinkCollectionUpNext({ model.bulkEpisodes(queueIds, BrinkBulkAction.PlayNext) },
                        { model.bulkEpisodes(queueIds, BrinkBulkAction.PlayLast) },
                        queueIds.filter { it in state.queueSet }.takeIf { it.isNotEmpty() }?.let { queued ->
                            { model.bulkEpisodes(queued, BrinkBulkAction.RemoveFromQueue) }
                        }),
                    overline = smart?.rules?.let { rules -> playlistOverline(rules) },
                )
            }
            if (loading) item(key = "playlist-loading") { BrinkRowSkeletons(episode = true) }
            if (!loading && rows.isEmpty() && detailQuery.isNotEmpty()) item(key = "playlist-search-empty") {
                EmptyCollection(stringResource(R.string.brink_ui_no_episodes_match_0af2cf), "",
                    icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { detailSearch = "" }
                }
            }
            if (!loading && rows.isEmpty() && detailQuery.isEmpty() && showFilter == null && hideArchived && archivedInManual.isNotEmpty()) item(key = "playlist-caught-up") {
                EmptyCollection(stringResource(R.string.brink_p15_all_caught_up), stringResource(R.string.brink_p15_all_caught_up_body),
                    icon = BrinkSymbols.CheckCircle, centerInList = true) {
                    BrinkEmptyAction(stringResource(R.string.brink_p15_show_archived), Icons.Default.Visibility) { updateView { it.copy(showArchived = true) } }
                }
            } else if (!loading && rows.isEmpty() && detailQuery.isEmpty()) item(key = "playlist-empty") {
                EmptyCollection(stringResource(if (smart != null) R.string.brink_empty_smart_playlist else R.string.brink_empty_playlist),
                    stringResource(if (smart != null) R.string.brink_empty_smart_playlist_support else R.string.brink_empty_playlist_support),
                    icon = BrinkSymbols.Playlists, centerInList = true) {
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
                    { model.like(episode.id) }, onPlaylist = { model.requestPlaylist(episode.id) }, model = model, selection = selection, preferPlayback = true,
                    modifier = Modifier.brinkAnimateItem(this),
                    openDetails = { openEpisode(episode.id) }, tapSurface = BrinkEpisodeTapSurface.Library,
                    extraMenu = if (manual == null) null else { dismiss ->
                        val index = manualPage?.positions?.get(episode.id) ?: -1
                        if (!changingView && detailQuery.isEmpty() && !reordered) {
                            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_move_earlier_736612)) },
                                leadingIcon = { Icon(BrinkSymbols.ArrowUpward, null) }, enabled = index > 0,
                                onClick = { dismiss(); model.movePlaylistEpisode(manual.id, episode.id, -1) })
                            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_move_later_d6e856)) },
                                leadingIcon = { Icon(BrinkSymbols.ArrowDownward, null) }, enabled = index in 0 until manual.episodeIds.lastIndex,
                                onClick = { dismiss(); model.movePlaylistEpisode(manual.id, episode.id, 1) })
                        }
                        BrinkMoreItem(text = { Text(stringResource(R.string.brink_label_remove_from, manual.name)) },
                            leadingIcon = { Icon(BrinkSymbols.RemoveCircleOutline, null) },
                            onClick = { dismiss(); model.removeFromPlaylist(manual.id, episode.id) })
                    })
            }
            if (!loading && visibleCount < total && visibleCount < BrinkSmartPlaylistEngine.MAX_RESULTS) item {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { feedback(BrinkHaptic.Selection); visibleCount = (visibleCount + BrinkSmartPlaylistEngine.PAGE_SIZE).coerceAtMost(BrinkSmartPlaylistEngine.MAX_RESULTS) },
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
        val shownIds = remember(rows) { rows.map { it.id } }
        BrinkBulkSelectionBar(selection, state, model, shownIds,
            onRemoveFromPlaylist = if (manual == null) null else ({ ids -> removeRequest = ids }))
    }
    val playlistKey = selected
    if (choosingFolderColor && hasSelection && playlistKey != null) {
        val current = state.librarySettings.playlistFolderColors[playlistKey]
        var color by rememberSaveable(playlistKey) { mutableStateOf(current) }
        BrinkPlaybackModalSheet(smart?.name ?: manual?.name.orEmpty(), onDismiss = { choosingFolderColor = false },
            headerIcon = BrinkSymbols.Palette, floatingActions = { dismiss ->
                BrinkSheetPrimaryButton(stringResource(R.string.brink_ui_save_1509f5), writable && color != current) {
                    feedback(BrinkHaptic.Confirm)
                    model.setPlaylistFolderColor(playlistKey, color)
                    dismiss()
                }
            }) {
            item { BrinkFolderColorPicker(color) { color = it } }
        }
    }
    if (creating != null || editingSmart && smart != null) BrinkPlaylistComposer(smart.takeIf { editingSmart }, state, model,
        kind = creating ?: PlaylistKind.Smart,
        onSave = { original, name, rules, color ->
            if (rules == null) model.createComposedPlaylist(name, color)
            else brinkPlusAllows(plusPaywall, BrinkPlusFeature.SmartPlaylists) &&
                model.saveComposedSmartPlaylist(original, name, rules, color)
        }, onDismiss = { creating = null; editingSmart = false })
    if (renaming && manual != null) BrinkAlertDialog(onDismissRequest = { renaming = false }, title = { Text(stringResource(R.string.brink_ui_rename_playlist_b89f2c)) },
        text = { OutlinedTextField(value = rename, onValueChange = { rename = it.take(80) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_name_dcd1d5)) }, shape = brinkInputShape()) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = rename.isNotBlank(), onClick = { feedback(BrinkHaptic.Confirm); model.renamePlaylist(manual.id, rename); renaming = false }) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
        dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { renaming = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (deleting && hasSelection) BrinkAlertDialog(onDismissRequest = { deleting = false }, title = { Text(stringResource(R.string.brink_label_delete, smart?.name ?: manual?.name.orEmpty())) },
        text = { Text(stringResource(R.string.brink_ui_your_episodes_downloads_bookmarks_and_listening_hi_ea9393)) },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = {
            feedback(BrinkHaptic.Confirm)
            if (smart != null) model.deleteSmartPlaylist(smart.id) else manual?.let { model.deletePlaylist(it.id) }
            selected = null; deleting = false
        }) { Text(stringResource(R.string.brink_ui_delete_e2d0a5)) } }, dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { deleting = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    if (sortSheet && hasSelection) BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_playlist_sort_by),
        onDismiss = { sortSheet = false }, headerIcon = BrinkSymbols.Sort, itemSpacing = ListItemDefaults.SegmentedGap) { dismiss ->
        val options = BrinkPlaylistViewSort.entries
        itemsIndexed(options) { index, option ->
            BrinkSheetChoice(stringResource(playlistViewSortLabel(option, smart != null)), option == view.sort, index, options.size) {
                feedback(BrinkHaptic.Selection)
                updateView { it.copy(sort = option) }
                visibleCount = BrinkSmartPlaylistEngine.PAGE_SIZE
                dismiss()
            }
        }
    }
    if (showPicker && hasSelection) {
        val shows by produceState<List<Pair<String, String>>?>(null, manualIds, smart?.rules, state.catalogVersion, smartContext, smartAllowed) {
            value = try {
                model.readCatalog { app, check ->
                    val episodes = if (manual != null) batchedPreviews(app, manualIds, check).toList()
                        else if (!BrinkPlusAccess.unlocked.value && smart != null)
                            batchedPreviews(app, BrinkSmartPlaylistMembershipStore(app).read(smart.id).orEmpty(), check).toList()
                        else smart?.rules?.let { rules -> BrinkSmartPlaylistEngine.evaluate(smartPlaylistCandidates(app, rules, smartContext.liked, check),
                            rules, smartContext, rules.resultLimit ?: BrinkSmartPlaylistEngine.MAX_RESULTS, check).episodes }.orEmpty()
                    episodes.groupingBy { it.showId to it.showTitle }.eachCount().entries
                        .sortedWith { a, b -> collator.compare(a.key.second, b.key.second) }
                        .map { it.key.first to "${it.key.second}\u0000${it.value}" }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { emptyList() }
        }
        BrinkPlaybackModalSheet(stringResource(R.string.brink_p15_filter_by_show), onDismiss = { showPicker = false },
            headerIcon = BrinkSymbols.FilterList, itemSpacing = ListItemDefaults.SegmentedGap) { dismiss ->
            val listed = shows
            if (listed == null) item {
                Box(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), contentAlignment = Alignment.Center) {
                    BrinkInlineLoadingIndicator(size = 24.dp)
                }
            } else if (listed.isEmpty()) item {
                Text(stringResource(R.string.brink_library_no_matches), Modifier.padding(BrinkSpacing.space200))
            } else itemsIndexed(listed, key = { _, show -> show.first }) { index, (id, label) ->
                val title = label.substringBefore('\u0000')
                val count = label.substringAfter('\u0000').toIntOrNull() ?: 0
                BrinkSheetChoice(title, showFilter == id, index, listed.size,
                    detail = pluralStringResource(R.plurals.brink_queue_episodes, count, count)) {
                    feedback(BrinkHaptic.Selection)
                    showFilter = id
                    showFilterTitle = title
                    visibleCount = BrinkSmartPlaylistEngine.PAGE_SIZE
                    dismiss()
                }
            }
        }
    }
    archiveRequest?.let { archiving ->
        val ids = if (archiving) manual?.episodeIds?.filter { it !in state.archived && it != state.current?.id }.orEmpty() else archivedInManual
        val batch = ids.take(100)
        BrinkAlertDialog(onDismissRequest = { archiveRequest = null },
            title = { Text(pluralStringResource(if (archiving) R.plurals.brink_p15_archive_n_title else R.plurals.brink_p15_unarchive_n_title, batch.size, batch.size)) },
            text = { Text(listOfNotNull(stringResource(R.string.brink_p15_archive_n_body).takeIf { archiving },
                stringResource(R.string.brink_p15_bulk_first_100).takeIf { ids.size > batch.size }).joinToString(" ")) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = writable && batch.isNotEmpty(), onClick = {
                feedback(BrinkHaptic.Confirm); archiveRequest = null
                model.bulkEpisodes(batch, if (archiving) BrinkBulkAction.Archive else BrinkBulkAction.Unarchive)
            }) { Text(stringResource(if (archiving) R.string.brink_p15_archive_all else R.string.brink_p15_unarchive_all)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { archiveRequest = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    removeRequest?.let { ids ->
        BrinkAlertDialog(onDismissRequest = { removeRequest = null },
            title = { Text(pluralStringResource(R.plurals.brink_p15_remove_n_title, ids.size, ids.size)) },
            text = { Text(stringResource(R.string.brink_p15_remove_n_body)) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = writable && manual != null, onClick = {
                feedback(BrinkHaptic.Confirm); removeRequest = null
                manual?.let { model.removeFromPlaylist(it.id, ids) }; selection.clear()
            }) { Text(stringResource(R.string.brink_ui_remove_e96390)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { removeRequest = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    pendingPlayback?.let { request ->
        // iPhone 12-12: Play next and Play last add only the missing episodes and keep the queue; replacing is the
        // destructive choice, and Up Next history keeps the old queue.
        val missing = request.ids.filter { it !in state.queueSet && it != state.current?.id }
        BrinkAlertDialog(onDismissRequest = { pendingPlayback = null }, title = { Text(stringResource(R.string.brink_p12_playlist_play_title)) },
            text = {
                val count = pluralStringResource(R.plurals.brink_queue_episodes, request.ids.size, request.ids.size)
                val replaced = pluralStringResource(R.plurals.brink_queue_episodes, state.queue.size, state.queue.size)
                Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                    Text(if (request.matchingCount > request.ids.size) pluralStringResource(R.plurals.brink_ui_start_with_from_its_matches_and_replace_c1adb3,
                        request.matchingCount, request.name, count, request.matchingCount)
                        else stringResource(R.string.brink_ui_start_with_and_replace_the_current_queue_2ba1e6, request.name, count))
                    Text(stringResource(R.string.brink_p12_playlist_play_body, replaced), style = MaterialTheme.typography.bodyMedium)
                }
            },
            confirmButton = { Column(horizontalAlignment = Alignment.End) {
                TextButton(shapes = ButtonDefaults.shapes(), enabled = missing.isNotEmpty(), onClick = { feedback(BrinkHaptic.Confirm); model.bulkEpisodes(missing, BrinkBulkAction.PlayNext); pendingPlayback = null }) {
                    Text(stringResource(R.string.brink_ui_play_next_994ffa)) }
                TextButton(shapes = ButtonDefaults.shapes(), enabled = missing.isNotEmpty(), onClick = { feedback(BrinkHaptic.Confirm); model.bulkEpisodes(missing, BrinkBulkAction.PlayLast); pendingPlayback = null }) {
                    Text(stringResource(R.string.brink_ui_play_last_2b8d5b)) }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { feedback(BrinkHaptic.Confirm); model.playEpisodeBatch(request.ids, request.source); pendingPlayback = null }) {
                    Text(stringResource(R.string.brink_p12_replace_and_play)) }
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { pendingPlayback = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) }
            } })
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
    BrinkPlaybackModalSheet(addLabel, onDismiss, headerIcon = BrinkSymbols.PlaylistAdd, fullHeight = true,
        itemSpacing = ListItemDefaults.SegmentedGap, floatingActions = { dismiss ->
            val label = if (chosen.isEmpty()) addLabel else stringResource(R.string.brink_collection_count_and_detail,
                addLabel, stringResource(R.string.brink_label_selected, chosen.size))
            BrinkSheetPrimaryButton(label, chosen.isNotEmpty() && !state.bulkWorking && !state.restoring && !state.loadFailed) {
                model.bulkAddToPlaylist(chosen, playlist.id)
                dismiss()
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
            EmptyCollection(stringResource(R.string.brink_ui_no_episodes_match_0af2cf), "", icon = BrinkSymbols.Search,
                style = BrinkEmptyStyle.Search, compact = true)
        }
        itemsIndexed(matches, key = { _, episode -> episode.id }) { index, episode ->
            val picked = episode.id in chosen
            SegmentedListItem(shapes = ListItemDefaults.segmentedShapes(index, matches.size),
                checked = picked, onCheckedChange = { chosen = if (picked) chosen - episode.id else (chosen + episode.id).take(100) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                content = { Text(episode.title, maxLines = 2) }, overlineContent = { Text(episode.showTitle, maxLines = 1) },
                leadingContent = { Checkbox(checked = picked, onCheckedChange = null) })
        }
    }
}

private fun playlistViewSortLabel(sort: BrinkPlaylistViewSort, smart: Boolean): Int = when (sort) {
    BrinkPlaylistViewSort.Playlist -> if (smart) R.string.brink_p15_sort_playlist_order else R.string.brink_p15_sort_manual
    BrinkPlaylistViewSort.Newest -> R.string.brink_p15_sort_newest
    BrinkPlaylistViewSort.Oldest -> R.string.brink_p15_sort_oldest
    BrinkPlaylistViewSort.Shortest -> R.string.brink_p15_playlist_sort_shortest
    BrinkPlaylistViewSort.Longest -> R.string.brink_p15_playlist_sort_longest
    BrinkPlaylistViewSort.Title -> R.string.brink_p15_sort_episode_title
    BrinkPlaylistViewSort.Show -> R.string.brink_p15_sort_show_name
}

/** iPhone's "Up to 1h total" overline for a playlist with a time budget. */
@Composable
private fun playlistOverline(rules: BrinkSmartRules): String? =
    rules.playlistMinutes?.let { stringResource(R.string.brink_p15_playlist_length_total, brinkMinutesLabel(it)) }

/** "12 episodes · 3h 20m total" once every row is loaded; the count alone while the page is partial. */
@Composable
private fun playlistSummary(total: Int, seconds: Long?): String {
    val count = pluralStringResource(R.plurals.brink_queue_episodes, total, total)
    return if (seconds == null || seconds <= 0) count
    else "$count · " + stringResource(R.string.brink_p15_total, brinkDuration(seconds * 1000))
}
