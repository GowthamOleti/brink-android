@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext

@Composable
internal fun BrinkHomeScreenSettingsCard(state: BrinkState, showMessage: (Int) -> Unit) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    val enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed
    fun result(accepted: Boolean) {
        showMessage(if (accepted) R.string.brink_ui2_home_screen_confirm else R.string.brink_ui2_home_screen_unsupported)
    }
    fun widget(provider: Class<out android.appwidget.AppWidgetProvider>) {
        feedback(BrinkHaptic.Press)
        val manager = AppWidgetManager.getInstance(context)
        result(runCatching { manager.isRequestPinAppWidgetSupported && manager.requestPinAppWidget(
            ComponentName(context, provider), null, null) }.getOrDefault(false))
    }
    BrinkSettingsSection(stringResource(R.string.brink_ui_home_screen_fd0aed), stringResource(R.string.brink_ui_add_playback_controls_and_direct_routes_to_your_li_38a603), icon = BrinkSymbols.Widgets) {
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            var widgetColors by remember { mutableStateOf(BrinkWidgetColors.enabled(context)) }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_wallpaper_colours_for_widgets_585c30), stringResource(R.string.brink_ui_tint_brink_s_home_screen_widgets_with_your_wallpap_d96a97), widgetColors, enabled) { value ->
                widgetColors = value
                BrinkWidgetColors.set(context, value)
                BrinkPlayerWidgets.refresh(context)
                BrinkHomeWidgets.refresh(context)
                BrinkRecentWidgets.refresh(context)
            }
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_compact_player_widget_e7253b), stringResource(R.string.brink_ui_artwork_and_playback_controls_c3c698), BrinkSymbols.Widgets, enabled) { widget(BrinkCompactPlayerWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_wide_player_widget_78fe71), stringResource(R.string.brink_ui_more_room_for_episode_information_c51291), BrinkSymbols.ViewAgenda, enabled) { widget(BrinkWidePlayerWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_widget_record_label), stringResource(R.string.brink_widget_record_description),
            BrinkSymbols.GraphicEq, enabled) { widget(BrinkTurntableWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_recently_played_71592f), stringResource(R.string.brink_widget_recent_description),
            BrinkSymbols.History, enabled) { widget(BrinkRecentWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_nav_inbox), stringResource(R.string.brink_widget_inbox_description),
            BrinkSymbols.Inbox, enabled) { widget(BrinkInboxWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_up_next_f9730e), stringResource(R.string.brink_widget_queue_description),
            BrinkSymbols.SkipNext, enabled) { widget(BrinkUpNextWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_widget_actions_label), stringResource(R.string.brink_widget_actions_description),
            BrinkSymbols.Widgets, enabled) { widget(BrinkQuickActionsWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_search_49c266), stringResource(R.string.brink_widget_search_description),
            BrinkSymbols.Search, enabled) { widget(BrinkSearchWidgetProvider::class.java) }
        BrinkSettingsAction(stringResource(R.string.brink_ui_resume_listening_shortcut_b66613), stringResource(R.string.brink_ui_continue_your_current_episode_203667), BrinkSymbols.PlayArrow,
            enabled && state.current != null) {
            feedback(BrinkHaptic.Press); result(BrinkLauncherShortcuts.requestPin(context, BrinkShortcutTarget.Resume))
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_downloads_shortcut_2ad5eb), stringResource(R.string.brink_ui_open_episodes_saved_on_this_device_e5438c), BrinkSymbols.Download, enabled) {
            feedback(BrinkHaptic.Press); result(BrinkLauncherShortcuts.requestPin(context, BrinkShortcutTarget.Downloads))
        }
    }
}
