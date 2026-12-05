@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.google.android.gms.auth.api.identity.Identity
import kotlinx.coroutines.flow.first
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

@Composable
internal fun DriveBackupScreen(model: BrinkViewModel, onBack: () -> Unit, title: String, onExport: () -> Unit, onImport: () -> Unit) {
    val drive: BrinkDriveViewModel = viewModel()
    val state by drive.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val libraryState by model.state.collectAsStateWithLifecycle()
    var disconnect by remember { mutableStateOf(false) }
    val accounts: BrinkAccountViewModel = viewModel()
    val signedIn by accounts.state.collectAsStateWithLifecycle()
    val cloud by BrinkGoogleSync.status.collectAsStateWithLifecycle()
    val recovery by BrinkGoogleSync.signInRecovery.collectAsStateWithLifecycle()
    val automation = BuildConfig.LIBRARY_CLOUD_AUTOMATION_ENABLED
    val apple: BrinkAppleAccessViewModel = viewModel()
    val appleState by apple.state.collectAsStateWithLifecycle()
    val applePending = BuildConfig.APPLE_SIGN_IN_ENABLED && (appleState.busy || appleState.waitingForBrowser)
    val googleReady = !state.busy && !signedIn.busy && !applePending
    val googleEmail = signedIn.account?.email
    LaunchedEffect(googleEmail) {
        if (automation && !BuildConfig.APPLE_SIGN_IN_ENABLED && BrinkGoogleSyncClient.available && googleEmail != null) {
            apple.state.first { !it.busy }
            apple.refreshExistingLibraryLink()
        }
    }
    // Identity and Drive permission are separate user choices.
    val iphoneBackup = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let(model::importIphoneBackup)
    }
    val signIn = rememberBrinkGoogleSignIn("backup")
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
    // Back stays put over the settings, which scroll the full height beneath a progressive blur.
    val listState = rememberLazyListState()
    BrinkFloatingTopBarPage(rememberBrinkScrollEdge(listState), Modifier.fillMaxSize(), bar = {
        Box(Modifier.padding(top = LocalBrinkPageTopInset.current)) { BrinkDetailTopBar(title, onBack, floating = true) }
    }) { scroll, barHeight ->
    CompositionLocalProvider(LocalBrinkPageTopInset provides barHeight) {
    LazyColumn(Modifier.fillMaxSize().then(scroll), state = listState,
        contentPadding = brinkPageContentPadding(horizontal = BrinkSpacing.space200, top = 0.dp),
        verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space200)) {
        if (automation && signedIn.account != null && state.account != null && BrinkGoogleSyncClient.available) item(key = "cloud-sync") {
            BrinkSettingsSection(stringResource(R.string.brink_sync_title), bottomSpacing = 0.dp) {
                BrinkSettingsAction(stringResource(R.string.brink_sync_now), stringResource(cloud.label), BrinkSymbols.CloudDone,
                    !state.busy && cloud != BrinkGoogleSyncPhase.Checking) { BrinkGoogleSync.syncNow() }
                if (cloud == BrinkGoogleSyncPhase.Reconnect) {
                    Box(Modifier.padding(BrinkSpacing.space200)) {
                        BrinkGoogleSignInButton(enabled = googleReady, onClick = signIn)
                    }
                }
            }
        }
        if (automation && signedIn.account != null && BrinkGoogleSyncClient.available &&
            (BuildConfig.APPLE_SIGN_IN_ENABLED || appleState.libraryLinkId != null)
        ) item(key = "linked-library") {
            BrinkSettingsSection(stringResource(R.string.brink_link_title),
                subtitle = if (BuildConfig.APPLE_SIGN_IN_ENABLED) stringResource(R.string.brink_link_sign_in_both) else null,
                bottomSpacing = 0.dp) {
                BrinkAppleAccessControls(
                    Modifier.fillMaxWidth().padding(BrinkSpacing.space200),
                    enabled = !state.busy && !signedIn.busy, showLibrary = true,
                )
            }
        }
        item(key = "backup-connection") {
            BrinkSettingsSection(stringResource(R.string.brink_backup_google_drive), bottomSpacing = 0.dp,
                subtitle = if (automation) null else stringResource(R.string.brink_drive_manual_detail)) {
                ListItem(
                    supportingContent = state.account?.let { email -> { Text(email) } },
                    leadingContent = { Icon(if (state.account == null) BrinkSymbols.CloudOff else BrinkSymbols.CloudDone, null) },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                ) {
                    Text(stringResource(if (state.account == null) R.string.brink_drive_not_connected else R.string.brink_drive_connected))
                }
                if (state.account == null) {
                    if (signedIn.account == null) Box(Modifier.padding(BrinkSpacing.space200)) {
                        BrinkGoogleSignInButton(enabled = googleReady, onClick = signIn)
                    }
                    else BrinkSettingsAction(stringResource(R.string.brink_ui_connect_google_drive_4406cf), "", BrinkSymbols.CloudDone,
                            googleReady) { drive.authorize(DriveAction.CONNECT, model) }
                } else {
                    if (automation) {
                        BrinkSettingsSwitch(stringResource(R.string.brink_ui_back_up_automatically_83f381),
                            stringResource(R.string.brink_ui_daily_when_android_allows_background_work_fb0f48),
                            state.automatic, !state.busy, drive::automatic)
                        BrinkSettingsSwitch(stringResource(R.string.brink_ui_wi_fi_only_ca99bb),
                            stringResource(R.string.brink_ui_automatic_backups_use_an_unmetered_connection_46cc88),
                            state.wifiOnly, !state.busy, drive::wifiOnly)
                    }
                    BrinkSettingsSwitch(stringResource(R.string.brink_backup_include_audio),
                        stringResource(R.string.brink_backup_include_audio_detail),
                        state.includeAudio, !state.busy, drive::importedAudio)
                }
                signedIn.message?.let {
                    Text(it, Modifier.padding(BrinkSpacing.space200).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium)
                }
                if (automation && signedIn.account != null && recovery != BrinkSignInRecovery.Off) {
                    Text(stringResource(recovery.label),
                        Modifier.padding(BrinkSpacing.space200).semantics { liveRegion = LiveRegionMode.Polite },
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
        if (state.busy) item {
            Row(Modifier.padding(BrinkSpacing.space50).semantics { liveRegion = LiveRegionMode.Polite },
                horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
                verticalAlignment = Alignment.CenterVertically) {
                BrinkControlLoadingIndicator(MaterialTheme.colorScheme.onSurfaceVariant, size = 24.dp)
                Text(stringResource(R.string.brink_ui_working_with_google_drive_1f08b2), style = MaterialTheme.typography.bodyMedium)
            }
        }
        state.message?.let { item { BrinkBackupStatus(it) } }
        state.problem?.let { stored -> item {
            BrinkStoredText.resolve(context, stored)?.let { BrinkBackupStatus(it, error = true) }
        } }
        item(key = "backup-actions") {
            BrinkSettingsSection(stringResource(R.string.brink_backup_save_section), bottomSpacing = 0.dp) {
                if (state.account != null) {
                    val lastBackup = if (state.lastBackup > 0) {
                        stringResource(R.string.brink_ui_last_successful_backup_60d18c) + " · " +
                            backupDate(Instant.ofEpochMilli(state.lastBackup))
                    } else ""
                    BrinkSettingsAction(stringResource(R.string.brink_ui_back_up_now_02a284), lastBackup, BrinkSymbols.CloudUpload,
                        !state.busy) { drive.authorize(DriveAction.BACKUP, model) }
                }
                BrinkSettingsAction(stringResource(R.string.brink_ui_export_backup_file_41bb93), "", BrinkSymbols.FileDownload,
                    !state.busy, onExport)
            }
        }
        item(key = "backup-restore") {
            BrinkSettingsSection(stringResource(R.string.brink_backup_restore_section), bottomSpacing = 0.dp) {
                BrinkSettingsAction(stringResource(R.string.brink_ui_restore_backup_file_c2b19d), "", BrinkSymbols.FileUpload,
                    !state.busy, onImport)
                // Say where the file comes from: Move to Android on the iPhone saves it.
                BrinkSettingsAction(stringResource(R.string.brink_iphone_backup_import),
                    stringResource(R.string.brink_iphone_transfer_missing), BrinkSymbols.FileUpload,
                    !state.busy && !libraryState.restoring && !libraryState.loadFailed) { iphoneBackup.launch(arrayOf("*/*")) }
                if (libraryState.hasRecovery) BrinkSettingsAction(stringResource(R.string.brink_ui_recover_previous_library_4e7ca9), "",
                    BrinkSymbols.Restore, !state.busy && !libraryState.restoring, model::requestPreviousLibrary)
                if (state.account != null) {
                    BrinkSettingsAction(stringResource(R.string.brink_ui_restore_from_drive_8c5ef7),
                        if (state.backups.isEmpty()) stringResource(R.string.brink_ui_refresh_to_check_this_account_for_saved_brink_libr_2a4420) else "",
                        BrinkSymbols.CloudDone, !state.busy) { drive.authorize(DriveAction.REFRESH, model) }
                }
            }
        }
        if (state.account != null) {
            if (state.backups.isNotEmpty()) item(key = "stored-drive-backups") {
                Text(stringResource(R.string.brink_drive_saved_versions), style = MaterialTheme.typography.titleMediumEmphasized,
                    modifier = Modifier.padding(horizontal = BrinkSpacing.space50).semantics { heading() })
            }
            items(state.backups, key = { "drive-backup:${it.id}" }) { backup ->
                val source = stringResource(when (backup.source) {
                    DriveBackupSource.GoogleDrive -> R.string.brink_drive_source_drive
                    DriveBackupSource.Manual -> R.string.brink_drive_source_manual
                    DriveBackupSource.Scheduled -> R.string.brink_drive_source_scheduled
                    DriveBackupSource.LibrarySync -> R.string.brink_drive_source_sync
                })
                BrinkSettingsAction(backupDate(Instant.parse(backup.createdAt)), source,
                    BrinkSymbols.Restore, !state.busy && !libraryState.restoring && !libraryState.loadFailed, literal = true) {
                    drive.authorize(DriveAction.RESTORE, model, backup)
                }
            }
            if (state.nextBackupPage != null) item(key = "load-older-drive-backups") {
                TextButton(enabled = !state.busy, onClick = { drive.authorize(DriveAction.MORE_BACKUPS, model) }, shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_ui_older_03281c))
                }
            }
        }
        item(key = "backup-included") {
            BrinkSettingsSection(stringResource(R.string.brink_ui_what_is_saved_0396e5), bottomSpacing = 0.dp) {
                Text(stringResource(R.string.brink_backup_cloud_included),
                    Modifier.padding(BrinkSpacing.space200), style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (state.account != null) item(key = "backup-disconnect") {
            TextButton(shapes = ButtonDefaults.shapes(), enabled = !state.busy, onClick = { disconnect = true }) {
                Text(stringResource(R.string.brink_ui_disconnect_google_drive_23dbd7))
            }
        }
    }
    }
    }
    if (disconnect) BrinkAlertDialog(onDismissRequest = { disconnect = false }, title = { Text(stringResource(R.string.brink_ui_disconnect_google_drive_ec2573)) },
        text = { Text(stringResource(if (automation) R.string.brink_ui_automatic_backups_will_stop_your_existing_cloud_ba_49c787
            else R.string.brink_drive_disconnect_detail)) },
        confirmButton = { TextButton(onClick = { disconnect = false; drive.disconnect() }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_disconnect_acfc5b)) } },
        dismissButton = { TextButton(onClick = { disconnect = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
}

@Composable
private fun BrinkBackupStatus(message: String, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, shape = MaterialTheme.shapes.large,
        color = colors.surfaceContainer, contentColor = if (error) colors.error else colors.onSurface) {
        Text(message, Modifier.padding(BrinkSpacing.space200), style = MaterialTheme.typography.bodyMedium)
    }
}

private fun backupDate(instant: Instant): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault()).format(instant)
