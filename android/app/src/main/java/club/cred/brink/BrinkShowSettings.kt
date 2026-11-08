@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

/** The show owns these preferences; opening another show never changes their identity. */
@Composable
internal fun BrinkShowHeaderActions(show: Show, state: BrinkState, model: BrinkViewModel, play: (Episode) -> Unit) {
    val context = LocalContext.current
    val feedback = LocalBrinkFeedback.current
    val preferences = state.showPreferences[show.id] ?: BrinkShowPreferences()
    val followed = show.id in state.followed
    var settings by rememberSaveable(show.id) { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted && show.id in model.state.value.followed) model.updateShowPreferences(show.id) { it.copy(notifications = true) }
        else if (!granted) Toast.makeText(context, "Allow notifications in Android settings to receive new episodes.", Toast.LENGTH_SHORT).show()
    }
    val notifications: (Boolean) -> Unit = { enabled ->
        if (enabled && Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            permission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else model.updateShowPreferences(show.id) { it.copy(notifications = enabled) }
    }
    val effects = MaterialTheme.motionScheme.defaultEffectsSpec<Float>()
    val spatial = MaterialTheme.motionScheme.defaultSpatialSpec<IntSize>()
    AnimatedContent(targetState = followed, modifier = Modifier.fillMaxWidth(),
        transitionSpec = { (fadeIn(effects) togetherWith fadeOut(effects)).using(SizeTransform(clip = false, sizeAnimationSpec = { _, _ -> spatial })) },
        label = "Show follow controls") { isFollowed ->
        Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (!isFollowed) {
                ButtonGroup(modifier = Modifier.fillMaxWidth(), overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
                    horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    customItem(buttonGroupContent = {
                        val interaction = remember { MutableInteractionSource() }
                        FilledTonalIconButton(onClick = { feedback(BrinkHaptic.Press); show.episodes.firstOrNull()?.let(play) },
                            enabled = state.connected && show.episodes.isNotEmpty(),
                            modifier = Modifier.size(56.dp).animateWidth(interaction, 4.dp), interactionSource = interaction,
                            shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                                pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape)) {
                            Icon(Icons.Default.PlayArrow, "Play latest")
                        }
                    }, menuContent = { menu ->
                        DropdownMenuItem(text = { Text("Play latest") }, enabled = state.connected && show.episodes.isNotEmpty(),
                            onClick = { menu.dismiss(); feedback(BrinkHaptic.Press); show.episodes.firstOrNull()?.let(play) })
                    })
                    customItem(buttonGroupContent = {
                        val interaction = remember { MutableInteractionSource() }
                        FilledTonalButton(onClick = { feedback(BrinkHaptic.Confirm); model.follow(show.id) },
                            modifier = Modifier.weight(1f).height(56.dp).animateWidth(interaction, 4.dp), interactionSource = interaction,
                            shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                                pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape)) {
                            Icon(Icons.Default.Add, null); Spacer(Modifier.width(8.dp)); Text("Follow")
                        }
                    }, menuContent = { menu ->
                        DropdownMenuItem(text = { Text("Follow") }, onClick = { menu.dismiss(); feedback(BrinkHaptic.Confirm); model.follow(show.id) })
                    })
                }
            } else {
                BrinkIconActionGroup(listOf(
                    BrinkIconAction(Icons.Default.Check, "Following. Unfollow ${show.title}") { feedback(BrinkHaptic.Confirm); model.follow(show.id) },
                    BrinkIconAction(if (preferences.notifications) Icons.Default.NotificationsActive else Icons.Default.NotificationsNone,
                        if (preferences.notifications) "Turn off episode alerts" else "Turn on episode alerts") { feedback(BrinkHaptic.Selection); notifications(!preferences.notifications) },
                    BrinkIconAction(Icons.Default.Settings, "Show settings") { feedback(BrinkHaptic.Press); settings = true },
                    BrinkIconAction(if (preferences.priority) Icons.Default.Star else Icons.Default.StarBorder,
                        if (preferences.priority) "Remove priority" else "Make this a priority show") { feedback(BrinkHaptic.Selection); model.toggleShowPriority(show.id) }
                ))
            }
        }
    }
    if (settings) BrinkShowSettingsSheet(show, preferences, state.playbackSettings, state.showRetention[show.id] ?: BrinkRetentionOverrides(), model, notifications,
        enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed,
        displayVersion = state.showDisplayVersion, autoQueueVersion = state.autoQueueVersion, followed = show.id in state.followed) { settings = false }
}

