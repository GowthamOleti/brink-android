@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudDone
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.auth.api.identity.Identity
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun DriveBackupScreen(model: BrinkViewModel, onExport: () -> Unit, onImport: () -> Unit) {
    val drive: BrinkDriveViewModel = viewModel()
    val state by drive.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val libraryState by model.state.collectAsStateWithLifecycle()
    var disconnect by remember { mutableStateOf(false) }
    val accounts: BrinkAccountViewModel = viewModel()
    val signedIn by accounts.state.collectAsStateWithLifecycle()
    // One flow: sign in, then Drive consent for that same account.
    val signIn = rememberBrinkGoogleSignIn("backup") { drive.authorize(DriveAction.CONNECT, model) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) drive.cancelled()
        else try { drive.authorizationResult(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data)) }
        catch (error: Exception) { drive.failed(error) }
    }
    LaunchedEffect(state.resolution) {
        state.resolution?.let { request ->
            drive.resolutionLaunched()
            try { launcher.launch(request) } catch (error: Exception) { drive.failed(error) }
        }
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = LocalBrinkPageTopInset.current + 24.dp, bottom = LocalBrinkPageBottomInset.current + 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        item {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)) {
                Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    BrinkShapedIcon(Icons.Default.CloudDone, BrinkShapes.StatusBadge,
                        containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)
                    Text(stringResource(R.string.brink_ui_keep_your_library_with_you_ffffe8), style = MaterialTheme.typography.headlineMedium)
                    Text(stringResource(R.string.brink_ui_save_to_your_google_drive_and_restore_when_you_cha_fca909))
                    Text(state.account ?: signedIn.account?.email ?: "Sign in with Google to get started", style = MaterialTheme.typography.titleMedium)
                    if (state.account == null) {
                        if (signedIn.account == null) BrinkGoogleSignInButton(enabled = !state.busy && !signedIn.busy, onClick = signIn)
                        else Button(shapes = ButtonDefaults.shapes(), enabled = !state.busy && !signedIn.busy, onClick = { drive.authorize(DriveAction.CONNECT, model) }) { Text(stringResource(R.string.brink_ui_connect_google_drive_4406cf)) }
                    }
                    signedIn.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        if (state.busy) item { BrinkLoadingIndicator(); Text(stringResource(R.string.brink_ui_working_with_google_drive_1f08b2)) }
        state.message?.let { item { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        state.problem?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (state.account != null) {
            item {
                Card {
                    ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_back_up_automatically_83f381)) }, supportingContent = { Text(stringResource(R.string.brink_ui_daily_when_android_allows_background_work_fb0f48)) }, trailingContent = {
                        Switch(state.automatic, onCheckedChange = drive::automatic, enabled = !state.busy)
                    })
                    ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_wi_fi_only_ca99bb)) }, supportingContent = { Text(stringResource(R.string.brink_ui_automatic_backups_use_an_unmetered_connection_46cc88)) }, trailingContent = {
                        Switch(state.wifiOnly, onCheckedChange = drive::wifiOnly, enabled = !state.busy)
                    })
                    if (state.lastBackup > 0) ListItem(headlineContent = { Text(stringResource(R.string.brink_ui_last_successful_backup_60d18c)) }, supportingContent = { Text(backupDate(Instant.ofEpochMilli(state.lastBackup))) })
                }
            }
            item { Button(shapes = ButtonDefaults.shapes(), enabled = !state.busy, onClick = { drive.authorize(DriveAction.BACKUP, model) }, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.brink_ui_back_up_now_02a284)) } }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(stringResource(R.string.brink_ui_restore_from_drive_8c5ef7), style = MaterialTheme.typography.titleLarge)
                    TextButton(shapes = ButtonDefaults.shapes(), enabled = !state.busy, onClick = { drive.authorize(DriveAction.REFRESH, model) }) { Text(stringResource(R.string.brink_ui_refresh_0e9161)) }
                }
            }
            if (state.backups.isEmpty()) item { Text(stringResource(R.string.brink_ui_refresh_to_check_this_account_for_saved_brink_libr_2a4420)) }
            items(state.backups.take(3), key = { it.id }) { backup ->
                OutlinedCard(onClick = { drive.authorize(DriveAction.RESTORE, model, backup) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    ListItem(headlineContent = { Text(backupDate(Instant.parse(backup.createdAt))) }, supportingContent = { Text("${(backup.bytes + 1023) / 1024} KB · Tap to restore") })
                }
            }
            item { TextButton(shapes = ButtonDefaults.shapes(), enabled = !state.busy, onClick = { disconnect = true }) { Text(stringResource(R.string.brink_ui_disconnect_google_drive_23dbd7)) } }
        }
        item { Text(stringResource(R.string.brink_ui_what_is_saved_0396e5), style = MaterialTheme.typography.titleLarge) }
        item { Text(stringResource(R.string.brink_ui_followed_shows_likes_up_next_playlists_bookmarks_l_d05fb3)) }
        if (libraryState.hasRecovery) item {
            OutlinedButton(onClick = model::requestPreviousLibrary, enabled = !state.busy && !libraryState.restoring,
                modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.brink_ui_recover_previous_library_4e7ca9)) }
        }
        item { Text(stringResource(R.string.brink_ui_keep_a_file_copy_8a705d), style = MaterialTheme.typography.titleLarge) }
        item { OutlinedButton(onClick = onExport, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.brink_ui_export_backup_file_41bb93)) } }
        item { OutlinedButton(onClick = onImport, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text(stringResource(R.string.brink_ui_restore_backup_file_c2b19d)) } }
    }
    if (disconnect) BrinkAlertDialog(onDismissRequest = { disconnect = false }, title = { Text(stringResource(R.string.brink_ui_disconnect_google_drive_ec2573)) },
        text = { Text(stringResource(R.string.brink_ui_automatic_backups_will_stop_your_existing_cloud_ba_49c787)) },
        confirmButton = { TextButton(onClick = { disconnect = false; drive.disconnect() }) { Text(stringResource(R.string.brink_ui_disconnect_acfc5b)) } },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

private fun backupDate(instant: Instant): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault()).format(instant)
