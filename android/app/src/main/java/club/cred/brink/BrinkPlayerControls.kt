@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** One native expressive group: a press expands its button and compresses its neighbours. */
@Composable
internal fun BrinkPlayerControls(state: BrinkState, model: BrinkViewModel, compact: Boolean = false) {
    val feedback = LocalBrinkFeedback.current
    val interactions = remember { List(5) { MutableInteractionSource() } }
    var episodeActionsRequest by remember { mutableIntStateOf(0) }
    var speedMenu by rememberSaveable { mutableStateOf(false) }
    var sleepMenu by rememberSaveable { mutableStateOf(false) }
    var effectsShowId by rememberSaveable { mutableStateOf<String?>(null) }
    var effectsShowTitle by rememberSaveable { mutableStateOf<String?>(null) }
    val labels = listOf("Playback settings, speed ${state.speed} times", "Back ${state.skipBackSeconds} seconds",
        if (state.playing) "Pause" else "Play", "Forward ${state.skipForwardSeconds} seconds",
        if (state.sleepTimer.active) "Sleep timer active" else "Sleep timer")
    val actions: List<() -> Unit> = listOf(
        { feedback(BrinkHaptic.Press); effectsShowId = state.current?.showId; effectsShowTitle = state.current?.showTitle; speedMenu = true },
        { feedback(BrinkHaptic.Press); model.skip(-state.skipBackSeconds) },
        { feedback(BrinkHaptic.Press); model.togglePlayback() },
        { feedback(BrinkHaptic.Press); model.skip(state.skipForwardSeconds) },
        { feedback(BrinkHaptic.Press); sleepMenu = true })
    ButtonGroup(modifier = Modifier.fillMaxWidth().padding(top = if (compact) 8.dp else 16.dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
        horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        repeat(5) { index ->
            customItem(buttonGroupContent = {
                val interaction = interactions[index]
                Box(Modifier.weight(if (index == 2) 1.5f else 1f).animateWidth(interaction, 4.dp)) {
                    val buttonHeight = if (index == 2) { if (compact) 64.dp else 80.dp } else { if (compact) 48.dp else 56.dp }
                    val buttonModifier = Modifier.fillMaxWidth().height(buttonHeight)
                        .semantics { contentDescription = labels[index] }
                    val enabled = index == 0 || index == 4 || state.connected
                    val content: @Composable () -> Unit = {
                        when (index) {
                            0 -> Text("${state.speed}×", style = MaterialTheme.typography.labelLarge)
                            1 -> if (state.skipBackSeconds == 30) Icon(Icons.Default.Replay30, null, Modifier.size(28.dp)) else Text("${state.skipBackSeconds}s")
                            2 -> if (state.buffering) BrinkControlLoadingIndicator(MaterialTheme.colorScheme.onPrimary, size = if (compact) 32.dp else 40.dp)
                                else Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, null, Modifier.size(40.dp))
                            3 -> if (state.skipForwardSeconds == 30) Icon(Icons.Default.Forward30, null, Modifier.size(28.dp)) else Text("${state.skipForwardSeconds}s")
                            4 -> Icon(if (state.sleepTimer.active) Icons.Default.Bedtime else Icons.Default.BedtimeOff, null, Modifier.size(24.dp))
                        }
                    }
                    if (index == 2) {
                        val pressed by interaction.collectIsPressedAsState()
                        val playPauseShape = rememberBrinkPlayPauseShape(playing = state.playing, pressed = pressed, height = buttonHeight)
                        FilledIconButton(onClick = actions[index], enabled = enabled,
                        modifier = buttonModifier, interactionSource = interaction,
                        shapes = IconButtonDefaults.shapes(shape = playPauseShape, pressedShape = playPauseShape),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary), content = content)
                    }
                    else if (index == 3) BrinkPlayerMenuAnchor(state, model, episodeActionsRequest) { anchor ->
                        FilledTonalIconButton(onClick = actions[index], enabled = enabled,
                            modifier = buttonModifier.then(anchor), interactionSource = interaction, shapes = IconButtonDefaults.shapes(),
                            colors = IconButtonDefaults.filledTonalIconButtonColors(
                                containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer), content = content)
                    }
                    else FilledTonalIconButton(onClick = actions[index], enabled = enabled,
                        modifier = buttonModifier, interactionSource = interaction, shapes = IconButtonDefaults.shapes(),
                        colors = IconButtonDefaults.filledTonalIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer, contentColor = MaterialTheme.colorScheme.onPrimaryContainer), content = content)

                }
            }, menuContent = { menu ->
                DropdownMenuItem(text = { Text(labels[index]) }, onClick = { menu.dismiss(); actions[index]() },
                    enabled = index == 0 || index == 4 || state.connected)
                if (index == 3) DropdownMenuItem(text = { Text("Episode actions") }, enabled = state.connected && state.current != null,
                    onClick = { menu.dismiss(); episodeActionsRequest++ })
            })
        }
    }
    if (speedMenu) BrinkPlaybackSettingsSheet(global = state.playbackSettings,
        showId = effectsShowId, showTitle = effectsShowTitle,
        showPreferences = effectsShowId?.let { state.showPreferences[it] ?: BrinkShowPreferences() },
        enabled = state.loaded && !state.restoring && !state.loadFailed,
        onApply = model::applyPlaybackSettings, onDismiss = { speedMenu = false })
    if (sleepMenu) {
        val episode = state.current
        BrinkBedtimeSheet(timer = state.sleepTimer, settings = state.sleepSettings,
            hasEpisode = episode != null, hasChapters = episode?.let { hasPlayerChapters(it, state) } == true,
            chaptersLoading = episode != null && state.chaptersEpisodeId == episode.id && state.chaptersLoading,
            enabled = state.loaded && !state.restoring && !state.loadFailed,
            onStartMinutes = model::startSleepMinutes, onStartEpisodes = model::startSleepEpisodes,
            onStartChapters = model::startSleepChapters, onAddMinutes = model::addSleepMinutes,
            onRestart = model::restartSleepTimer, onCancel = model::cancelSleepTimer,
            onSettingsChange = model::updateSleepSettings, onDismiss = { sleepMenu = false })
    }
}