@Composable
private fun BrinkShowSettingsSheet(show: Show, preferences: BrinkShowPreferences, global: BrinkPlaybackSettings, retention: BrinkRetentionOverrides, model: BrinkViewModel,
    notifications: (Boolean) -> Unit, enabled: Boolean, displayVersion: Long, autoQueueVersion: Long, followed: Boolean, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    fun update(transform: (BrinkShowPreferences) -> BrinkShowPreferences) { model.updateShowPreferences(show.id, transform) }
    BrinkPlaybackModalSheet("Show settings", onDismiss) { dismiss ->
        item {
            Text(show.title, style = MaterialTheme.typography.titleLarge)
            Text("Changes apply to this podcast", style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp, bottom = 24.dp))
        }
        item { BrinkSettingsSection("Notifications") {
            BrinkSettingsSwitch("New episodes", "Get an alert when this show releases an episode", preferences.notifications, enabled, notifications)
        } }
        item { BrinkSettingsSection("Downloads", "Save new releases automatically. Existing episodes stay as they are.") {
            BrinkSettingsSwitch("Download new episodes", "Uses your automatic download network and battery settings", preferences.autoDownload, enabled) { value -> update { it.copy(autoDownload = value) } }
            BrinkSettingsChoice("Episode limit", preferences.autoDownloadLimit, listOf<Int?>(null, 1, 2, 3, 5, 10),
                { if (it == null) "Use app default" else "$it episodes" }, enabled) { value -> update { it.copy(autoDownloadLimit = value) } }
        } }
        item { BrinkSettingsSection("Retention", "Use app defaults or choose rules for this show.") {
            BrinkSettingsChoice("Archive played episodes", retention.played, listOf<BrinkArchivePlayed?>(null) + BrinkArchivePlayed.entries,
                { it?.let(::brinkPlayedRetentionLabel) ?: "Use app default" }, enabled) { value -> model.updateShowRetention(show.id) { it.copy(played = value) } }
            BrinkSettingsChoice("Archive inactive episodes", retention.inactive, listOf<BrinkArchiveInactive?>(null) + BrinkArchiveInactive.entries,
                { it?.let(::brinkInactiveRetentionLabel) ?: "Use app default" }, enabled) { value -> model.updateShowRetention(show.id) { it.copy(inactive = value) } }
            BrinkSettingsChoice("Keep latest episodes", retention.episodeLimit, listOf(0, 1, 2, 5, 10),
                { if (it == 0) "No limit" else "$it episodes" }, enabled) { value -> model.updateShowRetention(show.id) { it.copy(episodeLimit = value) } }
        }
            Text("Automatic archive keeps the current episode, Up Next and bookmarks. Restored episodes are protected from the episode limit.",
                modifier = Modifier.padding(start = 4.dp, end = 4.dp, bottom = 24.dp), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item { BrinkSettingsSection("Playback", "Speed and audio effects") {
            BrinkSettingsSwitch("Custom playback", "Use different speed and effects for this podcast", preferences.customPlayback, enabled) { value -> update { it.copy(customPlayback = value) } }
            if (preferences.customPlayback) {
                BrinkSettingsSpeed(preferences.speed, enabled) { value -> update { it.copy(speed = value) } }
                BrinkSettingsChoice("Trim silence", preferences.effectiveTrimMode, BrinkTrimMode.entries, ::brinkTrimModeLabel, enabled) { value ->
                    update { it.copy(trimMode = value, skipSilence = value != BrinkTrimMode.Off) }
                }
                BrinkSettingsSwitch("Voice boost", "Make quiet voices easier to hear", preferences.volumeBoost, enabled) { value -> update { it.copy(volumeBoost = value) } }
            }
        } }
        item { BrinkSettingsSection("Skip controls") {
            BrinkSettingsSwitch("Custom skip intervals", "Choose intervals for this podcast", preferences.hasCustomSkipIntervals, enabled) { value ->
                update { it.copy(customSkipIntervals = value, skipBackSeconds = if (value) global.skipBackSeconds else 30,
                    skipForwardSeconds = if (value) global.skipForwardSeconds else 30) }
            }
            val intervals = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
            BrinkSettingsChoice("Skip back", if (preferences.hasCustomSkipIntervals) preferences.skipBackSeconds else global.skipBackSeconds, intervals,
                { "$it seconds" }, enabled && preferences.hasCustomSkipIntervals) { value -> update { it.copy(skipBackSeconds = value, customSkipIntervals = true) } }
            BrinkSettingsChoice("Skip forward", if (preferences.hasCustomSkipIntervals) preferences.skipForwardSeconds else global.skipForwardSeconds, intervals,
                { "$it seconds" }, enabled && preferences.hasCustomSkipIntervals) { value -> update { it.copy(skipForwardSeconds = value, customSkipIntervals = true) } }
            val endings = listOf(0, 15, 30, 45, 60, 90, 120, 180, 300, 600)
            BrinkSettingsChoice("Skip intro", preferences.skipIntroSeconds, endings, { if (it == 0) "Off" else "$it seconds" }, enabled) { value -> update { it.copy(skipIntroSeconds = value) } }
            BrinkSettingsChoice("Skip outro", preferences.skipOutroSeconds, endings, { if (it == 0) "Off" else "$it seconds" }, enabled) { value -> update { it.copy(skipOutroSeconds = value) } }
            BrinkSettingsSwitch("Resume rewind", "Rewind 5 seconds after a pause longer than 30 seconds", preferences.resumeRewind, enabled) { value -> update { it.copy(resumeRewind = value) } }
        } }
        item { BrinkShowDisplaySettingsSection(model, displayVersion, enabled, show.id, preferences.sortOrder) }
        item { BrinkShowAutoQueueSettingsSection(show.id, model, autoQueueVersion, enabled && followed) }
        item { BrinkSettingsSection("Display") {
            BrinkSettingsSwitch("Priority show", "Prefer this podcast in the Home carousel", preferences.priority, enabled) { value -> update { it.copy(priority = value) } }
        } }
        item {
            FilledTonalButton(onClick = {
                feedback(BrinkHaptic.Press)
                val accepted = BrinkLauncherShortcuts.requestPin(context, BrinkShortcutTarget.Show(show.id), show.title)
                Toast.makeText(context, if (accepted) "Confirm the show shortcut on your Home screen." else "Your launcher couldn't add this shortcut.", Toast.LENGTH_SHORT).show()
            }, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.AddToHomeScreen, null); Spacer(Modifier.width(8.dp)); Text("Add show to Home screen")
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = dismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) { Text("Done") }
        }
    }
}
