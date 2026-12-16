package club.cred.brink

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

internal object BrinkLocalNetworkPermission {
    fun required(context: Context): Boolean = Build.VERSION.SDK_INT >= 37 && context.applicationInfo.targetSdkVersion >= 37

    fun allowed(context: Context): Boolean = Build.VERSION.SDK_INT < 37 || !required(context) ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED
}

@Composable
internal fun rememberBrinkLocalNetworkAccess(): Pair<Boolean, () -> Unit> {
    val context = LocalContext.current
    val activity = LocalActivity.current
    var allowed by remember(context) { mutableStateOf(BrinkLocalNetworkPermission.allowed(context)) }
    var deniedWithoutRationale by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        allowed = granted
        deniedWithoutRationale = Build.VERSION.SDK_INT >= 37 && !granted && activity?.shouldShowRequestPermissionRationale(Manifest.permission.ACCESS_LOCAL_NETWORK) == false
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { allowed = BrinkLocalNetworkPermission.allowed(context) }
    return allowed to {
        if (Build.VERSION.SDK_INT >= 37 && !BrinkLocalNetworkPermission.allowed(context)) {
            if (deniedWithoutRationale) {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
            } else {
                request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
            }
        }
    }
}
