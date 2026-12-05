@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** Storage, data and import settings (Pocket Casts Storage & data usage, manual cleanup and import). */
@Composable
internal fun BrinkStorageSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean, onImportFile: () -> Unit,
    parts: Set<String> = setOf("storage", "data", "import")) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    var cleanup by rememberSaveable { mutableStateOf(false) }
    var opmlLink by rememberSaveable { mutableStateOf(false) }
    var guide by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    val usage by produceState<BrinkStorageUsage?>(null, state.downloads.size, refresh) { value = runCatching { model.storageUsage() }.getOrNull() }
    fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes.coerceAtLeast(0))
    val storageSummary = usage?.let {
        val downloads = stringResource(R.string.brink_ui_downloads_d5fdc1)
        val count = pluralStringResource(R.plurals.brink_queue_episodes, it.downloads, it.downloads)
        val free = if (it.freeBytes >= 0) " · " + stringResource(R.string.brink_ui_free_999198, size(it.freeBytes)) else ""
        "$downloads ${size(it.downloadBytes)} · $count$free"
    } ?: stringResource(R.string.brink_ui_measuring_8945ea)
    if ("storage" in parts) BrinkSettingsSection(stringResource(R.string.brink_ui_storage_a69c4d), storageSummary) {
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
            feedback(BrinkHaptic.Confirm); model.clearStreamingCache(); refresh++
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_clear_artwork_cache_6b5bf3), usage?.let { stringResource(R.string.brink_ui2_images_size, size(it.artworkBytes)) } ?: "", BrinkSymbols.HideImage, enabled) {
            feedback(BrinkHaptic.Confirm); model.refreshArtwork(); refresh++
        }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_add_imported_files_to_up_next_7c4b98), stringResource(R.string.brink_ui_newly_imported_audio_joins_the_end_of_your_queue_d1f014),
            state.librarySettings.addImportedFilesToQueue, enabled) { value -> model.updateLibrarySettings { it.copy(addImportedFilesToQueue = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_delete_files_after_playing_08581d), stringResource(R.string.brink_ui_remove_imported_audio_once_it_has_been_played_to_t_0603e7),
            state.librarySettings.deleteFileAfterPlaying, enabled) { value -> model.updateLibrarySettings { it.copy(deleteFileAfterPlaying = value) } }
    }
    if ("data" in parts) BrinkSettingsSection(stringResource(R.string.brink_ui_data_usage_437c5e)) {
        if (BrinkLocalNetworkPermission.required(context)) {
            val (networkAllowed, requestNetwork) = rememberBrinkLocalNetworkAccess()
            if (!networkAllowed) BrinkSettingsAction(stringResource(R.string.brink_local_network_allow),
                stringResource(R.string.brink_local_network_description), BrinkSymbols.Wifi, enabled, requestNetwork)
        }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_refresh_podcasts_in_the_background_c4f150), stringResource(R.string.brink_ui_check_for_new_episodes_for_alerts_automatic_up_nex_e14414),
            state.librarySettings.backgroundRefresh, enabled) { value -> model.updateLibrarySettings { it.copy(backgroundRefresh = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_show_refresh_progress_f613ac), stringResource(R.string.brink_ui_a_quiet_notification_while_brink_checks_podcasts_r_8a996c),
            state.librarySettings.notifyRefresh, enabled) { value -> model.updateLibrarySettings { it.copy(notifyRefresh = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_warn_before_streaming_on_mobile_data_82cc9c), stringResource(R.string.brink_ui_ask_before_playing_an_episode_that_isn_t_downloade_905153),
            state.playbackSettings.warnBeforeStreaming, enabled) { value -> model.updatePlaybackSettings { it.copy(warnBeforeStreaming = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_play_video_as_audio_f933ea), stringResource(R.string.brink_ui_skip_decoding_video_in_video_podcasts_to_save_data_573eee),
            state.playbackSettings.videoAsAudio, enabled) { value -> model.updatePlaybackSettings { it.copy(videoAsAudio = value) } }
    }
    if ("import" in parts && state.subscriptionImport.total > 0) BrinkSettingsSection(stringResource(R.string.brink_label_podcast_import)) {
        val progress = state.subscriptionImport
        // Re-importing a file Brink already follows read "9 of 9 checked · 0 followed", as if nothing worked. Name the
        // shows that were already followed, as onboarding does.
        Text(stringResource(R.string.brink_onboarding_import_progress, progress.processed, progress.total) + " · " +
            stringResource(R.string.brink_onboarding_import_summary, progress.added, progress.alreadyFollowed, progress.failed))
        if (progress.running) {
            BrinkLinearProgress(Modifier.fillMaxWidth()) { if (progress.total > 0) progress.processed.toFloat() / progress.total else 0f }
            TextButton(onClick = model::cancelSubscriptionImport, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_label_stop_import)) }
        } else Text(stringResource(R.string.brink_label_completed_subscriptions_are_kept_import_the_file_again), style = MaterialTheme.typography.bodySmall)
    }
    if ("import" in parts) BrinkSettingsSection(stringResource(R.string.brink_ui_import_podcasts_1449e5)) {
        BrinkSettingsAction(stringResource(R.string.brink_ui_import_from_another_app_1dbbc8), stringResource(R.string.brink_ui_steps_for_apple_podcasts_spotify_pocket_casts_and__d81453), BrinkSymbols.MoveDown, enabled) { guide = true }
        BrinkSettingsAction(stringResource(R.string.brink_ui_import_opml_file_379300), stringResource(R.string.brink_ui_follow_every_podcast_in_an_exported_subscription_f_9c4a14), BrinkSymbols.FileOpen, enabled, onImportFile)
        BrinkSettingsAction(stringResource(R.string.brink_ui_import_opml_from_a_link_460b05), stringResource(R.string.brink_ui_paste_a_web_address_that_serves_an_opml_file_f97d07), BrinkSymbols.Link, enabled) { opmlLink = true }
    }
    if (cleanup) BrinkCleanupSheet(state, model, enabled) { cleanup = false; refresh++ }
    if (opmlLink) {
        var url by rememberSaveable { mutableStateOf("") }
        BrinkAlertDialog(onDismissRequest = { opmlLink = false }, title = { Text(stringResource(R.string.brink_ui_import_opml_from_a_link_460b05)) },
            text = { OutlinedTextField(url, { url = it.trim().take(4000) }, singleLine = true, label = { Text(stringResource(R.string.brink_ui_https_ab04e2)) }) },
            confirmButton = { TextButton(enabled = enabled && BrinkImportGuide.validLink(url), onClick = { opmlLink = false; model.importOpmlUrl(url) }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_import_2cff9b)) } },
            dismissButton = { TextButton(onClick = { opmlLink = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    if (guide) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_import_from_another_app_1dbbc8), { guide = false }) { dismiss ->
        item { Text(stringResource(R.string.brink_ui_most_podcast_apps_can_export_an_opml_file_listing__831d76),
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = BrinkSpacing.space200)) }
        BrinkImportGuide.apps.forEach { (app, steps) ->
            item(key = app) { BrinkSettingsSection(app) { Text(stringResource(steps), style = MaterialTheme.typography.bodyMedium) } }
        }
        item { Row(horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
            FilledTonalButton(onClick = { dismiss(); onImportFile() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_choose_opml_file_086551)) }
            TextButton(onClick = { dismiss(); opmlLink = true }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_use_a_link_2775e5)) }
        } }
    }
}

