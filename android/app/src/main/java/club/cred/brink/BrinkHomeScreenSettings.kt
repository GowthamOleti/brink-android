@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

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
    BrinkSettingsSection(stringResource(R.string.brink_ui_home_screen_fd0aed), stringResource(R.string.brink_ui_add_playback_controls_and_direct_routes_to_your_li_38a603)) {
        BrinkSettingsAction(stringResource(R.string.brink_ui_compact_player_widget_e7253b), stringResource(R.string.brink_ui_artwork_and_playback_controls_c3c698), androidx.compose.material.icons.Icons.Default.Widgets, enabled) { widget(true) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_wide_player_widget_78fe71), stringResource(R.string.brink_ui_more_room_for_episode_information_c51291), androidx.compose.material.icons.Icons.Default.ViewAgenda, enabled) { widget(false) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_resume_listening_shortcut_b66613), stringResource(R.string.brink_ui_continue_your_current_episode_203667), androidx.compose.material.icons.Icons.Default.PlayArrow,
            enabled && state.current != null) {
            feedback(BrinkHaptic.Press); result(BrinkLauncherShortcuts.requestPin(context, BrinkShortcutTarget.Resume))
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_downloads_shortcut_2ad5eb), stringResource(R.string.brink_ui_open_episodes_saved_on_this_device_e5438c), androidx.compose.material.icons.Icons.Default.Download, enabled) {
            feedback(BrinkHaptic.Press); result(BrinkLauncherShortcuts.requestPin(context, BrinkShortcutTarget.Downloads))
        }
    }
}
