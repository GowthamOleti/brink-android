@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.core.content.ContextCompat
import kotlinx.coroutines.launch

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
    // One group morphs between [Follow | Play] and [Following | Alerts | Settings | Priority]. Every width derives from a
    // single progress value so the row keeps the same 48dp height and total width as BrinkIconActionGroup throughout.
    val transition = updateTransition(followed, label = "Show follow controls")
    val progress by transition.animateFloat({ MaterialTheme.motionScheme.defaultSpatialSpec<Float>() }, label = "Follow morph") { if (it) 1f else 0f }
    val p = progress.coerceIn(0f, 1f)
    val gap = 2.dp
    val unit = (FollowGroupWidth - gap * 3) / 4
    val canPlay = state.connected && show.episodes.isNotEmpty()
    val playLatest = { feedback(BrinkHaptic.Press); show.episodes.firstOrNull()?.let(play); Unit }
    val toggleFollow = { feedback(BrinkHaptic.Confirm); model.follow(show.id) }
    val composePlay = !transition.currentState || !transition.targetState
    val composeFollowed = transition.currentState || transition.targetState
    val followedActions = listOf(
        BrinkIconAction(if (preferences.notifications) Icons.Default.NotificationsActive else Icons.Default.NotificationsNone,
            if (preferences.notifications) "Turn off episode alerts" else "Turn on episode alerts") { feedback(BrinkHaptic.Selection); notifications(!preferences.notifications) },
        BrinkIconAction(Icons.Default.Settings, "Show settings") { feedback(BrinkHaptic.Press); settings = true },
        BrinkIconAction(if (preferences.priority) Icons.Default.Star else Icons.Default.StarBorder,
            if (preferences.priority) "Remove priority" else "Make this a priority show") { feedback(BrinkHaptic.Selection); model.toggleShowPriority(show.id) })
    // A plain Row with connected shapes: ButtonGroup's overflow measuring rejects slots whose widths animate.
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.width(FollowGroupWidth).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            FilledTonalButton(onClick = toggleFollow,
                modifier = Modifier.width(lerp(unit * 3 + gap * 2, unit, p)).fillMaxHeight(),
                contentPadding = PaddingValues(horizontal = 12.dp),
                shapes = ButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                    pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape)) {
                Crossfade(followed, animationSpec = effects, label = "Follow icon") { isFollowed ->
                    Icon(if (isFollowed) Icons.Default.Check else Icons.Default.Add,
                        if (isFollowed) "Following. Unfollow ${show.title}" else null)
                }
                AnimatedVisibility(!followed, enter = fadeIn(effects) + expandHorizontally(spatial, Alignment.Start),
                    exit = fadeOut(effects) + shrinkHorizontally(spatial, Alignment.Start)) {
                    Row { Spacer(Modifier.width(8.dp)); Text("Follow", maxLines = 1, softWrap = false) }
                }
            }
            if (composeFollowed) followedActions.forEachIndexed { index, action ->
                val last = index == followedActions.lastIndex
                // Later buttons arrive slightly after earlier ones so the row fills in left to right.
                val reveal = ((p - index * .12f) / (1f - followedActions.lastIndex * .12f)).coerceIn(0f, 1f)
                FollowMorphSlot(width = (unit + gap) * p, gap = gap * p, alpha = reveal) {
                    FilledTonalIconButton(onClick = action.onClick, enabled = action.enabled,
                        shapes = IconButtonDefaults.shapes(
                            shape = if (last) ButtonGroupDefaults.connectedTrailingButtonShape else MaterialTheme.shapes.small,
                            pressedShape = if (last) ButtonGroupDefaults.connectedTrailingButtonPressShape else MaterialTheme.shapes.small),
                        modifier = Modifier.fillMaxSize()) {
                        Icon(action.icon, action.label)
                    }
                }
            }
            if (composePlay) FollowMorphSlot(width = (unit + gap) * (1f - p), gap = gap * (1f - p), alpha = (1f - p * 1.6f).coerceIn(0f, 1f)) {
                FilledTonalIconButton(onClick = playLatest, enabled = canPlay, modifier = Modifier.fillMaxSize(),
                    shapes = IconButtonDefaults.shapes(shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                        pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape)) {
                    Icon(Icons.Default.PlayArrow, "Play latest")
                }
            }
        }
    }
    if (settings) BrinkShowSettingsSheet(show, preferences, state.playbackSettings, state.showRetention[show.id] ?: BrinkRetentionOverrides(), model, notifications,
        enabled = state.loaded && !state.restoring && !state.bulkWorking && !state.loadFailed,
        displayVersion = state.showDisplayVersion, autoQueueVersion = state.autoQueueVersion, followed = show.id in state.followed,
        smartPlaylists = state.smartPlaylists, followedShows = state.followed) { settings = false }
}

