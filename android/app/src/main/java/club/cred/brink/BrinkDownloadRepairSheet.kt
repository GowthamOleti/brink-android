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
    var failure by remember { mutableStateOf<Int?>(null) }
    val session by produceState<BrinkDownloadRepairState?>(null, refresh) {
        do {
            try { value = withContext(Dispatchers.IO) { BrinkDownloadRepair.state(context) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failure = R.string.brink_ui2_repair_read_failed }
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
            catch (_: Exception) { failure = R.string.brink_ui2_repair_start_failed }
            finally { pending = false }
        }
    }
    fun cancel(id: String) {
        feedback(BrinkHaptic.Press)
        pending = true; failure = null
        scope.launch {
            try { withContext(Dispatchers.IO) { BrinkDownloadRepair.cancel(context, id).get() }; refresh++ }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { failure = R.string.brink_ui2_repair_stop_failed }
            finally { pending = false }
        }
    }
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_fix_downloads_81b6c2), onDismiss, headerIcon = BrinkSymbols.Build) {
        item { Text(stringResource(R.string.brink_ui_finds_completed_podcast_files_and_restores_their_o_b50647),
            modifier = Modifier.padding(bottom = BrinkSpacing.space200), style = MaterialTheme.typography.bodyMedium) }
        val current = session
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_file_check_78d6ed)) {
            Text(stringResource(when (current?.status) {
                null -> R.string.brink_ui2_repair_ready
                BrinkDownloadRepairStatus.Running -> if (current.total == 0) R.string.brink_ui2_repair_preparing else R.string.brink_ui2_repair_checking
                BrinkDownloadRepairStatus.Completed -> R.string.brink_ui2_repair_complete
                BrinkDownloadRepairStatus.Cancelled -> R.string.brink_ui2_repair_stopped
                BrinkDownloadRepairStatus.Invalidated -> R.string.brink_ui2_repair_invalidated
                BrinkDownloadRepairStatus.Failed -> R.string.brink_ui2_repair_failed
            }), Modifier.padding(BrinkSpacing.space200), style = MaterialTheme.typography.titleMedium)
            if (current?.status == BrinkDownloadRepairStatus.Running) {
                BrinkLinearProgress(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200),
                    if (current.total > 0) ({ current.offset.toFloat() / current.total }) else null)
                Text(stringResource(R.string.brink_ui_you_can_close_this_sheet_while_the_check_continues_ded04d), Modifier.padding(BrinkSpacing.space200), style = MaterialTheme.typography.bodySmall)
            }
            if (current != null) {
                RepairCount(stringResource(R.string.brink_ui2_repair_records_checked), current.offset)
                RepairCount(stringResource(R.string.brink_ui2_repair_links_restored), current.counts.repaired)
                RepairCount(stringResource(R.string.brink_ui2_repair_already_available), current.counts.available)
                RepairCount(stringResource(R.string.brink_ui2_repair_missing_files), current.counts.missing)
                RepairCount(stringResource(R.string.brink_ui2_repair_needs_review), current.counts.unverified)
                RepairCount(stringResource(R.string.brink_ui2_repair_kept), current.counts.skipped)
            }
        } }
        if ((current?.counts?.unverified ?: 0) > 0) item {
            Text(stringResource(R.string.brink_ui_some_files_could_not_be_verified_as_complete_they__cc405c), Modifier.padding(vertical = BrinkSpacing.space200), style = MaterialTheme.typography.bodySmall)
        }
        failure?.let { message -> item { Text(stringResource(message), Modifier.padding(vertical = BrinkSpacing.space200)) } }
        item {
            FilledTonalButton(enabled = enabled && !pending, onClick = {
                if (current?.status == BrinkDownloadRepairStatus.Running) cancel(current.id) else start()
            }, modifier = Modifier.fillMaxWidth().padding(vertical = BrinkSpacing.space200), shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (pending) R.string.brink_ui2_please_wait else if (current?.status == BrinkDownloadRepairStatus.Running) R.string.brink_ui2_repair_stop
                    else if (current == null) R.string.brink_ui2_repair_check_files else R.string.brink_ui2_repair_check_again))
            }
        }
    }
}

@Composable
private fun RepairCount(label: String, value: Int) {
    ListItem(content = { Text(label) }, trailingContent = { Text(value.toString(), style = MaterialTheme.typography.titleMedium) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
}
