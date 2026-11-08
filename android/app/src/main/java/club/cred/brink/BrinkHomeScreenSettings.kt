@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.material.icons.filled.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkHomeScreenSettingsCard(state: BrinkState) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
    fun result(accepted: Boolean) {
        Toast.makeText(context, if (accepted) "Confirm placement on your Home screen." else "Your launcher couldn't add this item. Use its Widgets or shortcut menu.", Toast.LENGTH_SHORT).show()
    }
    fun widget(compact: Boolean) {
        feedback(BrinkHaptic.Press)
        val manager = AppWidgetManager.getInstance(context)
        result(runCatching { manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(
            ComponentName(context, if (compact) BrinkCompactPlayerWidgetProvider::class.java else BrinkWidePlayerWidgetProvider::class.java), null, null) }.getOrDefault(false))
    }
    BrinkSettingsSection("Home screen", "Add playback controls and direct routes to your library.") {
        BrinkSettingsAction("Compact player widget", "Artwork and playback controls", androidx.compose.material.icons.Icons.Default.Widgets, enabled) { widget(true) }
        BrinkSettingsAction("Wide player widget", "More room for episode information", androidx.compose.material.icons.Icons.Default.ViewAgenda, enabled) { widget(false) }
        BrinkSettingsAction("Resume listening shortcut", "Continue your current episode", androidx.compose.material.icons.Icons.Default.PlayArrow,
            enabled && state.current != null) {
            feedback(BrinkHaptic.Press); result(BrinkLauncherShortcuts.requestPin(context, BrinkShortcutTarget.Resume))
        }
        BrinkSettingsAction("Downloads shortcut", "Open episodes saved on this device", androidx.compose.material.icons.Icons.Default.Download, enabled) {
            feedback(BrinkHaptic.Press); result(BrinkLauncherShortcuts.requestPin(context, BrinkShortcutTarget.Downloads))
        }
    }
}
