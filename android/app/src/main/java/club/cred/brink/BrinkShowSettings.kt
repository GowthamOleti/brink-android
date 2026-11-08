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
    if (settings) BrinkShowSettingsSheet(show, preferences, state.playbackSettings, state.showRetention[show.id] ?: BrinkRetentionOverrides(), model, notifications) { settings = false }
}

@Composable
private fun BrinkShowSettingsSheet(show: Show, preferences: BrinkShowPreferences, global: BrinkPlaybackSettings, retention: BrinkRetentionOverrides, model: BrinkViewModel,
    notifications: (Boolean) -> Unit, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    fun update(transform: (BrinkShowPreferences) -> BrinkShowPreferences) { model.updateShowPreferences(show.id, transform) }
    BrinkBottomSheet(show.title, onDismiss) {
        ShowPreferenceSwitch("Episode notifications", "Alert for new releases from this show", preferences.notifications, notifications)
        ShowPreferenceSwitch("Download new episodes", "Automatically save new releases. Older episodes are not downloaded when enabled.", preferences.autoDownload) { value ->
            update { it.copy(autoDownload = value) }
        }
        BrinkRetentionChoice("Automatic download limit", preferences.autoDownloadLimit, listOf<Int?>(null, 1, 2, 3, 5, 10),
            { if (it == null) "App default" else "$it episodes" }) { value -> update { it.copy(autoDownloadLimit = value) } }
        Text("Auto archive", style = MaterialTheme.typography.titleLarge)
        BrinkRetentionChoice("Played episodes", retention.played, listOf<BrinkArchivePlayed?>(null) + BrinkArchivePlayed.entries,
            { it?.let(::brinkPlayedRetentionLabel) ?: "App default" }) { value -> model.updateShowRetention(show.id) { it.copy(played = value) } }
        BrinkRetentionChoice("Inactive episodes", retention.inactive, listOf<BrinkArchiveInactive?>(null) + BrinkArchiveInactive.entries,
            { it?.let(::brinkInactiveRetentionLabel) ?: "App default" }) { value -> model.updateShowRetention(show.id) { it.copy(inactive = value) } }
        BrinkRetentionChoice("Keep latest episodes", retention.episodeLimit, listOf(0, 1, 2, 5, 10),
            { if (it == 0) "No limit" else "$it episodes" }) { value -> model.updateShowRetention(show.id) { it.copy(episodeLimit = value) } }
        Text("Automatic archive keeps the current episode, Up Next and bookmarks. Restored episodes are protected from the episode limit.", style = MaterialTheme.typography.bodySmall)
        ShowPreferenceSwitch("Priority show", "Prefer this show in the Home carousel", preferences.priority) { value ->
            update { it.copy(priority = value) }
        }
        ShowPreferenceSwitch("Show played episodes", "Include completed episodes in this show's list", preferences.includeCompleted) { value -> update { it.copy(includeCompleted = value) } }
        ShowPreferenceChoice("Episode order", preferences.sortOrder, BrinkShowSortOrder.entries,
            { if (it == BrinkShowSortOrder.Newest) "Newest first" else "Oldest first" }) { value -> update { it.copy(sortOrder = value) } }
        HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
        Text("Playback", style = MaterialTheme.typography.titleLarge)
        ShowPreferenceSwitch("Custom playback settings", "Override app speed and audio effects for this show", preferences.customPlayback) { value -> update { it.copy(customPlayback = value) } }
        if (preferences.customPlayback) {
            ShowPreferenceChoice("Playback speed", preferences.speed, (5..50).map { it / 10f }, ::brinkPlaybackSpeedLabel) { value -> update { it.copy(speed = value) } }
            ShowPreferenceChoice("Trim silence", preferences.effectiveTrimMode, BrinkTrimMode.entries, ::brinkTrimModeLabel) { value ->
                update { it.copy(trimMode = value, skipSilence = value != BrinkTrimMode.Off) }
            }
            ShowPreferenceSwitch("Voice boost", "Make quiet voices easier to hear", preferences.volumeBoost) { value -> update { it.copy(volumeBoost = value) } }
        }
        ShowPreferenceSwitch("Custom skip intervals", "Override the app's skip controls for this show", preferences.hasCustomSkipIntervals) { value ->
            update { it.copy(customSkipIntervals = value,
                skipBackSeconds = if (value) global.skipBackSeconds else 30,
                skipForwardSeconds = if (value) global.skipForwardSeconds else 30) }
        }
        if (preferences.hasCustomSkipIntervals) {
            val intervals = listOf(5, 10, 15, 20, 30, 45, 60, 90, 120)
            ShowPreferenceChoice("Skip back", preferences.skipBackSeconds, intervals, { "$it seconds" }) { value -> update { it.copy(skipBackSeconds = value, customSkipIntervals = true) } }
            ShowPreferenceChoice("Skip forward", preferences.skipForwardSeconds, intervals, { "$it seconds" }) { value -> update { it.copy(skipForwardSeconds = value, customSkipIntervals = true) } }
        } else Text("App defaults · back ${global.skipBackSeconds}s, forward ${global.skipForwardSeconds}s", style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        val endings = listOf(0, 15, 30, 45, 60, 90, 120, 180, 300, 600)
        ShowPreferenceChoice("Skip intro", preferences.skipIntroSeconds, endings, { if (it == 0) "Off" else "$it seconds" }) { value -> update { it.copy(skipIntroSeconds = value) } }
        ShowPreferenceChoice("Skip outro", preferences.skipOutroSeconds, endings, { if (it == 0) "Off" else "$it seconds" }) { value -> update { it.copy(skipOutroSeconds = value) } }
        ShowPreferenceSwitch("Resume rewind", "Rewind 5 seconds after a pause longer than 30 seconds", preferences.resumeRewind) { value -> update { it.copy(resumeRewind = value) } }
        Spacer(Modifier.height(16.dp))
    }
}

@Composable
private fun ShowPreferenceSwitch(title: String, subtitle: String, checked: Boolean, change: (Boolean) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(content = { Text(title) }, supportingContent = { Text(subtitle) },
        onClick = { feedback(if (checked) BrinkHaptic.ToggleOff else BrinkHaptic.ToggleOn); change(!checked) },
        trailingContent = { Switch(checked, { value -> feedback(if (value) BrinkHaptic.ToggleOn else BrinkHaptic.ToggleOff); change(value) }) },
        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
}

@Composable
private fun <T> ShowPreferenceChoice(title: String, selected: T, options: List<T>, label: (T) -> String, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val feedback = LocalBrinkFeedback.current
    Box {
        ListItem(onClick = { feedback(BrinkHaptic.Press); expanded = true },
            content = { Text(title) }, trailingContent = { Text(label(selected), color = MaterialTheme.colorScheme.onSurfaceVariant) },
            colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
        DropdownMenu(expanded, onDismissRequest = { expanded = false }) {
            options.forEach { option -> DropdownMenuItem(text = { Text(label(option)) },
                trailingIcon = { if (selected == option) Icon(Icons.Default.Check, null) },
                onClick = { feedback(BrinkHaptic.Selection); select(option); expanded = false }) }
        }
    }
}