@Composable
private fun BrinkCleanupSheet(state: BrinkState, model: BrinkViewModel, enabled: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current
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
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_manual_cleanup_6121ee), onDismiss) { dismiss ->
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_delete_downloads_that_are_96e012), stringResource(R.string.brink_ui_the_playing_episode_and_up_next_are_always_kept_7af25f)) {
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_played_900b1e), "", played, enabled) { played = it }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_unplayed_ee288d), "", unplayed, enabled) { unplayed = it }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_in_progress_c1f88e), "", inProgress, enabled) { inProgress = it }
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

internal object BrinkImportGuide {
    fun validLink(raw: String): Boolean = raw.startsWith("https://", true) || raw.startsWith("http://", true)
    /** Instructions only; Brink never signs in to other services. */
    val apps: List<Pair<String, Int>> = listOf(
        "Pocket Casts" to R.string.brink_ui_profile_settings_import_export_export_po_45626e,
        "Apple Podcasts" to R.string.brink_ui_apple_podcasts_has_no_opml_export_on_a_m_baae77,
        "Spotify" to R.string.brink_ui_spotify_doesn_t_export_podcast_lists_and_352e11,
        "Overcast" to R.string.brink_ui_settings_export_opml_save_the_file_and_c_5f76e2,
        "Podcast Addict" to R.string.brink_ui_settings_backup_restore_opml_export_choo_4b061c,
        "AntennaPod" to R.string.brink_ui_settings_import_export_opml_export_choos_3649b3,
        "Castbox" to R.string.brink_ui_personal_settings_export_opml_or_import_64fd71,
        "YouTube Music / Google Podcasts" to R.string.brink_ui_google_podcasts_exports_were_offered_bef_fdf1fe,
        "Any other app" to R.string.brink_ui_look_for_export_opml_or_backup_in_its_se_d21864,
    )
}
