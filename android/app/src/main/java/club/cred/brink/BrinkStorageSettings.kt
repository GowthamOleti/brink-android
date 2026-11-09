package club.cred.brink

import android.text.format.Formatter
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
    if ("storage" in parts) BrinkSettingsSection("Storage", usage?.let { "Downloads ${size(it.downloadBytes)} · ${it.downloads} episodes" + if (it.freeBytes >= 0) " · ${size(it.freeBytes)} free" else "" } ?: "Measuring…") {
        val location by produceState<Pair<String, Boolean>?>(null, refresh) { value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { model.downloadLocation() } }
        location?.takeIf { it.second || it.first == BrinkDownloadLocation.REMOVABLE }?.let { (current, available) ->
            BrinkSettingsChoice("Save new downloads to", current, listOf(BrinkDownloadLocation.PRIMARY, BrinkDownloadLocation.REMOVABLE),
                { if (it == BrinkDownloadLocation.PRIMARY) "Phone storage" else if (available) "SD card" else "SD card (not inserted)" }, enabled) { value ->
                model.setDownloadLocation(value); refresh++
            }
            var confirmMove by remember { mutableStateOf(false) }
            BrinkSettingsAction("Move existing downloads", if (current == BrinkDownloadLocation.REMOVABLE) "Download saved episodes again onto the SD card"
                else "Download saved episodes again into phone storage", Icons.Default.DriveFileMove,
                enabled && !state.bulkWorking && state.downloads.isNotEmpty() && (available || current == BrinkDownloadLocation.PRIMARY)) { confirmMove = true }
            if (confirmMove) AlertDialog(onDismissRequest = { confirmMove = false },
                title = { Text(if (current == BrinkDownloadLocation.REMOVABLE) "Move downloads to the SD card?" else "Move downloads to phone storage?") },
                text = { Text("Brink downloads each saved episode again into the new location and removes the old copy. Episodes stream until their new copy finishes. " +
                    "Episodes in Up Next or playing now stay where they are. Downloads follow your mobile data setting.") },
                confirmButton = { TextButton(onClick = { confirmMove = false; feedback(BrinkHaptic.Confirm); model.moveDownloads() }) { Text("Move") } },
                dismissButton = { TextButton(onClick = { confirmMove = false }) { Text("Cancel") } })
        }
        BrinkSettingsAction("Manual cleanup", "Delete downloads by listening status", Icons.Default.CleaningServices, enabled && state.downloads.isNotEmpty()) { cleanup = true }
        BrinkSettingsAction("Clear streaming cache", usage?.let { "${size(it.streamBytes)} of temporary audio" } ?: "", Icons.Default.DeleteSweep, enabled) {
            feedback(BrinkHaptic.Confirm); model.clearStreamingCache(); refresh++
        }
        BrinkSettingsAction("Clear artwork cache", usage?.let { "${size(it.artworkBytes)} of images" } ?: "", Icons.Default.HideImage, enabled) {
            feedback(BrinkHaptic.Confirm); model.refreshArtwork(); refresh++
        }
        BrinkSettingsSwitch("Delete files after playing", "Remove imported audio once it has been played to the end",
            state.librarySettings.deleteFileAfterPlaying, enabled) { value -> model.updateLibrarySettings { it.copy(deleteFileAfterPlaying = value) } }
    }
    if ("data" in parts) BrinkSettingsSection("Data usage") {
        BrinkSettingsSwitch("Refresh podcasts in the background", "Check for new episodes for alerts, automatic Up Next and downloads. Opening a show always refreshes it.",
            state.librarySettings.backgroundRefresh, enabled) { value -> model.updateLibrarySettings { it.copy(backgroundRefresh = value) } }
        BrinkSettingsSwitch("Warn before streaming on mobile data", "Ask before playing an episode that isn't downloaded",
            state.playbackSettings.warnBeforeStreaming, enabled) { value -> model.updatePlaybackSettings { it.copy(warnBeforeStreaming = value) } }
        BrinkSettingsSwitch("Play video as audio", "Skip decoding video in video podcasts to save data and battery",
            state.playbackSettings.videoAsAudio, enabled) { value -> model.updatePlaybackSettings { it.copy(videoAsAudio = value) } }
    }
    if ("import" in parts) BrinkSettingsSection("Import podcasts") {
        BrinkSettingsAction("Import from another app", "Steps for Apple Podcasts, Spotify, Pocket Casts and others", Icons.Default.MoveDown, enabled) { guide = true }
        BrinkSettingsAction("Import OPML file", "Follow every podcast in an exported subscription file", Icons.Default.FileOpen, enabled, onImportFile)
        BrinkSettingsAction("Import OPML from a link", "Paste a web address that serves an OPML file", Icons.Default.Link, enabled) { opmlLink = true }
    }
    if (cleanup) BrinkCleanupSheet(state, model, enabled) { cleanup = false; refresh++ }
    if (opmlLink) {
        var url by rememberSaveable { mutableStateOf("") }
        AlertDialog(onDismissRequest = { opmlLink = false }, title = { Text("Import OPML from a link") },
            text = { OutlinedTextField(url, { url = it.trim().take(4000) }, singleLine = true, label = { Text("https://…") }) },
            confirmButton = { TextButton(enabled = enabled && BrinkImportGuide.validLink(url), onClick = { opmlLink = false; model.importOpmlUrl(url) }) { Text("Import") } },
            dismissButton = { TextButton(onClick = { opmlLink = false }) { Text("Cancel") } })
    }
    if (guide) BrinkPlaybackModalSheet("Import from another app", { guide = false }) { dismiss ->
        item { Text("Most podcast apps can export an OPML file listing the shows you follow. Brink follows every show in it.",
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 16.dp)) }
        BrinkImportGuide.apps.forEach { (app, steps) ->
            item(key = app) { BrinkSettingsSection(app) { Text(steps, style = MaterialTheme.typography.bodyMedium) } }
        }
        item { Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledTonalButton(onClick = { dismiss(); onImportFile() }, shapes = ButtonDefaults.shapes()) { Text("Choose OPML file") }
            TextButton(onClick = { dismiss(); opmlLink = true }) { Text("Use a link") }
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
    BrinkPlaybackModalSheet("Manual cleanup", onDismiss) { dismiss ->
        item { BrinkSettingsSection("Delete downloads that are", "The playing episode and Up Next are always kept.") {
            BrinkSettingsSwitch("Played", "", played, enabled) { played = it }
            BrinkSettingsSwitch("Unplayed", "", unplayed, enabled) { unplayed = it }
            BrinkSettingsSwitch("In progress", "", inProgress, enabled) { inProgress = it }
            BrinkSettingsSwitch("Include liked episodes", "Off keeps downloads of episodes you liked", includeLiked, enabled) { includeLiked = it }
        } }
        item {
            FilledTonalButton(onClick = { model.manageDownloads(actions, keepLiked = !includeLiked); dismiss() },
                enabled = enabled && actions.isNotEmpty() && matching.isNotEmpty() && !state.bulkWorking, shapes = ButtonDefaults.shapes(),
                modifier = Modifier.fillMaxWidth()) {
                Text("Delete ${matching.size} downloads · ${Formatter.formatShortFileSize(context, matching.sumOf { it.bytes.coerceAtLeast(0) })}")
            }
        }
    }
}

