@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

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
    val signIn = rememberBrinkGoogleSignIn { drive.authorize(DriveAction.CONNECT, model) }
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
                    Text("Keep your library with you", style = MaterialTheme.typography.headlineMedium)
                    Text("Save to your Google Drive and restore when you change Android phones. Brink keeps your three latest backups.")
                    Text(state.account ?: signedIn.account?.email ?: if (signedIn.available) "Sign in with Google to get started"
                        else "Choose a Google account to get started", style = MaterialTheme.typography.titleMedium)
                    if (state.account == null) {
                        if (signedIn.account == null && signedIn.available) BrinkGoogleSignInButton(enabled = !state.busy && !signedIn.busy, onClick = signIn)
                        else Button(shapes = ButtonDefaults.shapes(), enabled = !state.busy && !signedIn.busy, onClick = { drive.authorize(DriveAction.CONNECT, model) }) { Text("Connect Google Drive") }
                    }
                    signedIn.message?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
                }
            }
        }
        if (state.busy) item { BrinkLoadingIndicator(); Text("Working with Google Drive…") }
        state.message?.let { item { Text(it, style = MaterialTheme.typography.bodyMedium) } }
        state.problem?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
        if (state.account != null) {
            item {
                Card {
                    ListItem(headlineContent = { Text("Back up automatically") }, supportingContent = { Text("Daily when Android allows background work") }, trailingContent = {
                        Switch(state.automatic, onCheckedChange = drive::automatic, enabled = !state.busy)
                    })
                    ListItem(headlineContent = { Text("Wi-Fi only") }, supportingContent = { Text("Automatic backups use an unmetered connection") }, trailingContent = {
                        Switch(state.wifiOnly, onCheckedChange = drive::wifiOnly, enabled = !state.busy)
                    })
                    if (state.lastBackup > 0) ListItem(headlineContent = { Text("Last successful backup") }, supportingContent = { Text(backupDate(Instant.ofEpochMilli(state.lastBackup))) })
                }
            }
            item { Button(shapes = ButtonDefaults.shapes(), enabled = !state.busy, onClick = { drive.authorize(DriveAction.BACKUP, model) }, modifier = Modifier.fillMaxWidth()) { Text("Back up now") } }
            item {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Restore from Drive", style = MaterialTheme.typography.titleLarge)
                    TextButton(shapes = ButtonDefaults.shapes(), enabled = !state.busy, onClick = { drive.authorize(DriveAction.REFRESH, model) }) { Text("Refresh") }
                }
            }
            if (state.backups.isEmpty()) item { Text("Refresh to check this account for saved Brink libraries.") }
            items(state.backups.take(3), key = { it.id }) { backup ->
                OutlinedCard(onClick = { drive.authorize(DriveAction.RESTORE, model, backup) }, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) {
                    ListItem(headlineContent = { Text(backupDate(Instant.parse(backup.createdAt))) }, supportingContent = { Text("${(backup.bytes + 1023) / 1024} KB · Tap to restore") })
                }
            }
            item { TextButton(shapes = ButtonDefaults.shapes(), enabled = !state.busy, onClick = { disconnect = true }) { Text("Disconnect Google Drive") } }
        }
        item { Text("What is saved", style = MaterialTheme.typography.titleLarge) }
        item { Text("Followed shows, likes, Up Next, playlists, bookmarks, listening progress, profile, and preferences. Audio downloads and imported audio files stay on your phone. Backups are private app data in your Google Drive; they do not sync with iCloud or merge changes between devices.") }
        if (libraryState.hasRecovery) item {
            OutlinedButton(onClick = model::requestPreviousLibrary, enabled = !state.busy && !libraryState.restoring,
                modifier = Modifier.fillMaxWidth()) { Text("Recover previous library") }
        }
        item { Text("Keep a file copy", style = MaterialTheme.typography.titleLarge) }
        item { OutlinedButton(onClick = onExport, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Export backup file") } }
        item { OutlinedButton(onClick = onImport, enabled = !state.busy, modifier = Modifier.fillMaxWidth()) { Text("Restore backup file") } }
    }
    if (disconnect) AlertDialog(onDismissRequest = { disconnect = false }, title = { Text("Disconnect Google Drive?") },
        text = { Text("Automatic backups will stop. Your existing cloud backups and local library will be kept.") },
        confirmButton = { TextButton(onClick = { disconnect = false; drive.disconnect() }) { Text("Disconnect") } },
        dismissButton = { TextButton(onClick = { disconnect = false }) { Text("Cancel") } })
}

private fun backupDate(instant: Instant): String = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
    .withZone(ZoneId.systemDefault()).format(instant)
