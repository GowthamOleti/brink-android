package club.cred.brink

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.Row
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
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
    BrinkSettingsSection("Notifications and media controls", "Applies to the media notification, lock screen and Android Auto.") {
        BrinkSettingsSwitch("Custom media actions", "Show actions such as speed and Mark as played next to playback controls",
            settings.mediaActionsVisible, enabled) { value -> model.updatePlaybackSettings { it.copy(mediaActionsVisible = value) } }
        BrinkSettingsAction("Media action order", settings.mediaActions.take(2).joinToString(" · ") { it.label } + " first",
            Icons.Default.Reorder, enabled && settings.mediaActionsVisible) { actionsSheet = true }
        BrinkSettingsSwitch("Skip buttons", "Show skip back and forward. Turn off to show previous and next episode instead.",
            settings.skipButtonsInNotification, enabled) { value -> model.updatePlaybackSettings { it.copy(skipButtonsInNotification = value) } }
        BrinkSettingsSwitch("Artwork on lock screen", "Show episode artwork in the media notification, lock screen and car display. Applies from the next episode.",
            settings.lockScreenArtwork, enabled) { value -> model.updatePlaybackSettings { it.copy(lockScreenArtwork = value) } }
        BrinkSettingsSwitch("Hide notification when paused", "Remove the media notification while playback is paused",
            settings.hideNotificationOnPause, enabled) { value -> model.updatePlaybackSettings { it.copy(hideNotificationOnPause = value) } }
        BrinkSettingsAction("New episode actions", settings.newEpisodeActions.joinToString(" · ") { it.label }.ifEmpty { "None" },
            Icons.Default.NotificationsActive, enabled) { episodeSheet = true }
        BrinkSettingsAction("Sound and vibration", "Choose the new-episode sound and vibration in Android settings", Icons.Default.VolumeUp, true) {
            context.startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, BrinkShowUpdates.CHANNEL_ID)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
    if (actionsSheet) BrinkPlaybackModalSheet("Media action order", { actionsSheet = false }) { _ ->
        item { Text("The first two actions appear in the notification and lock screen. Android Auto can show more.",
            style = MaterialTheme.typography.bodyMedium) }
        item { BrinkSettingsSection("Order") {
            val order = settings.mediaActions
            val all = order + BrinkMediaAction.entries.filterNot { it in order }
            all.forEach { action ->
                val included = action in order
                ListItem(headlineContent = { Text(action.label) },
                    supportingContent = if (action == BrinkMediaAction.Archive) ({ Text("Archives the playing episode and plays the next one") }) else null,
                    trailingContent = { Row(verticalAlignment = Alignment.CenterVertically) {
                        if (included) {
                            IconButton(onClick = { model.updatePlaybackSettings { it.copy(mediaActions = BrinkOrderedChoices.move(it.mediaActions, action, -1)) } },
                                enabled = enabled && order.indexOf(action) > 0) { Icon(Icons.Default.KeyboardArrowUp, "Move ${action.label} earlier") }
                            IconButton(onClick = { model.updatePlaybackSettings { it.copy(mediaActions = BrinkOrderedChoices.move(it.mediaActions, action, 1)) } },
                                enabled = enabled && order.indexOf(action) < order.lastIndex) { Icon(Icons.Default.KeyboardArrowDown, "Move ${action.label} later") }
                        }
                        Switch(checked = included, enabled = enabled, onCheckedChange = { on ->
                            model.updatePlaybackSettings { it.copy(mediaActions = if (on) (it.mediaActions - action) + action else it.mediaActions - action) }
                        }, modifier = Modifier.semantics { contentDescription = "Show ${action.label}" })
                    } },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh))
            }
        } }
    }
    if (episodeSheet) BrinkPlaybackModalSheet("New episode actions", { episodeSheet = false }) { _ ->
        item { Text("Choose up to three buttons on new-episode notifications.", style = MaterialTheme.typography.bodyMedium) }
        item { BrinkSettingsSection("Actions") {
            val chosen = settings.newEpisodeActions
            BrinkNewEpisodeAction.entries.forEach { action ->
                val selected = action in chosen
                BrinkSettingsSwitch(action.label, if (selected) "Position ${chosen.indexOf(action) + 1}" else "",
                    selected, enabled && (selected || chosen.size < BrinkNewEpisodeAction.MAX)) { on ->
                    model.updatePlaybackSettings { it.copy(newEpisodeActions =
                        if (on) (it.newEpisodeActions - action + action).take(BrinkNewEpisodeAction.MAX) else it.newEpisodeActions - action) }
                }
            }
        } }
    }
}
