@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.Intent
import android.content.SharedPreferences
import android.media.MediaRouter2
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.RequiresApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect

@RequiresApi(37)
@Composable
internal fun BrinkOutputSettings(enabled: Boolean, showSwitcher: Boolean = false) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val store by produceState<SharedPreferences?>(null, context) { value = BrinkOutputHistory.preferences(context) }
    val prefs = store ?: return
    var optedIn by remember(prefs) { mutableStateOf(prefs.getBoolean(BrinkOutputHistory.ENABLED, false)) }
    var allowed by remember { mutableStateOf(BrinkOutputHistory.allowed(context)) }
    fun save(value: Boolean) {
        optedIn = value
        prefs.edit().apply {
            if (!value) clear()
            putBoolean(BrinkOutputHistory.ENABLED, value)
        }.apply()
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = BrinkOutputHistory.allowed(context)
        if (allowed) save(true)
        else prefs.edit().putBoolean("requested", true).apply()
    }
    val permissionSettings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        allowed = BrinkOutputHistory.allowed(context)
        if (allowed) save(true)
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        allowed = BrinkOutputHistory.allowed(context)
        optedIn = prefs.getBoolean(BrinkOutputHistory.ENABLED, false)
    }
    BrinkSettingsSection(stringResource(R.string.brink_audio_output), icon = BrinkSymbols.Headphones) {
        if (showSwitcher) BrinkSettingsAction(stringResource(R.string.brink_output_switcher), "", BrinkSymbols.Headphones, enabled) {
            val opened = runCatching { MediaRouter2.getInstance(context).showSystemOutputSwitcher() }.getOrDefault(false)
            if (!opened) Toast.makeText(context, R.string.brink_output_switcher_unavailable, Toast.LENGTH_SHORT).show()
        }
        BrinkSettingsSwitch(stringResource(R.string.brink_output_suggestions),
            stringResource(R.string.brink_output_suggestions_detail), optedIn, enabled,
            leading = { BrinkSettingsGlyph(BrinkSymbols.Headphones, MaterialShapes.Pill, 2) }) { value ->
            when {
                !value -> save(false)
                allowed -> save(true)
                prefs.getBoolean("requested", false) && activity != null &&
                    BrinkOutputHistory.permissions.none { activity.shouldShowRequestPermissionRationale(it) } ->
                    permissionSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                else -> request.launch(BrinkOutputHistory.permissions)
            }
        }
        if (optedIn && !allowed) BrinkSettingsAction(stringResource(R.string.brink_output_permission),
            stringResource(R.string.brink_output_permission_detail), BrinkSymbols.Settings, enabled) {
            permissionSettings.launch(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
        }
    }
}
