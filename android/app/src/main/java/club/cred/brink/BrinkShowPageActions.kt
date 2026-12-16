@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Show-wide actions live beside the page title, separate from per-episode selection. */
@Composable
internal fun BrinkShowPageActions(show: Show, state: BrinkState, model: BrinkViewModel, hasEpisodes: Boolean,
    allListened: Boolean = false, play: (Episode) -> Unit) {
    var menu by remember(show.id) { mutableStateOf(false) }
    var confirmation by rememberSaveable(show.id) { mutableStateOf<String?>(null) }
    val feedback = LocalBrinkFeedback.current
    val enabled = state.loaded && !state.bulkWorking && !state.restoring && !state.loadFailed
    val scope = rememberCoroutineScope()
    // Keyed on download ids only: the downloads map is replaced every 2s while any transfer runs.
    val needsDownloadCandidates = confirmation == "download"
    // A failed download is offered again (its row says Retry download); only working or finished ones are skipped.
    val held = remember(state.downloads) { state.downloads.filterValues { it.status != android.app.DownloadManager.STATUS_FAILED }.keys }
    val downloadable by produceState<List<String>?>(null, needsDownloadCandidates, show.id, state.catalogVersion, state.completed, state.archived, held) {
        value = null
        if (!needsDownloadCandidates) return@produceState
        try {
            value = model.readCatalog { app, check ->
                BrinkShowDownloadAllPolicy.candidates(BrinkCatalogStore.browsePreviews(app, show.id, check),
                    state.completed, state.archived, held)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { value = emptyList() }
    }
    // "queue-next" / "queue-last": the newest 100 unplayed episodes not already waiting, oldest first.
    val queueNext = confirmation == "queue-next"
    val needsQueueCandidates = queueNext || confirmation == "queue-last"
    val queueable by produceState<List<String>?>(null, needsQueueCandidates, show.id, state.catalogVersion) {
        value = null
        if (!needsQueueCandidates) return@produceState
        val completed = state.completed; val archived = state.archived; val queued = state.queueSet; val currentId = state.current?.id
        value = try {
            model.readCatalog { app, check ->
                BrinkShowQueuePolicy.candidates(BrinkCatalogStore.browsePreviews(app, show.id, check), completed, archived, queued, currentId)
            }
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { emptyList() }
    }
    BrinkIconActionGroup(listOf(
        BrinkIconAction(BrinkSymbols.PlayArrow, stringResource(R.string.brink_ui_play_latest_146143),
            state.connected && enabled && hasEpisodes) {
            feedback(BrinkHaptic.Press)
            scope.launch {
                try {
                    model.readCatalog { app, check ->
                        val keys = BrinkCatalogStore.browseKeys(app, show.id, check)
                        val id = brinkLatestPublishedEpisodeId(keys)
                        id?.let { BrinkCatalogStore.preview(app, it) }
                    }?.let(play)
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { model.message(R.string.brink_msg_the_latest_episode_could_not_be_loaded_802bd8) }
            }
        },
        BrinkIconAction(BrinkSymbols.MoreHoriz, "More show actions", enabled) {
            feedback(BrinkHaptic.Press); menu = true
        }
    ), Modifier.padding(end = BrinkSpacing.space150)) {
        BrinkMoreMenu(menu, onDismissRequest = { menu = false }) {
            // iPhone's "Play trailer": looked up only while this menu is open, from the lightweight previews.
            val trailer by produceState<Episode?>(null, show.id, state.catalogVersion) {
                value = try { model.readCatalog { app, check ->
                    BrinkShowTrailer.preferred(BrinkCatalogStore.browsePreviews(app, show.id, check)
                        .filter { it.episodeType == BrinkFeedMetadata.TRAILER }.toList())
                } } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled } catch (_: Exception) { null }
            }
            trailer?.let { episode -> BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_play_trailer)) },
                enabled = state.connected, leadingIcon = { Icon(BrinkSymbols.PlayCircleOutline, null) },
                onClick = { feedback(BrinkHaptic.Press); menu = false; play(episode) }) }
            // iPhone toggles this: once every episode is played it reads "Unmark show as listened" and undoes at once.
            if (allListened) BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_unmark_listened)) }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(BrinkSymbols.RemoveDone, null) }, onClick = {
                    feedback(BrinkHaptic.Confirm); menu = false; model.unmarkAllListened(show.id)
                })
            else BrinkMoreItem(text = { Text(brinkUiLabel("Mark all as listened")) }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(BrinkSymbols.DoneAll, null) }, onClick = { menu = false; confirmation = "listened" })
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_queue_unplayed) + " · " + stringResource(R.string.brink_ui_play_next_994ffa)) },
                enabled = enabled && hasEpisodes && state.connected,
                leadingIcon = { Icon(BrinkSymbols.PlaylistPlay, null) }, onClick = { menu = false; confirmation = "queue-next" })
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_p15_queue_unplayed) + " · " + stringResource(R.string.brink_ui_play_last_2b8d5b)) },
                enabled = enabled && hasEpisodes && state.connected,
                leadingIcon = { Icon(BrinkSymbols.PlaylistAdd, null) }, onClick = { menu = false; confirmation = "queue-last" })
            BrinkMoreItem(text = { Text(state.folders.firstOrNull { show.id in it.showIds }?.let { stringResource(R.string.brink_ui_folder_e29403, it.name) }
                ?: stringResource(R.string.brink_ui_add_to_folder_6eb730)) },
                enabled = enabled && show.id in state.followed, leadingIcon = { Icon(BrinkSymbols.Folder, null) },
                onClick = { menu = false; confirmation = "folder" })
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_download_all_0e1635)) }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(BrinkSymbols.Download, null) }, onClick = { menu = false; confirmation = "download" })
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_archive_all_played_episodes_133e87)) }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(BrinkSymbols.Archive, null) }, onClick = { menu = false; confirmation = "archive" })
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_unarchive_all_episodes_6c6b92)) }, enabled = enabled && hasEpisodes,
                leadingIcon = { Icon(BrinkSymbols.Unarchive, null) }, onClick = {
                    feedback(BrinkHaptic.Confirm); menu = false; model.archiveShow(show.id, false)
                })
            if (show.id != "local-files" && show.feedUrl.isNotBlank()) BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_share_29887a)) },
                leadingIcon = { Icon(BrinkSymbols.Share, null) }, onClick = { menu = false; model.shareShow(show) })
            BrinkMoreItem(text = { Text(stringResource(R.string.brink_ui_share_card_61f132)) }, enabled = !state.sharing,
                leadingIcon = { Icon(BrinkSymbols.Share, null) }, onClick = { menu = false; confirmation = "share-card" })
        }
    }
    if (confirmation == "share-card") {
        BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_share_card_61f132), { confirmation = null }, headerIcon = BrinkSymbols.Share) { dismiss ->
            item { BrinkShareCardEditor(BrinkCardContent(show), state.sharing) { format, caption, style ->
                model.shareShowCard(show, format, caption, style); dismiss()
            } }
        }
        return
    }
    if (confirmation == "folder") {
        var newName by rememberSaveable(show.id) { mutableStateOf("") }
        val current = state.folders.firstOrNull { show.id in it.showIds }
        BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_folder_for_1b0f15, show.title), { confirmation = null }, headerIcon = BrinkSymbols.Folder) { dismiss ->
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_folders_c4d6bb), stringResource(R.string.brink_ui_a_show_can_be_in_one_folder_c7c72c)) {
                state.folders.forEach { folder ->
                    BrinkSettingsAction(folder.name, if (folder.id == current?.id) stringResource(R.string.brink_ui_current_folder_5aeab2)
                        else pluralStringResource(R.plurals.brink_msg_shows_6d8dbb, folder.showIds.size, folder.showIds.size),
                        if (folder.id == current?.id) BrinkSymbols.FolderSpecial else BrinkSymbols.Folder, enabled, literal = true) {
                        feedback(BrinkHaptic.Confirm); if (folder.id != current?.id) model.saveFolder(folder.id, folder.name, folder.showIds + show.id); dismiss()
                    }
                }
                if (current != null) BrinkSettingsAction(stringResource(R.string.brink_label_remove_from, current.name), "", BrinkSymbols.FolderOff, enabled) {
                    feedback(BrinkHaptic.Confirm); model.saveFolder(current.id, current.name, current.showIds - show.id); dismiss()
                }
            } }
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_new_folder_cf28f4), nativeSegments = true) {
                OutlinedTextField(newName, { newName = it.take(60) }, Modifier.fillMaxWidth(), label = { Text(stringResource(R.string.brink_ui_folder_name_14d34e)) }, singleLine = true, shape = brinkInputShape())
                Spacer(Modifier.height(BrinkSpacing.space100))
                BrinkSheetPrimaryButton(stringResource(R.string.brink_ui_create_and_add_1f0cce), enabled && newName.isNotBlank()) {
                    feedback(BrinkHaptic.Confirm); model.saveFolder(null, newName, listOf(show.id)); dismiss()
                }
            } }
        }
        return
    }
    if (needsQueueCandidates) {
        val candidates = queueable
        BrinkAlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(stringResource(if (queueNext) R.string.brink_p15_queue_unplayed_next_title else R.string.brink_p15_queue_unplayed_last_title)) },
            text = { Text(when {
                candidates == null -> stringResource(R.string.brink_p15_queue_unplayed_finding)
                candidates.isEmpty() -> stringResource(R.string.brink_p15_queue_unplayed_none)
                else -> pluralStringResource(if (queueNext) R.plurals.brink_p15_queue_unplayed_next_body else R.plurals.brink_p15_queue_unplayed_last_body,
                    candidates.size, candidates.size, show.title) +
                    (if (candidates.size == BrinkShowQueuePolicy.MAX) "\n\n" + stringResource(R.string.brink_p15_queue_unplayed_capped) else "")
            }) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = enabled && !candidates.isNullOrEmpty(), onClick = {
                feedback(BrinkHaptic.Confirm); confirmation = null
                model.bulkEpisodes(candidates.orEmpty(), if (queueNext) BrinkBulkAction.PlayNext else BrinkBulkAction.PlayLast)
            }) { Text(stringResource(if (queueNext) R.string.brink_ui_play_next_994ffa else R.string.brink_ui_play_last_2b8d5b)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirmation = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
        return
    }
    if (confirmation == "download") {
        val candidates = downloadable
        BrinkAlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(if (candidates.isNullOrEmpty()) brinkUiLabel("Download episodes")
                else pluralStringResource(R.plurals.brink_ui_download_episodes_627193, candidates.size, candidates.size)) },
            text = { Text(when {
                candidates == null -> stringResource(R.string.brink_ui_finding_unplayed_episodes_69e148)
                candidates.isEmpty() -> stringResource(R.string.brink_ui_no_unplayed_episodes_are_available_to_do_b7bc1d)
                else -> pluralStringResource(if (candidates.size == BrinkShowDownloadAllPolicy.MAX) R.plurals.brink_ui_save_the_newest_unplayed_episodes_of_for_14a6fc
                    else R.plurals.brink_ui_save_the_newest_unplayed_episodes_of_for_cd4e5b, candidates.size, candidates.size, show.title)
            }) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = enabled && !candidates.isNullOrEmpty(), onClick = {
                feedback(BrinkHaptic.Confirm); confirmation = null; model.bulkEpisodes(candidates.orEmpty(), BrinkBulkAction.Download)
            }) { Text(stringResource(R.string.brink_ui_download_d6eafe)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirmation = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
        return
    }
    confirmation?.let { action ->
        val archive = action == "archive"
        BrinkAlertDialog(onDismissRequest = { confirmation = null },
            title = { Text(stringResource(if (archive) R.string.brink_ui_archive_all_played_episodes_cf8b45 else R.string.brink_ui_mark_all_episodes_as_listened_f54808)) },
            text = { Text(stringResource(if (archive) R.string.brink_ui_archive_every_played_episode_in_s_saved_3802b7
                else R.string.brink_ui_mark_every_episode_in_s_saved_catalogue_a77c89, show.title)) },
            confirmButton = { TextButton(shapes = ButtonDefaults.shapes(), enabled = enabled && hasEpisodes, onClick = {
                feedback(BrinkHaptic.Confirm); confirmation = null
                if (archive) model.archiveShow(show.id, true, playedOnly = true) else model.markAllListened(show.id)
            }) { Text(stringResource(if (archive) R.string.brink_ui_archive_played_episodes_1f3ea4 else R.string.brink_ui_mark_all_as_listened_e87d2b)) } },
            dismissButton = { TextButton(shapes = ButtonDefaults.shapes(), onClick = { confirmation = null }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
}

/** Use stored order for equal or unknown dates. A backfilled episode can otherwise lead the saved list. */
internal fun brinkLatestPublishedEpisodeId(keys: Sequence<BrinkEpisodeBrowseKey>): String? =
    keys.maxByOrNull { it.publishedAt.coerceAtLeast(0) }?.id

/** Whole-show download stays within the shared 100-episode bulk bound used on low-memory phones. */
internal object BrinkShowDownloadAllPolicy {
    const val MAX = 100
    fun candidates(episodes: List<Episode>, completed: Set<String>, archived: Set<String>, downloaded: Set<String>): List<String> =
        candidates(episodes.asSequence().sortedByDescending { it.publishedAt }.distinctBy { it.id }, completed, archived, downloaded)

    fun candidates(episodes: Sequence<Episode>, completed: Set<String>, archived: Set<String>, downloaded: Set<String>): List<String> {
        val order = compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }
        val best = java.util.PriorityQueue(MAX + 1, order.reversed())
        for (episode in episodes.filter { it.id !in completed && it.id !in archived && it.id !in downloaded &&
            it.audio.startsWith("https://", true) && BrinkPublisherVideo.canDownload(it) }
        ) {
            best.add(episode)
            if (best.size > MAX) best.poll()
        }
        return best.sortedWith(order).map { it.id }
    }
}
