@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the small session summary is observed; scans continue safely after this sheet closes. */
@Composable
internal fun BrinkDownloadRepairSheet(enabled: Boolean, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val feedback = LocalBrinkFeedback.current
    var refresh by remember { mutableIntStateOf(0) }
    var pending by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }
    val session by produceState<BrinkDownloadRepairState?>(null, refresh) {
        do {
            try { value = withContext(Dispatchers.IO) { BrinkDownloadRepair.state(context) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failure = "The last check could not be read. Start a new check to try again." }
            if (value?.status != BrinkDownloadRepairStatus.Running) break
            delay(700)
        } while (isActive)
    }
    fun start() {
        feedback(BrinkHaptic.Confirm)
        pending = true; failure = null
        scope.launch {
            try { withContext(Dispatchers.IO) { BrinkDownloadRepair.start(context).get() }; refresh++ }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failure = "The file check could not start. Your downloads were kept." }
            finally { pending = false }
        }
    }
    fun cancel(id: String) {
        feedback(BrinkHaptic.Press)
        pending = true; failure = null
        scope.launch {
            try { withContext(Dispatchers.IO) { BrinkDownloadRepair.cancel(context, id).get() }; refresh++ }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failure = "The check could not stop yet. Try again." }
            finally { pending = false }
        }
    }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_fix_downloads_81b6c2), onDismiss) {
        item { Text(stringResource(R.string.brink_ui_finds_completed_podcast_files_and_restores_their_o_b50647),
            modifier = Modifier.padding(bottom = 16.dp), style = MaterialTheme.typography.bodyMedium) }
        val current = session
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_file_check_78d6ed)) {
            Text(when (current?.status) {
                null -> "Ready to check"
                BrinkDownloadRepairStatus.Running -> if (current.total == 0) "Preparing file inventory…" else "Checking saved episodes…"
                BrinkDownloadRepairStatus.Completed -> "Check complete"
                BrinkDownloadRepairStatus.Cancelled -> "Check stopped"
                BrinkDownloadRepairStatus.Invalidated -> "Your library changed. Start a new check."
                BrinkDownloadRepairStatus.Failed -> "The check stopped before finishing. Files were kept."
            }, Modifier.padding(16.dp), style = MaterialTheme.typography.titleMedium)
            if (current?.status == BrinkDownloadRepairStatus.Running) {
                if (current.total > 0) LinearProgressIndicator(progress = { current.offset.toFloat() / current.total },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                else LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                Text(stringResource(R.string.brink_ui_you_can_close_this_sheet_while_the_check_continues_ded04d), Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
            }
            if (current != null) {
                RepairCount("Episode records checked", current.offset)
                RepairCount("Offline links restored", current.counts.repaired)
                RepairCount("Already available", current.counts.available)
                RepairCount("Missing files", current.counts.missing)
                RepairCount("Files needing review", current.counts.unverified)
                RepairCount("Active or changed entries kept", current.counts.skipped)
            }
        } }
        if ((current?.counts?.unverified ?: 0) > 0) item {
            Text(stringResource(R.string.brink_ui_some_files_could_not_be_verified_as_complete_they__cc405c), Modifier.padding(vertical = 16.dp), style = MaterialTheme.typography.bodySmall)
        }
        failure?.let { message -> item { Text(message, Modifier.padding(vertical = 16.dp)) } }
        item {
            FilledTonalButton(enabled = enabled && !pending, onClick = {
                if (current?.status == BrinkDownloadRepairStatus.Running) cancel(current.id) else start()
            }, modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp), shapes = ButtonDefaults.shapes()) {
                Text(if (pending) "Please wait…" else if (current?.status == BrinkDownloadRepairStatus.Running) "Stop check" else if (current == null) "Check files" else "Check again")
            }
        }
    }
}

@Composable
private fun RepairCount(label: String, value: Int) {
    ListItem(content = { Text(label) }, trailingContent = { Text(value.toString(), style = MaterialTheme.typography.titleMedium) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}
