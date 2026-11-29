package club.cred.brink.wear

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal enum class BrinkWatchSyncAvailability(@param:StringRes val label: Int) {
    FindingPhone(R.string.brink_watch_sync_finding_phone),
    PhoneUnavailable(R.string.brink_watch_sync_phone_unavailable),
    PhoneIncompatible(R.string.brink_watch_sync_phone_incompatible),
    NoSavedEpisodes(R.string.brink_watch_sync_no_episodes),
    Ready(R.string.brink_watch_sync_ready);

    companion object {
        fun resolve(link: BrinkPhoneLink, peerSupported: Boolean, hasSavedEpisodes: Boolean): BrinkWatchSyncAvailability =
            when {
                link == BrinkPhoneLink.Searching -> FindingPhone
                link != BrinkPhoneLink.Connected -> PhoneUnavailable
                !peerSupported -> PhoneIncompatible
                !hasSavedEpisodes -> NoSavedEpisodes
                else -> Ready
            }
    }
}

@Composable
internal fun BrinkWatchSettingsLink(onClick: () -> Unit) {
    FilledTonalButton(onClick = onClick, modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(R.string.brink_watch_settings)) })
}

@Composable
internal fun BrinkWatchSettingsScreen(remote: BrinkPhoneUi, hasSavedEpisodes: Boolean, onCloud: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(BrinkWatchSync.enabled(context)) }
    val availability = BrinkWatchSyncAvailability.resolve(remote.link, remote.peerSupported, hasSavedEpisodes)
    ListScreen {
        item { ListHeader { Text(stringResource(R.string.brink_watch_settings)) } }
        item { WatchCatalogRow(stringResource(R.string.brink_watch_cloud), scope = this, onClick = onCloud) }
        item {
            SwitchButton(checked = enabled, onCheckedChange = { checked ->
                enabled = checked
                BrinkWatchSync.setEnabled(context, checked)
            }, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.brink_watch_sync_automatic)) })
        }
        item {
            FilledTonalButton(onClick = { BrinkWatchSync.syncNow(context) },
                enabled = availability == BrinkWatchSyncAvailability.Ready,
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.brink_watch_sync_now)) },
                secondaryLabel = { Text(stringResource(availability.label)) })
        }
        if (Build.VERSION.SDK_INT >= 37) item { LocalNetworkAccess() }
    }
}

@androidx.annotation.RequiresApi(37)
@Composable
private fun LocalNetworkAccess() {
    val activity = LocalActivity.current ?: return
    val permission = Manifest.permission.ACCESS_LOCAL_NETWORK
    var allowed by remember(activity) { mutableStateOf(activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED) }
    var openSettings by remember(activity) { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        openSettings = !granted && !activity.shouldShowRequestPermissionRationale(permission)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = activity.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }
    if (!allowed) {
        FilledTonalButton(onClick = {
            if (openSettings) {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
            } else request.launch(permission)
        }, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.brink_watch_allow_local_network)) })
    }
}