/** Matches BrinkIconActionGroup's four-button width so following never changes the row's footprint. */
private val FollowGroupWidth = (4 * 56).dp

/** A connected-group slot whose width, leading gap and opacity are driven by the follow morph. */
@Composable
private fun FollowMorphSlot(width: Dp, gap: Dp, alpha: Float, content: @Composable () -> Unit) {
    Box(Modifier.width(width).fillMaxHeight().clipToBounds().padding(start = gap).alpha(alpha), contentAlignment = Alignment.CenterStart) { content() }
}

@Composable
private fun BrinkShowSettingsSheet(show: Show, preferences: BrinkShowPreferences, global: BrinkPlaybackSettings, retention: BrinkRetentionOverrides, model: BrinkViewModel,
    notifications: (Boolean) -> Unit, enabled: Boolean, displayVersion: Long, autoQueueVersion: Long, followed: Boolean,
    smartPlaylists: List<BrinkSmartPlaylist>, followedShows: Set<String>, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    fun update(transform: (BrinkShowPreferences) -> BrinkShowPreferences) { model.updateShowPreferences(show.id, transform) }
    // The caller passes the two fields this sheet reads; a second whole-state collector here
    // recomposed the sheet on every emission.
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
        if (smartPlaylists.isNotEmpty()) item { BrinkSettingsSection("Smart playlists", "Choose which smart playlists include episodes from this show.") {
            smartPlaylists.forEach { playlist ->
                val membership = BrinkSmartPlaylistMembership.of(playlist.rules, show.id)
                BrinkSettingsSwitch(playlist.name, when (membership) {
                    BrinkSmartPlaylistMembership.Folder -> "Uses a folder. Edit the playlist to change its shows."
                    BrinkSmartPlaylistMembership.AllShows -> "Includes all followed shows"
                    else -> "Selected shows"
                }, membership.included, enabled && membership != BrinkSmartPlaylistMembership.Folder) { include ->
                    model.saveSmartPlaylist(playlist.id, playlist.name,
                        BrinkSmartPlaylistMembership.toggle(playlist.rules, show.id, include, followedShows))
                }
            }
        } }
        item { BrinkSettingsSection("Display") {
            BrinkSettingsSwitch("Priority show", "Prefer this podcast in the Home carousel", preferences.priority, enabled) { value -> update { it.copy(priority = value) } }
        } }
        item {
            val pinScope = rememberCoroutineScope()
            var pinning by remember { mutableStateOf(false) }
            FilledTonalButton(onClick = {
                feedback(BrinkHaptic.Press)
                pinning = true
                pinScope.launch {
                    val accepted = BrinkLauncherShortcuts.requestShowPin(context, show)
                    pinning = false
                    Toast.makeText(context, if (accepted) "Confirm the show shortcut on your Home screen." else "Your launcher couldn't add this shortcut.", Toast.LENGTH_SHORT).show()
                }
            }, enabled = enabled && !pinning, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) {
                Icon(Icons.Default.AddToHomeScreen, null); Spacer(Modifier.width(8.dp)); Text("Add show to Home screen")
            }
            Spacer(Modifier.height(8.dp))
            Button(onClick = dismiss, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp), shapes = ButtonDefaults.shapes()) { Text("Done") }
        }
    }
}
