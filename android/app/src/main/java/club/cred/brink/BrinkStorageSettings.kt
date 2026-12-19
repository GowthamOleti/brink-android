@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.text.format.Formatter
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.core.net.toUri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.ui.draw.clip
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Storage, data usage and manual cleanup. */
@Composable
internal fun BrinkStorageSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    var cleanup by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val usage by produceState<BrinkStorageUsage?>(null, state.downloads.size, refresh) { value = runCatching { model.storageUsage() }.getOrNull() }
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0))
    val storageSummary = usage?.let {
        val downloads = stringResource(R.string.brink_ui_downloads_d5fdc1)
        val count = pluralStringResource(R.plurals.brink_queue_episodes, it.downloads, it.downloads)
        val free = if (it.freeBytes >= 0) " · " + stringResource(R.string.brink_ui_free_999198, size(it.freeBytes)) else ""
        "$downloads ${size(it.downloadBytes)} · $count$free"
    } ?: stringResource(R.string.brink_ui_measuring_8945ea)
    var confirmStreaming by rememberSaveable { mutableStateOf(false) }
    var confirmArtwork by rememberSaveable { mutableStateOf(false) }
    BrinkStorageOverview(state, usage)
    BrinkSettingsSection(stringResource(R.string.brink_ui_storage_a69c4d), storageSummary, icon = BrinkSymbols.Storage) {
        val location by produceState<Pair<String, Boolean>?>(null, refresh) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.downloadLocation() } }
        location?.takeIf { it.second || it.first == BrinkDownloadLocation.REMOVABLE }?.let { (current, available) ->
            BrinkSettingsChoice(stringResource(R.string.brink_ui_save_new_downloads_to_44c992), current, listOf(BrinkDownloadLocation.PRIMARY, BrinkDownloadLocation.REMOVABLE),
                { if (it == BrinkDownloadLocation.PRIMARY) "Phone storage" else if (available) "SD card" else "SD card (not inserted)" }, enabled) { value ->
                model.setDownloadLocation(value); refresh++
            }
            var confirmMove by remember { mutableStateOf(false) }
            BrinkSettingsAction(stringResource(R.string.brink_ui_move_existing_downloads_8db6d3), stringResource(if (current == BrinkDownloadLocation.REMOVABLE) R.string.brink_ui_download_saved_episodes_again_onto_the_s_0f0983
                else R.string.brink_ui_download_saved_episodes_again_into_phone_dd1483), BrinkSymbols.DriveFileMove,
                enabled && !state.bulkWorking && state.downloads.isNotEmpty() && (available || current == BrinkDownloadLocation.PRIMARY)) { confirmMove = true }
            if (confirmMove) BrinkAlertDialog(onDismissRequest = { confirmMove = false },
                title = { Text(stringResource(if (current == BrinkDownloadLocation.REMOVABLE) R.string.brink_ui_move_downloads_to_the_sd_card_d252bd
                    else R.string.brink_ui_move_downloads_to_phone_storage_79d0ee)) },
                text = { Text(stringResource(R.string.brink_ui_brink_downloads_each_saved_episode_again_into_the__737ec5) +
                    stringResource(R.string.brink_ui_episodes_in_up_next_or_playing_now_stay_9aeca2)) },
                confirmButton = { TextButton(onClick = { confirmMove = false; feedback(BrinkHaptic.Confirm); model.moveDownloads() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_move_6ecc3d)) } },
                dismissButton = { TextButton(onClick = { confirmMove = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_manual_cleanup_6121ee), stringResource(R.string.brink_ui_delete_downloads_by_listening_status_928d42), BrinkSymbols.CleaningServices, enabled && state.downloads.isNotEmpty()) { cleanup = true }
        BrinkSettingsAction(stringResource(R.string.brink_ui_clear_streaming_cache_21235b), usage?.let { stringResource(R.string.brink_ui_of_temporary_audio_4b79b7, size(it.streamBytes)) } ?: "", BrinkSymbols.DeleteSweep, enabled) {
            confirmStreaming = true
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_clear_artwork_cache_6b5bf3), usage?.let { stringResource(R.string.brink_ui2_images_size, size(it.artworkBytes)) } ?: "", BrinkSymbols.HideImage, enabled) {
            confirmArtwork = true
        }
        BrinkLeftoverFilesAction(model, enabled && !state.bulkWorking, refresh) { refresh++ }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_imported_audio), icon = BrinkSymbols.Folder) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_add_imported_files_to_up_next_7c4b98), stringResource(R.string.brink_ui_newly_imported_audio_joins_the_end_of_your_queue_d1f014),
            state.librarySettings.addImportedFilesToQueue, enabled) { value -> model.updateLibrarySettings { it.copy(addImportedFilesToQueue = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_delete_files_after_playing_08581d), stringResource(R.string.brink_ui_remove_imported_audio_once_it_has_been_played_to_t_0603e7),
            state.librarySettings.deleteFileAfterPlaying, enabled) { value -> model.updateLibrarySettings { it.copy(deleteFileAfterPlaying = value) } }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_feed_updates), icon = BrinkSymbols.Refresh) {
        if (BrinkLocalNetworkPermission.required(context)) {
            val (networkAllowed, requestNetwork) = rememberBrinkLocalNetworkAccess()
            if (!networkAllowed) BrinkSettingsAction(stringResource(R.string.brink_local_network_allow),
                stringResource(R.string.brink_local_network_description), BrinkSymbols.Wifi, enabled, requestNetwork)
        }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_refresh_podcasts_in_the_background_c4f150), stringResource(R.string.brink_ui_check_for_new_episodes_for_alerts_automatic_up_nex_e14414),
            state.librarySettings.backgroundRefresh, enabled) { value -> model.updateLibrarySettings { it.copy(backgroundRefresh = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_show_refresh_progress_f613ac), stringResource(R.string.brink_ui_a_quiet_notification_while_brink_checks_podcasts_r_8a996c),
            state.librarySettings.notifyRefresh, enabled) { value -> model.updateLibrarySettings { it.copy(notifyRefresh = value) } }
    }
    BrinkSettingsSection(stringResource(R.string.brink_ui_data_usage_437c5e), icon = BrinkSymbols.Wifi) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_warn_before_streaming_on_mobile_data_82cc9c), stringResource(R.string.brink_ui_ask_before_playing_an_episode_that_isn_t_downloade_905153),
            state.playbackSettings.warnBeforeStreaming, enabled) { value -> model.updatePlaybackSettings { it.copy(warnBeforeStreaming = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_play_video_as_audio_f933ea), stringResource(R.string.brink_ui_skip_decoding_video_in_video_podcasts_to_save_data_573eee),
            state.playbackSettings.videoAsAudio, enabled) { value -> model.updatePlaybackSettings { it.copy(videoAsAudio = value) } }
    }
    if (cleanup) BrinkCleanupSheet(state, model, enabled) { cleanup = false; refresh++ }
    // iPhone confirms each cache clear; both used to run on the first tap.
    if (confirmStreaming) BrinkConfirmClear(R.string.brink_p15_dl_clear_streaming_title, R.string.brink_p15_dl_clear_streaming_body, { confirmStreaming = false }) {
        feedback(BrinkHaptic.Confirm); model.clearStreamingCache(); refresh++
    }
    if (confirmArtwork) BrinkConfirmClear(R.string.brink_p15_dl_clear_artwork_title, R.string.brink_p15_dl_clear_artwork_body, { confirmArtwork = false }) {
        feedback(BrinkHaptic.Confirm); model.refreshArtwork(); refresh++
    }
}

