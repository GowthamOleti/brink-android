package club.cred.brink.automotive

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import club.cred.brink.BrinkSpacing
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import club.cred.brink.BrinkAccountViewModel
import club.cred.brink.BrinkDriveViewModel
import club.cred.brink.BrinkGoogleSignInButton
import club.cred.brink.BrinkGoogleSync
import club.cred.brink.BrinkGoogleSyncClient
import club.cred.brink.BrinkGoogleSyncPhase
import club.cred.brink.BrinkViewModel
import club.cred.brink.DriveAction
import club.cred.brink.R
import club.cred.brink.rememberBrinkGoogleSignIn
import com.google.android.gms.auth.api.identity.Identity

@Composable
internal fun BrinkCarDriveAuthorizationHost() {
    val context = LocalContext.current
    val drive: BrinkDriveViewModel = viewModel()
    val storage by drive.state.collectAsStateWithLifecycle()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { result ->
        if (result.resultCode != Activity.RESULT_OK) drive.cancelled()
        else try {
            drive.authorizationResult(Identity.getAuthorizationClient(context).getAuthorizationResultFromIntent(result.data))
        } catch (error: Exception) {
            drive.failed(error)
        }
    }
    LaunchedEffect(storage.resolution) {
        val request = storage.resolution ?: return@LaunchedEffect
        drive.resolutionLaunched()
        try { launcher.launch(request) } catch (error: Exception) { drive.failed(error) }
    }
}

/** Parked-only setup reuses the account, Drive consent and incremental library-sync pipeline. */
@Composable
internal fun BrinkCarSync(model: BrinkViewModel) {
    if (!BrinkGoogleSyncClient.available) {
        CarMessage(stringResource(R.string.brink_car_sync_unavailable))
        return
    }
    val accounts: BrinkAccountViewModel = viewModel()
    val drive: BrinkDriveViewModel = viewModel()
    val account by accounts.state.collectAsStateWithLifecycle()
    val storage by drive.state.collectAsStateWithLifecycle()
    val phase by BrinkGoogleSync.status.collectAsStateWithLifecycle()
    val signIn = rememberBrinkGoogleSignIn("automotive-settings")
    val ready = !account.busy && !storage.busy
    LazyColumn(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space150)) {
        item { CarMessage(stringResource(R.string.brink_car_sync_description)) }
        account.account?.let { user -> item { Text(user.email, style = MaterialTheme.typography.titleLarge) } }
        when {
            account.account == null -> item {
                BrinkGoogleSignInButton(modifier = Modifier.fillMaxWidth(), minHeight = CarRow, enabled = ready, onClick = signIn)
            }
            storage.account == null -> item {
                CarSyncButton(stringResource(R.string.brink_car_connect_drive), ready) { drive.authorize(DriveAction.CONNECT, model) }
            }
            phase == BrinkGoogleSyncPhase.Reconnect -> item {
                BrinkGoogleSignInButton(modifier = Modifier.fillMaxWidth(), minHeight = CarRow, enabled = ready, onClick = signIn)
            }
            else -> {
                item { CarMessage(stringResource(phase.label)) }
                item {
                    CarSyncButton(stringResource(R.string.brink_car_sync_now), ready && phase != BrinkGoogleSyncPhase.Checking,
                        BrinkGoogleSync::refresh)
                }
                item {
                    CarSyncButton(stringResource(R.string.brink_ui_sign_out_48f0d3), ready, accounts::signOut)
                }
            }
        }
        account.message?.let { item { CarMessage(it) } }
        storage.message?.let { item { CarMessage(it) } }
    }
}

@Composable
private fun CarSyncButton(label: String, enabled: Boolean, onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = CarRow)) {
        Text(label, style = MaterialTheme.typography.titleMedium)
    }
}
