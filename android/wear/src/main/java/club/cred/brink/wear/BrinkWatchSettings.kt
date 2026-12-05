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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.wear.compose.foundation.lazy.TransformingLazyColumnItemScope
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.SwitchButtonDefaults
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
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
internal fun BrinkWatchSettingsLink(scope: TransformingLazyColumnItemScope, onClick: () -> Unit) {
    WatchCatalogRow(stringResource(R.string.brink_watch_settings), scope = scope, onClick = onClick)
}

@Composable
internal fun BrinkWatchSettingsScreen(remote: BrinkPhoneUi, hasSavedEpisodes: Boolean, onCloud: () -> Unit) {
    val context = LocalContext.current
    var enabled by remember(context) { mutableStateOf(BrinkWatchSync.enabled(context)) }
    val availability = BrinkWatchSyncAvailability.resolve(remote.link, remote.peerSupported, hasSavedEpisodes)
    ListScreen {
        WatchHeader(R.string.brink_watch_settings)
        item { WatchCatalogRow(stringResource(R.string.brink_watch_cloud), scope = this, pastel = BrinkWatchPastels.LAVENDER, onClick = onCloud) }
        item {
            val motion = rememberTransformationSpec()
            SwitchButton(checked = enabled, onCheckedChange = { checked ->
                enabled = checked
                BrinkWatchSync.setEnabled(context, checked)
            }, modifier = Modifier.fillMaxWidth().transformedHeight(this, motion), transformation = SurfaceTransformation(motion),
                // Butter pastel with black ink in both states; the black track carries the on state.
                colors = SwitchButtonDefaults.switchButtonColors(
                    checkedContainerColor = BrinkWatchPastels.of(BrinkWatchPastels.BUTTER), checkedContentColor = Color.Black,
                    checkedSecondaryContentColor = Color(0xFF2B2B2B), checkedIconColor = Color.Black,
                    checkedTrackColor = Color.Black, checkedTrackBorderColor = Color.Black,
                    checkedThumbColor = BrinkWatchPastels.of(BrinkWatchPastels.BUTTER), checkedThumbIconColor = Color.Black,
                    uncheckedContainerColor = BrinkWatchPastels.of(BrinkWatchPastels.BUTTER), uncheckedContentColor = Color.Black,
                    uncheckedSecondaryContentColor = Color(0xFF2B2B2B), uncheckedIconColor = Color.Black,
                    uncheckedTrackColor = Color.Transparent, uncheckedTrackBorderColor = Color.Black, uncheckedThumbColor = Color.Black),
                label = { Text(stringResource(R.string.brink_watch_sync_automatic)) })
        }
        item {
            WatchCatalogRow(stringResource(R.string.brink_watch_sync_now), stringResource(availability.label), scope = this,
                pastel = BrinkWatchPastels.SKY,
                enabled = availability == BrinkWatchSyncAvailability.Ready) { BrinkWatchSync.syncNow(context) }
        }
        if (Build.VERSION.SDK_INT >= 37) item { LocalNetworkAccess(this) }
    }
}

@androidx.annotation.RequiresApi(37)
@Composable
private fun LocalNetworkAccess(scope: TransformingLazyColumnItemScope) {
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
        WatchCatalogRow(stringResource(R.string.brink_watch_allow_local_network), scope = scope, pastel = BrinkWatchPastels.PEACH) {
            if (openSettings) {
                activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
            } else request.launch(permission)
        }
    }
}