@Composable
internal fun BrinkPodcastImportSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean, onImportFile: () -> Unit,
    title: String = stringResource(R.string.brink_ui_import_podcasts_1449e5),
    bottomSpacing: androidx.compose.ui.unit.Dp = BrinkSpacing.space300) {
    var opmlLink by rememberSaveable { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(false) }
    var screenshots by rememberSaveable { mutableStateOf(false) }
    val canImport = enabled && !state.subscriptionImport.running
    val openScreenshots = {
        model.cancelOnboardingImport()
        guide = false
        screenshots = true
    }
    if (state.subscriptionImport.total > 0) BrinkSettingsSection(stringResource(R.string.brink_label_podcast_import)) {
        val progress = state.subscriptionImport
        // Re-importing a file Brink already follows read "9 of 9 checked · 0 followed", as if nothing worked. Name the
        // shows that were already followed, as onboarding does.
        Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200),
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Text(stringResource(R.string.brink_onboarding_import_progress, progress.processed, progress.total) + " · " +
                stringResource(R.string.brink_onboarding_import_summary, progress.added, progress.alreadyFollowed, progress.failed))
            BrinkOpmlSkippedSummary(progress.duplicates, progress.invalid)
            if (progress.running) {
                BrinkLinearProgress(Modifier.fillMaxWidth()) { if (progress.total > 0) progress.processed.toFloat() / progress.total else 0f }
                TextButton(onClick = model::cancelSubscriptionImport, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_label_stop_import)) }
            } else Text(stringResource(R.string.brink_label_completed_subscriptions_are_kept_import_the_file_again), style = MaterialTheme.typography.bodySmall)
        }
    }
    BrinkSettingsSection(title, bottomSpacing = bottomSpacing, nativeSegments = true, literal = true) {
        BrinkSettingsDestination(stringResource(R.string.brink_ui_import_from_another_app_1dbbc8), stringResource(R.string.brink_ui_steps_for_apple_podcasts_spotify_pocket_casts_and__d81453), BrinkSymbols.MoveDown, 0,
            ListItemDefaults.segmentedShapes(0, 4), enabled = canImport) { guide = true }
        BrinkSettingsDestination(stringResource(R.string.brink_onboarding_screenshot_heading),
            stringResource(R.string.brink_onboarding_screenshot_card_detail), BrinkSymbols.PhotoLibrary, 3,
            ListItemDefaults.segmentedShapes(1, 4), enabled = canImport, onClick = openScreenshots)
        BrinkSettingsDestination(stringResource(R.string.brink_ui_import_opml_file_379300), stringResource(R.string.brink_ui_follow_every_podcast_in_an_exported_subscription_f_9c4a14), BrinkSymbols.FileOpen, 1,
            ListItemDefaults.segmentedShapes(2, 4), enabled = canImport, onClick = onImportFile)
        BrinkSettingsDestination(stringResource(R.string.brink_ui_import_opml_from_a_link_460b05), stringResource(R.string.brink_ui_paste_a_web_address_that_serves_an_opml_file_f97d07), BrinkSymbols.Link, 2,
            ListItemDefaults.segmentedShapes(3, 4), enabled = canImport) { opmlLink = true }
    }
    if (screenshots) BrinkScreenshotImportSheet(model, canImport) { screenshots = false }
    if (opmlLink) {
        var url by rememberSaveable { mutableStateOf("") }
        BrinkAlertDialog(onDismissRequest = { opmlLink = false }, title = { Text(stringResource(R.string.brink_ui_import_opml_from_a_link_460b05)) },
            text = { OutlinedTextField(url, { url = it.trim().take(4000) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_https_ab04e2)) }, shape = brinkInputShape()) },
            confirmButton = { TextButton(enabled = enabled && BrinkImportGuide.validLink(url), onClick = { opmlLink = false; model.importOpmlUrl(url) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_import_2cff9b)) } },
            dismissButton = { TextButton(onClick = { opmlLink = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    if (guide) BrinkImportGuideSheet(canImport, onDismiss = { guide = false }, chooseScreenshots = openScreenshots,
        chooseFile = { guide = false; onImportFile() },
        useLink = { guide = false; opmlLink = true })
}

@Composable
private fun BrinkImportGuideSheet(enabled: Boolean, onDismiss: () -> Unit, chooseScreenshots: () -> Unit,
    chooseFile: () -> Unit, useLink: () -> Unit) {
    var expandedApp by rememberSaveable { mutableStateOf<String?>(null) }
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val apps = BrinkImportGuide.apps
    // Keep the whole sheet scrollable when a fixed footer would crowd out instructions.
    val inlineActions = brinkWindowSizeDp().height < 600 || LocalDensity.current.fontScale >= 1.4f
    val list = rememberLazyListState()
    // The floating footer overlays the list viewport. Scroll the selected app above it
    // once on expansion, never when a previously expanded row scrolls back into view.
    LaunchedEffect(expandedApp) {
        val selected = expandedApp ?: return@LaunchedEffect
        val index = apps.indexOfFirst { it.name == selected }
        if (index >= 0) list.animateScrollToItem(index + if (inlineActions) 2 else 1)
    }
    val actions: @Composable () -> Unit = {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            Button(onClick = chooseFile, enabled = enabled, shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(BrinkSymbols.FileOpen, null)
                Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_ui_choose_opml_file_086551))
            }
            FilledTonalButton(onClick = useLink, enabled = enabled, shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                Icon(BrinkSymbols.Link, null)
                Spacer(Modifier.width(BrinkSpacing.space100))
                Text(stringResource(R.string.brink_ui_use_a_link_2775e5))
            }
        }
    }
    BrinkPlaybackModalSheet(
        stringResource(R.string.brink_ui_import_from_another_app_1dbbc8), onDismiss, headerIcon = BrinkSymbols.ImportExport,
        fullHeight = true, listState = list, itemSpacing = ListItemDefaults.SegmentedGap,
        floatingActions = if (inlineActions) null else ({ _ -> actions() }),
    ) {
        item(key = "intro") {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
                BrinkSettingsDestination(stringResource(R.string.brink_onboarding_screenshot_heading),
                    stringResource(R.string.brink_onboarding_screenshot_card_detail), BrinkSymbols.PhotoLibrary, 3,
                    ListItemDefaults.segmentedShapes(0, 1), enabled = enabled, onClick = chooseScreenshots)
                Text(stringResource(R.string.brink_ui_most_podcast_apps_can_export_an_opml_file_listing__831d76),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = BrinkSpacing.space100).padding(bottom = BrinkSpacing.space200))
            }
        }
        if (inlineActions) item(key = "actions") {
            Box(Modifier.padding(bottom = BrinkSpacing.space200)) { actions() }
        }
        apps.forEachIndexed { index, (app, steps, packageName) ->
            item(key = app) {
                val expanded = expandedApp == app
                val description = stringResource(if (expanded) R.string.brink_p15_group_expanded else R.string.brink_p15_group_collapsed)
                val toggle = {
                    feedback(BrinkHaptic.Selection)
                    expandedApp = if (expanded) null else app
                }
                val top = if (index == 0) 24.dp else 4.dp
                val bottom = if (index == apps.lastIndex) 24.dp else 4.dp
                Surface(shape = RoundedCornerShape(top, top, bottom, bottom),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.fillMaxWidth()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Row(Modifier.weight(1f).clickable {
                                if (packageName == null) toggle() else {
                                    val url = "https://play.google.com/store/apps/details?id=$packageName"
                                    val intent = Intent(Intent.ACTION_VIEW, url.toUri()).setPackage("com.android.vending")
                                    runCatching { context.startActivity(intent) }.onFailure { openBrinkLink(context, url) }
                                }
                            }.heightIn(min = 64.dp).padding(start = BrinkSpacing.space200,
                                top = BrinkSpacing.space150, bottom = BrinkSpacing.space150),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                                Text(brinkUiLabel(app), Modifier.weight(1f, fill = false),
                                    style = MaterialTheme.typography.titleMediumEmphasized)
                                if (packageName != null) Icon(BrinkSymbols.OpenInNew, "Google Play", Modifier.size(18.dp))
                            }
                            IconButton(onClick = toggle, modifier = Modifier.padding(end = BrinkSpacing.space100)
                                .semantics { stateDescription = description }) {
                                Icon(if (expanded) BrinkSymbols.ExpandLess else BrinkSymbols.ExpandMore, brinkUiLabel(app))
                            }
                        }
                        if (expanded) {
                            Text(stringResource(steps), Modifier.padding(horizontal = BrinkSpacing.space200)
                                .padding(bottom = BrinkSpacing.space200), style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun BrinkCleanupSheet(state: BrinkState, model: BrinkViewModel, enabled: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val resources = androidx.compose.ui.platform.LocalResources.current
    // Each category's count and size, as on iPhone, so the listener sees what a switch would delete.
    fun category(action: BrinkDownloadManagementAction): String {
        var count = 0; var bytes = 0L
        for (download in state.downloads.values) if (BrinkDownloadManagementPolicy.matches(action, download.status, download.pendingSlot,
                download.episodeId in state.completed, (state.resumes[download.episodeId]?.positionMs ?: 0) > 0)) {
            count++; bytes += download.bytes.coerceAtLeast(0)
        }
        return resources.getString(R.string.brink_p15_dl_count_size, count, Formatter.formatShortFileSize(context, bytes))
    }
    var played by rememberSaveable { mutableStateOf(true) }
    var unplayed by rememberSaveable { mutableStateOf(false) }
    var inProgress by rememberSaveable { mutableStateOf(false) }
    var includeLiked by rememberSaveable { mutableStateOf(false) }
    val actions = buildList {
        if (played) add(BrinkDownloadManagementAction.DeletePlayed)
        if (unplayed) add(BrinkDownloadManagementAction.DeleteUnplayed)
        if (inProgress) add(BrinkDownloadManagementAction.DeleteInProgress)
    }
    val matching = state.downloads.values.filter { download -> actions.any { action ->
        BrinkDownloadManagementPolicy.matches(action, download.status, download.pendingSlot, download.episodeId in state.completed,
            (state.resumes[download.episodeId]?.positionMs ?: 0) > 0, download.episodeId in state.liked, keepLiked = !includeLiked)
    } }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_manual_cleanup_6121ee), onDismiss, headerIcon = BrinkSymbols.CleaningServices) { dismiss ->
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_delete_downloads_that_are_96e012), stringResource(R.string.brink_ui_the_playing_episode_and_up_next_are_always_kept_7af25f)) {
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_played_900b1e), category(BrinkDownloadManagementAction.DeletePlayed), played, enabled, literal = true) { played = it }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_unplayed_ee288d), category(BrinkDownloadManagementAction.DeleteUnplayed), unplayed, enabled, literal = true) { unplayed = it }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_in_progress_c1f88e), category(BrinkDownloadManagementAction.DeleteInProgress), inProgress, enabled, literal = true) { inProgress = it }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_include_liked_episodes_b4c1bc), stringResource(R.string.brink_ui_off_keeps_downloads_of_episodes_you_liked_1068b8), includeLiked, enabled) { includeLiked = it }
        } }
        item {
            FilledTonalButton(onClick = { model.manageDownloads(actions, keepLiked = !includeLiked); dismiss() },
                enabled = enabled && actions.isNotEmpty() && matching.isNotEmpty() && !state.bulkWorking, shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth()) {
                Text(pluralStringResource(R.plurals.brink_ui_delete_downloads_5a5359, matching.size, matching.size,
                    Formatter.formatShortFileSize(context, matching.sumOf { it.bytes.coerceAtLeast(0) })))
            }
        }
    }
}

