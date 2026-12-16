@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** Pocket Casts notification settings: media actions, lock screen, paused notification and new-episode actions. */
@Composable
internal fun BrinkNotificationSettingsSection(state: BrinkState, model: BrinkViewModel, enabled: Boolean) {
    val settings = state.playbackSettings
    val context = LocalContext.current
    var actionsSheet by rememberSaveable { mutableStateOf(false) }
    var episodeSheet by rememberSaveable { mutableStateOf(false) }
    var reminderTime by rememberSaveable { mutableStateOf(false) }
    val permission = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) model.updateLibrarySettings { it.copy(reminder = it.reminder.copy(enabled = true)) }
    }
    BrinkSettingsSection(stringResource(R.string.brink_ui_notifications_and_media_controls_775149), stringResource(R.string.brink_ui_applies_to_the_media_notification_lock_screen_and__13b56c)) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_custom_media_actions_179a2c), stringResource(R.string.brink_ui_show_actions_such_as_speed_and_mark_as_played_next_053fb6),
            settings.mediaActionsVisible, enabled) { value -> model.updatePlaybackSettings { it.copy(mediaActionsVisible = value) } }
        BrinkSettingsAction(stringResource(R.string.brink_ui_media_action_order_8d5fb9), stringResource(R.string.brink_ui_first_ca09ea, settings.mediaActions.take(2).joinToString(" · ") { brinkUiLabel(context, it.label) }),
            BrinkSymbols.Reorder, enabled && settings.mediaActionsVisible) { actionsSheet = true }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_show_played_episodes_in_the_car_50706b), stringResource(R.string.brink_ui_include_played_episodes_when_browsing_a_show_s_epi_41ecd9),
            state.librarySettings.carShowPlayed, enabled) { value -> model.updateLibrarySettings { it.copy(carShowPlayed = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_skip_buttons_28df8f), stringResource(R.string.brink_ui_show_skip_back_and_forward_turn_off_to_show_previo_24ed74),
            settings.skipButtonsInNotification, enabled) { value -> model.updatePlaybackSettings { it.copy(skipButtonsInNotification = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_artwork_on_lock_screen_4a1f38), stringResource(R.string.brink_ui_show_episode_artwork_in_the_media_notification_loc_e216dc),
            settings.lockScreenArtwork, enabled) { value -> model.updatePlaybackSettings { it.copy(lockScreenArtwork = value) } }
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_hide_notification_when_paused_cd33a3), stringResource(R.string.brink_ui_remove_the_media_notification_while_playback_is_pa_3e0be2),
            settings.hideNotificationOnPause, enabled) { value -> model.updatePlaybackSettings { it.copy(hideNotificationOnPause = value) } }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_alert_options), icon = BrinkSymbols.Notifications) {
        BrinkSettingsAction(stringResource(R.string.brink_ui_new_episode_actions_3444c8), settings.newEpisodeActions.joinToString(" · ") { brinkUiLabel(context, it.label) }.ifEmpty { stringResource(R.string.brink_ui_none_dc937b) },
            BrinkSymbols.NotificationsActive, enabled) { episodeSheet = true }
        BrinkSettingsAction(stringResource(R.string.brink_ui_sound_and_vibration_849ea0), stringResource(R.string.brink_ui_choose_the_new_episode_sound_and_vibration_in_andr_9e1b5a), BrinkSymbols.VolumeUp, true) {
            context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, BrinkShowUpdates.CHANNEL_ID)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    BrinkSettingsSection(stringResource(R.string.brink_settings_reminders), icon = BrinkSymbols.Schedule) {
        BrinkSettingsSwitch(stringResource(R.string.brink_ui_daily_listening_reminder_30166c), stringResource(R.string.brink_ui_an_optional_reminder_on_this_phone_delivery_may_be_66643c),
            state.librarySettings.reminder.enabled, enabled) { value ->
            if (value && android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(context,
                    android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
                permission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
            else model.updateLibrarySettings { it.copy(reminder = it.reminder.copy(enabled = value)) }
        }
        BrinkSettingsAction(stringResource(R.string.brink_ui_reminder_time_3e7cfd), java.time.LocalTime.of(state.librarySettings.reminder.hour, state.librarySettings.reminder.minute)
            .format(java.time.format.DateTimeFormatter.ofLocalizedTime(java.time.format.FormatStyle.SHORT)), BrinkSymbols.Schedule, enabled) { reminderTime = true }
    }
    if (reminderTime) {
        val time = rememberTimePickerState(state.librarySettings.reminder.hour, state.librarySettings.reminder.minute,
            android.text.format.DateFormat.is24HourFormat(context))
        BrinkAlertDialog(onDismissRequest = { reminderTime = false }, title = { Text(stringResource(R.string.brink_ui_listening_reminder_time_c8ab44)) },
            text = { TimeInput(time) },
            confirmButton = { TextButton(onClick = { model.updateLibrarySettings { it.copy(reminder = it.reminder.copy(hour = time.hour, minute = time.minute)) }; reminderTime = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_save_1509f5)) } },
            dismissButton = { TextButton(onClick = { reminderTime = false }, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.brink_ui_cancel_19766e)) } })
    }
    if (actionsSheet) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_media_action_order_8d5fb9), { actionsSheet = false }, headerIcon = BrinkSymbols.Reorder) { _ ->
        item { Text(stringResource(R.string.brink_ui_the_first_two_actions_appear_in_the_notification_a_f8df81),
            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = BrinkSpacing.space100).padding(bottom = BrinkSpacing.space200)) }
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_order_6be090)) {
            val order = settings.mediaActions
            val all = order + BrinkMediaAction.entries.filterNot { it in order }
            all.forEach { action ->
                val included = action in order
                ListItem(headlineContent = { Text(brinkUiLabel(action.label)) },
                    supportingContent = if (action == BrinkMediaAction.Archive) ({ Text(stringResource(R.string.brink_ui_archives_the_playing_episode_and_plays_the_next_on_d7ac36)) }) else null,
                    trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) {
                        if (included) {
                            BrinkSheetOrderButtons(brinkUiLabel(action.label), order.indexOf(action), order.lastIndex, enabled) { offset ->
                                model.updatePlaybackSettings { it.copy(mediaActions = BrinkOrderedChoices.move(it.mediaActions, action, offset)) }
                            }
                        }
                        val showActionLabel = stringResource(R.string.brink_ui_show_e3f568, brinkUiLabel(action.label))
                        Switch(checked = included, enabled = enabled, onCheckedChange = { on ->
                            model.updatePlaybackSettings { it.copy(mediaActions = if (on) (it.mediaActions - action) + action else it.mediaActions - action) }
                        }, modifier = Modifier.semantics { contentDescription = showActionLabel })
                    } },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            }
        } }
    }
    if (episodeSheet) BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_new_episode_actions_3444c8), { episodeSheet = false }, headerIcon = BrinkSymbols.Notifications) { _ ->
        item { Text(stringResource(R.string.brink_ui_choose_up_to_three_buttons_on_new_episode_notifica_2bfb0d), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = BrinkSpacing.space100).padding(bottom = BrinkSpacing.space200)) }
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_actions_ff8059)) {
            val chosen = settings.newEpisodeActions
            BrinkNewEpisodeAction.entries.forEach { action ->
                val selected = action in chosen
                BrinkSettingsSwitch(action.label, if (selected) stringResource(R.string.brink_ui_position_a4c7bb, chosen.indexOf(action) + 1) else "",
                    selected, enabled && (selected || chosen.size < BrinkNewEpisodeAction.MAX)) { on ->
                    model.updatePlaybackSettings { it.copy(newEpisodeActions =
                        if (on) (it.newEpisodeActions - action + action).take(BrinkNewEpisodeAction.MAX) else it.newEpisodeActions - action) }
                }
            }
        } }
    }
}
