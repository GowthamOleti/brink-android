@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import club.cred.brink.thirdparty.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

private data class DownloadSearchMatches(val query: String, val ids: Set<String>)

private data class DownloadEpisodeRead(val epoch: Long, val requested: Set<String>, val episodes: Map<String, Episode>, val failed: Boolean = false,
    val catalog: Long = -1)

@Composable
internal fun BrinkDownloadsScreen(state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit,
    show: (String) -> Unit, openEpisode: (String) -> Unit, onBack: (() -> Unit)?, openInbox: (() -> Unit)?, openDownloadSettings: (() -> Unit)?) {
    var management by rememberSaveable { mutableStateOf<BrinkDownloadManagementAction?>(null) }
    var menu by remember { mutableStateOf(false) }
    var managing by rememberSaveable { mutableStateOf(false) }
    var choosingFilter by rememberSaveable { mutableStateOf(false) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var focusSearch by remember { mutableStateOf(false) }
    var repair by rememberSaveable { mutableStateOf(false) }
    var choosingShows by rememberSaveable { mutableStateOf(false) }
    var cleaning by rememberSaveable { mutableStateOf(false) }
    // Free space for the "almost full" banner: one StatFs call per download-count change, off the main thread.
    val storageContext = LocalContext.current
    val freeBytes by produceState(-1L, state.downloads.size) {
        value = withContext(Dispatchers.IO) {
            runCatching {
                val root = storageContext.getExternalFilesDir(android.os.Environment.DIRECTORY_PODCASTS) ?: storageContext.filesDir
                android.os.StatFs(root.path).availableBytes
            }.getOrDefault(-1L)
        }
    }
    var filter by rememberSaveable { mutableStateOf(PocketDownloadFilter.All) }
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val presentations = remember(state.downloads) { state.downloads.mapValues { presentDownload(it.value) } }
    var search by rememberSaveable { mutableStateOf("") }
    val query = search.trim()
    val epoch = BrinkStorage.restoreEpoch()
    val readable = state.loaded && !state.restoring && !state.loadFailed
    val downloadIds = state.downloads.keys
    val matches by produceState<DownloadSearchMatches?>(null, query, downloadIds, epoch, readable, state.catalogVersion) {
        // Matches are tagged with their query, so the last ones stay up while a catalog revision (a background
        // feed refresh) re-checks them; clearing them first emptied the results mid-search.
        if (query.isEmpty() || !readable) { value = null; return@produceState }
        if (value?.query != query) delay(200)
        val matchingIds = withContext(Dispatchers.IO) {
            val task = currentCoroutineContext()
            downloadIds.filterTo(HashSet()) { id ->
                task.ensureActive()
                model.episodePreview(id)?.matchesCollectionQuery(query) == true
            }
        }
        value = DownloadSearchMatches(query, matchingIds)
    }
    val matchingIds = matches?.takeIf { it.query == query && readable }?.ids
    val entries = remember(state.downloads, presentations, filter, query, matchingIds) {
        state.downloads.values
            .filter { (query.isEmpty() || matchingIds?.contains(it.episodeId) == true) && filter.includes(presentations.getValue(it.episodeId)) }
            .sortedWith(compareBy<OfflineDownload> { if (presentations.getValue(it.episodeId).phase.cancellable) 0 else 1 }.thenByDescending { it.downloadId })
    }
    var visibleCount by rememberSaveable(filter, query) { mutableIntStateOf(50) }
    val page = remember(entries, visibleCount) { entries.take(visibleCount) }
    val pageIds = remember(page) { page.map { it.episodeId } }
    var metadataAttempt by remember { mutableIntStateOf(0) }
    // Running downloads sort first, so each finished download reorders the page. Key on membership, and
    // reuse rows already read for this catalogue revision instead of re-reading and replacing every row.
    val offlineQueue = remember(entries, presentations, filter, query) {
        if (query.isNotEmpty() || filter != PocketDownloadFilter.All) emptyList()
        else entries.asSequence().filter { presentations.getValue(it.episodeId).phase == PocketDownloadPhase.Downloaded }
            .map { it.episodeId }.take(100).toList()
    }
    val metadataIds = remember(pageIds, offlineQueue) { (pageIds + offlineQueue.take(8)).distinct() }
    val pageIdSet = remember(metadataIds) { metadataIds.toSet() }
    val pageMemory = BrinkPageMemory.key("downloads")
    val episodeRead by produceState<DownloadEpisodeRead?>(BrinkPageMemory.get(pageMemory), pageIdSet, epoch, readable, state.catalogVersion, metadataAttempt) {
        if (!readable) { value = null; return@produceState }
        val catalog = state.catalogVersion
        val prior = value?.takeIf { it.epoch == epoch && !it.failed }
        val reusable = prior?.takeIf { it.catalog == catalog }?.episodes.orEmpty()
        val previous = prior?.episodes.orEmpty()
        try {
            value = BrinkPageMemory.remember(pageMemory, withContext(Dispatchers.IO) {
                val task = currentCoroutineContext()
                val found = linkedMapOf<String, Episode>()
                for (chunk in metadataIds.chunked(32)) {
                    task.ensureActive()
                    BrinkStorage.transaction(context) {
                        for (id in chunk) {
                            reusable[id]?.let { found[id] = it; continue }
                            val preview = BrinkEpisodeDestinationLookup.load(id, checkCurrent = {
                                task.ensureActive(); check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch())
                            }, readPreview = { BrinkCatalogStore.preview(context, it) })
                            if (preview != null) found[id] = previous[id]?.takeIf { it == preview } ?: preview
                        }
                    }
                }
                DownloadEpisodeRead(epoch, pageIdSet, found, catalog = catalog)
            })
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) {
            value = DownloadEpisodeRead(epoch, pageIdSet, value?.takeIf { it.epoch == epoch }?.episodes.orEmpty(), failed = true)
        }
    }
    val currentEpisodeRead = episodeRead?.takeIf { readable && it.epoch == epoch }
    val episodes = currentEpisodeRead?.episodes.orEmpty()
    val selection = rememberBrinkEpisodeSelection("downloads:$filter:$query")
    val shownIds = remember(page) { page.map { it.episodeId } }
    LaunchedEffect(shownIds) { selection.prune(shownIds.toSet()) }
    val (offline, bytes) = remember(state.downloads, presentations) {
        var count = 0
        var size = 0L
        for (download in state.downloads.values) {
            if (presentations.getValue(download.episodeId).phase == PocketDownloadPhase.Downloaded) {
                count++
                size += download.bytes.coerceAtLeast(0)
            }
        }
        count to size
    }
    val pagePadding = brinkPageContentPadding(additionalBottom = selection.toolbarInset())
    val listState = rememberLazyListState()
    val hasHero = readable && !selection.active && query.isEmpty() && filter == PocketDownloadFilter.All
    val pastHero by remember(listState) { derivedStateOf { listState.firstVisibleItemIndex >= 2 } }
    val cleanup = stringResource(R.string.brink_collection_cleanup)
    // Back and the page actions float over the list, which scrolls the full height beneath a progressive blur.
    BrinkFloatingTopBarPage(rememberBrinkScrollEdge(listState), Modifier.fillMaxSize().imePadding(), bar = {
        BrinkCollectionTopBar(if (hasHero && !pastHero) "" else brinkUiLabel(BrinkLibraryCollection.Downloads.title), onBack) {
            Box {
                TextButton(onClick = { feedback(BrinkHaptic.Press); menu = true },
                    shapes = ButtonDefaults.shapes(), enabled = readable && !state.bulkWorking) {
                    Text(cleanup)
                }
                BrinkMoreMenu(menu, { menu = false }) {
                    if (entries.isNotEmpty()) BrinkMoreItem(
                        text = { Text(stringResource(R.string.brink_ui_select_2a7802)) },
                        leadingIcon = { Icon(BrinkSymbols.Checklist, null) },
                        onClick = { feedback(BrinkHaptic.Selection); menu = false; selection.start() })
                    BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_manage_downloads_db077d)) },
                        leadingIcon = { Icon(BrinkSymbols.Settings, null) },
                        onClick = { menu = false; managing = true })
                }
            }
        }
    }) { scroll, barHeight ->
        LazyColumn(Modifier.fillMaxSize().then(scroll), state = listState,
            contentPadding = PaddingValues(top = barHeight, bottom = pagePadding.calculateBottomPadding())) {
            if (!selection.active) item(key = "downloads-search", contentType = "downloads-search") {
                BrinkPageSearchField(search, stringResource(R.string.brink_search_downloads),
                    Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) { search = it.take(120) }
            }
            if (hasHero) item(key = "downloads-hero", contentType = "downloads-hero") {
                val count = stringResource(R.string.brink_label_downloaded, offline)
                val playable = offlineQueue.take(8).mapNotNull(episodes::get)
                val artwork = (playable + pageIds.take(8).mapNotNull(episodes::get)).distinctBy { it.id }
                BrinkCollectionHero(
                    title = brinkUiLabel(BrinkLibraryCollection.Downloads.title),
                    category = stringResource(R.string.brink_collection_offline),
                    summary = if (bytes > 0) stringResource(R.string.brink_collection_count_and_detail,
                        count, Formatter.formatShortFileSize(context, bytes)) else count,
                    artwork = artwork,
                    icon = BrinkLibraryCollection.Downloads.icon,
                    accent = brinkPastelPair(BrinkLibraryCollection.Downloads.accent),
                    playLabel = stringResource(R.string.brink_ui_play_latest_146143),
                    enabled = state.connected && !state.bulkWorking,
                    onPlay = playable.firstOrNull()?.let { episode -> { play(episode) } },
                    onPlayLater = { model.bulkEpisodes(offlineQueue, BrinkBulkAction.PlayLast) },
                )
            }
            if (!selection.active && readable && query.isEmpty() && freeBytes in 0..BrinkStorageWarnings.LOW_FREE_BYTES) item(key = "low-storage", contentType = "low-storage") {
                BrinkLowStorageBanner(freeBytes, Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) {
                    feedback(BrinkHaptic.Press); cleaning = true
                }
            }
            // iPhone: the card is always here, opens Choose shows, and says why automatic downloads are waiting.
            if (!selection.active && readable && query.isEmpty() && state.downloads.isNotEmpty()) item(key = "automatic-downloads", contentType = "automatic-downloads") {
                BrinkAutoDownloadCard(state, Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space50)) { choosingShows = true }
            }
            if (!selection.active && readable && state.downloads.isNotEmpty()) item(key = "download-status", contentType = "download-status") {
                Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200),
                    horizontalArrangement = Arrangement.End) {
                    FilterChip(selected = filter != PocketDownloadFilter.All, shapes = FilterChipDefaults.shapes(),
                        onClick = { choosingFilter = true },
                        label = { Text(if (filter == PocketDownloadFilter.All) stringResource(R.string.brink_download_filter_title)
                            else brinkUiLabel(filter.label)) },
                        leadingIcon = { Icon(BrinkSymbols.FilterList, null, Modifier.size(FilterChipDefaults.IconSize)) })
                }
            }
            items(page, key = { it.episodeId }, contentType = { "download" }) { download ->
                Box(Modifier.brinkAnimateItem(this)) {
                    val episode = episodes[download.episodeId]
                    val stablePresentation = presentations.getValue(download.episodeId)
                    val presentation = if (stablePresentation.phase.cancellable && download.downloadId >= 0) {
                        val progress by remember(model, download.episodeId, download.downloadId) {
                            model.downloadProgress.map { it[download.episodeId]?.takeIf { live -> live.downloadId == download.downloadId } }
                                .distinctUntilChanged()
                        }.collectAsStateWithLifecycle(initialValue = null)
                        progress?.takeIf { it.downloadId == download.downloadId }?.let(::presentDownload) ?: stablePresentation
                    } else stablePresentation
                    val active = presentation.phase.cancellable
                    val failed = presentation.phase == PocketDownloadPhase.Failed
                    val downloaded = presentation.phase == PocketDownloadPhase.Downloaded
                    val status = if (downloaded) null else brinkUiLabel(presentation.label)
                    val enabled = readable && !state.bulkWorking
                    val transferDetail: @Composable () -> Unit = {
                        if (failed && presentation.detail.isNotBlank()) {
                            Text(brinkUiLabel(presentation.detail), style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (presentation.phase == PocketDownloadPhase.Downloading) {
                            BrinkLinearProgress(Modifier.fillMaxWidth(), presentation.progress?.let { progress -> { progress } })
                        }
                    }
                    val row: @Composable () -> Unit = { Column {
                        if (episode != null) {
                            EpisodeRow(episode, state, { play(episode) }, { show(episode.showId) },
                                { model.enqueue(episode) }, { model.like(episode.id) }, onPlaylist = { model.requestPlaylist(episode.id) },
                                model = model, selection = selection,
                                statusLabel = if (downloaded) stringResource(if (download.automatic) R.string.brink_p12_downloaded_automatically
                                    else R.string.brink_collection_ready_offline) else status,
                                showDownloadMenuAction = false, openDetails = { openEpisode(episode.id) },
                                preferPlayback = true, extraFooter = transferDetail, tapSurface = BrinkEpisodeTapSurface.Library,
                                extraMenu = { dismiss -> DownloadEpisodeActions(download.episodeId, episode, presentation.phase, model,
                                    keptForPlayback = downloaded && (state.current?.id == episode.id || episode.id in state.queueSet), dismiss = dismiss) },
                            )
                        } else {
                            val loadingEpisode = currentEpisodeRead == null || download.episodeId !in currentEpisodeRead.requested
                            var showActions by remember { mutableStateOf(false) }
                            ListItem(
                                content = { Text(if (loadingEpisode) brinkUiLabel("Loading episode…")
                                    else stringResource(R.string.brink_ui_episode_unavailable_76c9fe)) },
                                supportingContent = status?.let { { Text(it) } },
                                leadingContent = {
                                    if (loadingEpisode) BrinkInlineLoadingIndicator()
                                    else Icon(if (downloaded) BrinkSymbols.Check else BrinkSymbols.Download, null)
                                },
                                trailingContent = {
                                    if (!selection.active && (active || failed || !loadingEpisode || currentEpisodeRead?.failed == true)) {
                                        BrinkCollectionMenu(stringResource(R.string.brink_ui_more_actions_f8d46c), showActions,
                                            { showActions = it }, enabled) {
                                            if (currentEpisodeRead?.failed == true) {
                                                BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_retry_episode_details_615b04)) },
                                                    onClick = { showActions = false; metadataAttempt++ })
                                            }
                                            DownloadEpisodeActions(download.episodeId, null, presentation.phase, model) { showActions = false }
                                        }
                                    }
                                })
                            if (!selection.active) Column(Modifier.padding(start = 88.dp, end = BrinkSpacing.space300, bottom = BrinkSpacing.space100)) { transferDetail() }
                        }
                    } }
                    if (episode != null || selection.active) row() else BrinkCollectionEpisodeCard(row)
                }
            }
            if (visibleCount < entries.size) item(key = "downloads-more", contentType = "downloads-more") {
                TextButton(shapes = ButtonDefaults.shapes(), onClick = { visibleCount = (visibleCount + 50).coerceAtMost(entries.size); feedback(BrinkHaptic.Selection) },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space100)) {
                    Text(stringResource(R.string.brink_label_load_more))
                }
            }
            if (state.loadFailed) item(key = "downloads-error", contentType = "downloads-error") {
                Text(stringResource(R.string.brink_onboarding_error),
                    Modifier.padding(BrinkSpacing.space200))
            } else if (!readable || (query.isNotEmpty() && matchingIds == null)) item(key = "downloads-loading", contentType = "downloads-loading") {
                BrinkRowSkeletons(episode = true)
            } else if (readable && entries.isEmpty()) item(key = "downloads-empty", contentType = "downloads-empty") {
                when {
                    query.isNotEmpty() -> EmptyCollection(stringResource(R.string.brink_empty_downloads_search),
                        stringResource(R.string.brink_empty_search_support), icon = BrinkSymbols.Search, style = BrinkEmptyStyle.Search, centerInList = true) {
                        BrinkEmptyAction(stringResource(R.string.brink_ui_clear_search_3b7ea5)) { search = "" }
                    }
                    state.downloads.isEmpty() -> EmptyCollection(stringResource(R.string.brink_empty_downloads),
                        stringResource(R.string.brink_empty_downloads_support), icon = BrinkSymbols.Download, style = BrinkEmptyStyle.Downloads,
                        action = if (openInbox == null && openDownloadSettings == null) null else ({
                            // iPhone 12-12: the empty page also leads to automatic download settings.
                            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                openDownloadSettings?.let { BrinkEmptyAction(stringResource(R.string.brink_p12_download_settings), BrinkSymbols.Download, it) }
                                openInbox?.let { BrinkEmptyAction(stringResource(R.string.brink_queue_open_inbox), BrinkSymbols.Podcasts, it) }
                            }
                        }), centerInList = true)
                    else -> {
                        val title = when (filter) {
                            PocketDownloadFilter.Active -> R.string.brink_empty_downloads_active
                            PocketDownloadFilter.Offline -> R.string.brink_empty_downloads_offline
                            PocketDownloadFilter.Failed -> R.string.brink_empty_downloads_failed
                            PocketDownloadFilter.All -> R.string.brink_empty_downloads
                        }
                        EmptyCollection(stringResource(title), "", icon = BrinkSymbols.Download, style = BrinkEmptyStyle.Downloads, centerInList = true) {
                            BrinkEmptyAction(stringResource(R.string.brink_empty_downloads_all)) { filter = PocketDownloadFilter.All }
                        }
                    }
                }
            }
        }
        BrinkBulkSelectionBar(selection, state, model, shownIds)
    }
    if (choosingFilter) BrinkAlertDialog(
        onDismissRequest = { choosingFilter = false },
        title = { Text(stringResource(R.string.brink_download_filter_title)) },
        text = {
            Column(Modifier.selectableGroup().verticalScroll(rememberScrollState())) {
                PocketDownloadFilter.entries.forEach { option ->
                    ListItem(onClick = { feedback(BrinkHaptic.Selection); filter = option; choosingFilter = false },
                        selected = filter == option, content = { Text(brinkUiLabel(option.label)) },
                        leadingContent = { RadioButton(filter == option, onClick = null) })
                }
            }
        },
        confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { choosingFilter = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } },
    )
    if (managing) BrinkBottomSheet(stringResource(R.string.brink_ui_manage_downloads_db077d), { managing = false }, headerIcon = BrinkSymbols.Download) {
        BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainer, Modifier.fillMaxWidth()) {
            DownloadManagementRow(stringResource(R.string.brink_ui_fix_downloads_81b6c2), readable && !state.bulkWorking) {
                managing = false
                repair = true
            }
            BrinkDownloadManagementAction.entries.forEach { action ->
                val available = remember(action, state.downloads, state.completed, state.resumes) {
                    state.downloads.values.any { it.matchesManagementAction(action, state) }
                }
                if (available) DownloadManagementRow(brinkDownloadManagementLabel(action), readable && !state.bulkWorking) {
                    managing = false
                    management = action
                }
            }
        }
    }
    if (repair) BrinkDownloadRepairSheet(state.loaded && !state.restoring && !state.loadFailed) { repair = false }
    if (choosingShows) BrinkAutoDownloadShowsSheet(state, model) { choosingShows = false }
    if (cleaning) BrinkCleanupSheet(state, model, readable) { cleaning = false }
    management?.let { action ->
        // Liked episodes keep their copies here, as in Settings → Storage and automatic cleanup; this screen used to
        // delete them, and its count included them.
        // "Delete all" still means all.
        val keepsLiked = action in BrinkDownloadManagementPolicy.deletions && action != BrinkDownloadManagementAction.DeleteAll
        val (count, size) = remember(action, state.downloads, state.completed, state.resumes, state.liked) {
            var count = 0
            var size = 0L
            for (download in state.downloads.values) {
                if (download.matchesManagementAction(action, state) && !(keepsLiked && download.episodeId in state.liked)) {
                    count++
                    size += download.bytes.coerceAtLeast(0)
                }
            }
            count to size
        }
        BrinkAlertDialog(onDismissRequest = { management = null }, title = { Text(stringResource(when (action) {
                BrinkDownloadManagementAction.CancelActive -> R.string.brink_ui_stop_active_downloads_bf6b32
                BrinkDownloadManagementAction.ClearFailed -> R.string.brink_ui_clear_failed_downloads_ad390f
                BrinkDownloadManagementAction.RetryFailed -> R.string.brink_ui_retry_failed_downloads_364cd1
                BrinkDownloadManagementAction.DeletePlayed -> R.string.brink_ui_delete_played_downloads_461c88
                BrinkDownloadManagementAction.DeleteAll -> R.string.brink_ui_delete_all_downloads_5ec7ff
                BrinkDownloadManagementAction.DeleteUnplayed -> R.string.brink_ui_delete_unplayed_downloads_78b4d3
                BrinkDownloadManagementAction.DeleteInProgress -> R.string.brink_ui_delete_in_progress_downloads_a51143
            })) },
            text = {
                val summary = pluralStringResource(R.plurals.brink_ui_downloads_recorded_on_this_device_516752, count, count,
                    Formatter.formatShortFileSize(context, size))
                val detail = stringResource(when (action) {
                    BrinkDownloadManagementAction.RetryFailed -> R.string.brink_ui_retries_use_your_download_network_settin_7f3930
                    BrinkDownloadManagementAction.CancelActive -> R.string.brink_ui_stops_queued_and_in_progress_transfers_s_fa1c99
                    BrinkDownloadManagementAction.ClearFailed -> R.string.brink_ui_removes_failed_entries_without_retrying_7e4214
                    else -> if (keepsLiked) R.string.brink_ui_removes_offline_copies_liked_episodes_cu_210bb4
                        else R.string.brink_ui_removes_offline_copies_current_playback_97fdc5
                })
                Text("$summary $detail")
            },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = count > 0 && readable && !state.bulkWorking, onClick = {
                feedback(BrinkHaptic.Confirm); management = null; model.manageDownloads(action, keepLiked = keepsLiked)
            }) { Text(brinkDownloadManagementLabel(action)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { management = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

@Composable
private fun DownloadEpisodeActions(id: String, episode: Episode?, phase: PocketDownloadPhase,
    model: BrinkViewModel, keptForPlayback: Boolean = false, dismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val failed = phase == PocketDownloadPhase.Failed
    if (failed && episode != null) BrinkMoreItem(
        text = { Text(brinkUiLabel("Retry download")) },
        leadingIcon = { Icon(BrinkSymbols.Refresh, null) },
        onClick = { dismiss(); feedback(BrinkHaptic.Confirm); model.download(episode) })
    if (phase == PocketDownloadPhase.WaitingForWifi && episode != null) BrinkMoreItem(
        text = { Text(stringResource(R.string.brink_label_use_mobile_data)) },
        onClick = { dismiss(); feedback(BrinkHaptic.Confirm); model.downloadNow(episode) })
    val label = when {
        phase.cancellable -> "Cancel download"
        failed -> "Remove failed download"
        else -> "Remove download"
    }
    var confirming by remember { mutableStateOf(false) }
    // iPhone confirms before deleting a finished copy; cancelling a transfer or clearing a failure doesn't need it.
    if (confirming) BrinkAlertDialog(onDismissRequest = { confirming = false; dismiss() },
        title = { Text(stringResource(R.string.brink_p15_dl_remove_title)) },
        text = { Text(stringResource(R.string.brink_p15_dl_remove_body, episode?.title.orEmpty())) },
        confirmButton = { TextButton(onClick = { confirming = false; dismiss(); feedback(BrinkHaptic.Confirm); model.removeDownload(id) },
            shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_dl_remove)) } },
        dismissButton = { TextButton(onClick = { confirming = false; dismiss() }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    // Playback keeps the copies of the playing and waiting episodes. Offering Remove there only led to a refusal,
    // so say why up front, as the episode row's own menu does.
    BrinkMoreItem(text = {
            if (keptForPlayback) Column { Text(brinkUiLabel(label)); Text(stringResource(R.string.brink_ui_kept_while_it_s_in_up_next_4d0b96), style = MaterialTheme.typography.labelSmall) }
            else Text(brinkUiLabel(label))
        },
        leadingIcon = { Icon(if (phase.cancellable) BrinkSymbols.Close else BrinkSymbols.DeleteOutline, null) },
        enabled = !keptForPlayback,
        onClick = { if (phase == PocketDownloadPhase.Downloaded && episode != null) confirming = true else { dismiss(); model.removeDownload(id) } })
}

private fun OfflineDownload.matchesManagementAction(action: BrinkDownloadManagementAction, state: BrinkState) =
    BrinkDownloadManagementPolicy.matches(action, status, pendingSlot, episodeId in state.completed,
        (state.resumes[episodeId]?.positionMs ?: 0) > 0)

@Composable
private fun DownloadManagementRow(label: String, enabled: Boolean, onClick: () -> Unit) {
    ListItem(onClick = onClick, enabled = enabled, content = { Text(label) },
        colors = ListItemDefaults.colors(containerColor = androidx.compose.ui.graphics.Color.Transparent))
}

@Composable
private fun brinkDownloadManagementLabel(action: BrinkDownloadManagementAction): String = brinkUiLabel(when (action) {
    BrinkDownloadManagementAction.CancelActive -> "Stop active downloads"
    BrinkDownloadManagementAction.ClearFailed -> "Clear failed downloads"
    BrinkDownloadManagementAction.RetryFailed -> "Retry failed downloads"
    BrinkDownloadManagementAction.DeletePlayed -> "Delete played downloads"
    BrinkDownloadManagementAction.DeleteAll -> "Delete all downloads"
    BrinkDownloadManagementAction.DeleteUnplayed -> "Delete unplayed downloads"
    BrinkDownloadManagementAction.DeleteInProgress -> "Delete in-progress downloads"
})