@Composable
private fun BrinkConfirmClear(title: Int, body: Int, dismiss: () -> Unit, confirm: () -> Unit) {
    BrinkAlertDialog(onDismissRequest = dismiss, title = { Text(stringResource(title)) }, text = { Text(stringResource(body)) },
        confirmButton = { TextButton(onClick = { dismiss(); confirm() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_dl_clear)) } },
        dismissButton = { TextButton(onClick = dismiss, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

/**
 * iPhone storage diagnosis: a bar of what Brink keeps against free space, offline and unavailable counts, saved
 * episodes by listening state, and warnings for low space or a full automatic-download limit.
 */
@Composable
private fun BrinkStorageOverview(state: BrinkState, usage: BrinkStorageUsage?) {
    val context = LocalContext.current
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0))
    val resources = androidx.compose.ui.platform.LocalResources.current
    val constrained = remember(context) { BrinkDeviceProfile.from(context).constrained }
    data class Breakdown(val ready: Int, val unavailable: Int, val automaticBytes: Long,
        val played: Pair<Int, Long>, val unplayed: Pair<Int, Long>, val inProgress: Pair<Int, Long>)
    val breakdown = remember(state.downloads, state.completed, state.resumes) {
        var ready = 0; var unavailable = 0; var automatic = 0L
        val counts = LongArray(6)
        for (download in state.downloads.values) {
            if (download.status != android.app.DownloadManager.STATUS_SUCCESSFUL) continue
            if (download.localUri == null) { unavailable++; continue }
            ready++
            val bytes = download.bytes.coerceAtLeast(0)
            if (download.automatic) automatic += bytes
            val slot = when {
                download.episodeId in state.completed -> 0
                (state.resumes[download.episodeId]?.positionMs ?: 0) > 0 -> 2
                else -> 1
            }
            counts[slot * 2]++; counts[slot * 2 + 1] += bytes
        }
        Breakdown(ready, unavailable, automatic, counts[0].toInt() to counts[1], counts[2].toInt() to counts[3], counts[4].toInt() to counts[5])
    }
    val budget = state.downloadAutomation.storageBudgetBytes(constrained)
    val free = usage?.freeBytes ?: -1L
    if (free in 0 until BrinkStorageWarnings.CRITICAL_FREE_BYTES) BrinkStorageWarning(stringResource(R.string.brink_p15_dl_storage_low_title),
        stringResource(R.string.brink_p15_dl_storage_low_body))
    if (budget != null && breakdown.automaticBytes >= budget) BrinkStorageWarning(stringResource(R.string.brink_p15_dl_over_limit_title),
        stringResource(R.string.brink_p15_dl_over_limit_body))
    BrinkSettingsSection(stringResource(R.string.brink_p15_dl_overview), icon = BrinkSymbols.Storage) {
        Column(Modifier.fillMaxWidth().padding(BrinkSpacing.space200), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            if (usage != null) {
                val parts = listOf(usage.downloadBytes to MaterialTheme.colorScheme.onSurface,
                    usage.streamBytes to MaterialTheme.colorScheme.onSurfaceVariant,
                    usage.artworkBytes to MaterialTheme.colorScheme.outline,
                    free.coerceAtLeast(0) to MaterialTheme.colorScheme.surfaceVariant)
                val total = parts.sumOf { it.first }.coerceAtLeast(1)
                Row(Modifier.fillMaxWidth().height(12.dp).clip(MaterialTheme.shapes.small)) {
                    parts.forEach { (bytes, color) ->
                        val weight = bytes.toFloat() / total
                        if (weight > 0f) Box(Modifier.weight(weight.coerceAtLeast(.01f)).fillMaxHeight().background(color))
                    }
                }
                Text(listOf(stringResource(R.string.brink_p15_dl_overview_downloads, size(usage.downloadBytes)),
                    stringResource(R.string.brink_p15_dl_overview_streaming, size(usage.streamBytes)),
                    stringResource(R.string.brink_p15_dl_overview_artwork, size(usage.artworkBytes)))
                    .plus(if (free >= 0) listOf(stringResource(R.string.brink_p15_dl_overview_free, size(free))) else emptyList())
                    .joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else Text(stringResource(R.string.brink_ui_measuring_8945ea), style = MaterialTheme.typography.bodySmall)
            Text(pluralStringResource(R.plurals.brink_p15_dl_ready_offline, breakdown.ready, breakdown.ready) +
                if (breakdown.unavailable > 0) " · " + pluralStringResource(R.plurals.brink_p15_dl_unavailable, breakdown.unavailable, breakdown.unavailable) else "",
                style = MaterialTheme.typography.bodyMedium)
        }
        if (breakdown.ready > 0) {
            ListItem(content = { Text(stringResource(R.string.brink_p15_dl_saved_episodes)) },
                supportingContent = { Text(listOf(
                    stringResource(R.string.brink_ui_unplayed_ee288d) to breakdown.unplayed,
                    stringResource(R.string.brink_ui_in_progress_c1f88e) to breakdown.inProgress,
                    stringResource(R.string.brink_ui_played_900b1e) to breakdown.played,
                ).filter { it.second.first > 0 }.joinToString(" · ") { (label, value) ->
                    label + " " + resources.getString(R.string.brink_p15_dl_count_size, value.first, size(value.second))
                }) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
        }
    }
}

@Composable
private fun BrinkStorageWarning(title: String, body: String) {
    Surface(Modifier.fillMaxWidth().padding(bottom = BrinkSpacing.space200), shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerHighest) {
        Row(Modifier.padding(BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
            verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Icon(BrinkSymbols.Storage, null)
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space25)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/** iPhone "Remove leftover audio files": scanned on demand off the main thread, removed only after confirming. */
@Composable
private fun BrinkLeftoverFilesAction(model: BrinkViewModel, enabled: Boolean, refresh: Int, changed: () -> Unit) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    var confirm by rememberSaveable { mutableStateOf(false) }
    var removing by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val leftovers by produceState<List<java.io.File>?>(null, refresh, removing) {
        if (removing) return@produceState
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { BrinkPersistenceExecutor.submit { BrinkDownloads(context.applicationContext).leftoverFiles() }.get() }.getOrNull()
        }.orEmpty()
    }
    val files = leftovers
    val bytes = remember(files) { files?.sumOf { it.length() } ?: 0L }
    val detail = when {
        files == null -> stringResource(R.string.brink_p15_dl_leftovers_checking)
        files.isEmpty() -> stringResource(R.string.brink_p15_dl_leftovers_none)
        else -> pluralStringResource(R.plurals.brink_p15_dl_leftovers_detail, files.size, files.size, Formatter.formatShortFileSize(context, bytes))
    }
    BrinkSettingsAction(stringResource(R.string.brink_p15_dl_leftovers), detail, BrinkSymbols.DeleteSweep,
        enabled && !removing && !files.isNullOrEmpty(), literal = true) { confirm = true }
    if (confirm && !files.isNullOrEmpty()) BrinkAlertDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.brink_p15_dl_leftovers_title)) },
        text = { Text(pluralStringResource(R.plurals.brink_p15_dl_leftovers_body, files.size, files.size, Formatter.formatShortFileSize(context, bytes))) },
        confirmButton = { TextButton(onClick = {
            confirm = false; removing = true; feedback(BrinkHaptic.Confirm)
            scope.launch {
                val removed = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    runCatching { BrinkPersistenceExecutor.submit { BrinkDownloads(context.applicationContext).removeLeftovers(files) }.get() }.getOrDefault(0)
                }
                removing = false
                model.message(BrinkNotice.plural(R.plurals.brink_p15_dl_leftovers_removed, removed, removed))
                changed()
            }
        }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_p15_dl_remove)) } },
        dismissButton = { TextButton(onClick = { confirm = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

internal object BrinkImportGuide {
    fun validLink(raw: String): Boolean = raw.startsWith("https://", true) || raw.startsWith("http://", true)
    data class App(val name: String, val steps: Int, val packageName: String? = null)
    val apps = listOf(
        App("Pocket Casts", R.string.brink_ui_profile_settings_import_export_export_po_45626e, "au.com.shiftyjelly.pocketcasts"),
        App("Apple Podcasts", R.string.brink_ui_apple_podcasts_has_no_opml_export_on_a_m_baae77),
        App("Spotify", R.string.brink_ui_spotify_doesn_t_export_podcast_lists_and_352e11, "com.spotify.music"),
        App("Overcast", R.string.brink_ui_settings_export_opml_save_the_file_and_c_5f76e2),
        App("Podcast Addict", R.string.brink_ui_settings_backup_restore_opml_export_choo_4b061c, "com.bambuna.podcastaddict"),
        App("AntennaPod", R.string.brink_ui_settings_import_export_opml_export_choos_3649b3, "de.danoeh.antennapod"),
        App("Castbox", R.string.brink_ui_personal_settings_export_opml_or_import_64fd71, "fm.castbox.audiobook.radio.podcast"),
        App("YouTube Music / Google Podcasts", R.string.brink_ui_google_podcasts_exports_were_offered_bef_fdf1fe, "com.google.android.apps.youtube.music"),
        App("Any other app", R.string.brink_ui_look_for_export_opml_or_backup_in_its_se_d21864),
    )
}