internal object BrinkImportGuide {
    fun validLink(raw: String): Boolean = raw.startsWith("https://", true) || raw.startsWith("http://", true)
    /** Instructions only; Brink never signs in to other services. */
    val apps: List<Pair<String, String>> = listOf(
        "Pocket Casts" to "Profile → Settings → Import & export → Export podcasts. Share the OPML file to your phone and choose it here.",
        "Apple Podcasts" to "Apple Podcasts has no OPML export. On a Mac, use a third-party exporter, or follow each show from Search here.",
        "Spotify" to "Spotify doesn't export podcast lists, and many Spotify shows have no public feed. Search for each show here and follow it.",
        "Overcast" to "Settings → Export OPML. Save the file and choose it here.",
        "Podcast Addict" to "Settings → Backup / Restore → OPML export. Choose the exported file here.",
        "AntennaPod" to "Settings → Import/Export → OPML export. Choose the exported file here.",
        "Castbox" to "Personal → Settings → Export OPML (or Import & export). Choose the file here.",
        "YouTube Music / Google Podcasts" to "Google Podcasts exports were offered before it closed; use a saved OPML file if you have one. YouTube Music has no OPML export.",
        "Any other app" to "Look for Export, OPML or Backup in its settings. If it gives a web link instead of a file, use Import OPML from a link.",
    )
}
