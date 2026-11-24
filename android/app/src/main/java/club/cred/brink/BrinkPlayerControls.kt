@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

internal enum class BrinkPlayerButton {
    Close, Notes, Queue, Output, More,
    Back, Play, Forward,
    Like, Speed, Bookmark, Sleep, Share, Transcript,
}

internal object BrinkPlayerButtonLayout {
    val top = listOf(BrinkPlayerButton.Close, BrinkPlayerButton.Notes, BrinkPlayerButton.Queue, BrinkPlayerButton.Output, BrinkPlayerButton.More)
    val transport = listOf(BrinkPlayerButton.Back, BrinkPlayerButton.Play, BrinkPlayerButton.Forward)
    private val shortcuts = listOf(BrinkPlayerButton.Like, BrinkPlayerButton.Speed, BrinkPlayerButton.Bookmark, BrinkPlayerButton.Sleep, BrinkPlayerButton.Share, BrinkPlayerButton.Transcript)

    fun availableShortcuts(transcript: Boolean, share: Boolean = true) = shortcuts.filter {
        when (it) {
            BrinkPlayerButton.Transcript -> transcript
            BrinkPlayerButton.Share -> share
            else -> true
        }
    }

    fun extraArtworkTopSpacing(compact: Boolean, video: Boolean) = if (compact || video) 8 else 0
}

internal data class BrinkPlayerButtonPalette(val fill: Color, val ink: Color)

internal fun brinkPlayerButtonPalette(playAccent: Color, surface: Color): BrinkPlayerButtonPalette {
    val fill = lerp(surface, playAccent, .32f)
    return BrinkPlayerButtonPalette(fill, BrinkArtworkTones.ink(fill))
}

internal data class BrinkTransportSizing(val widthDp: Int, val heightDp: Int, val skipGlyphDp: Int, val playGlyphDp: Int) {
    val playWeight = 1.42f
    val skipWidthDp get() = (widthDp - 4) / (2 + playWeight)
    val playWidthDp get() = skipWidthDp * playWeight
}

internal fun brinkTransportSizing(compact: Boolean) =
    if (compact) BrinkTransportSizing(226, 56, 33, 36) else BrinkTransportSizing(276, 70, 35, 44)

internal data class BrinkPlayerVerticalSpacing(val artworkTrimDp: Int, val titleGapDp: Int)

internal fun brinkPlayerVerticalSpacing(compact: Boolean, video: Boolean): BrinkPlayerVerticalSpacing =
    BrinkPlayerVerticalSpacing(artworkTrimDp = if (compact || video) 0 else 8, titleGapDp = 8)

internal enum class BrinkPlayerGroupPosition { Only, Leading, Middle, Trailing }
internal fun brinkPlayerGroupPosition(index: Int, count: Int) = when {
    count == 1 -> BrinkPlayerGroupPosition.Only
    index == 0 -> BrinkPlayerGroupPosition.Leading
    index == count - 1 -> BrinkPlayerGroupPosition.Trailing
    else -> BrinkPlayerGroupPosition.Middle
}

@Composable
internal fun brinkPlayerGroupShapes(index: Int, count: Int): Pair<androidx.compose.ui.graphics.Shape, androidx.compose.ui.graphics.Shape> =
    when (brinkPlayerGroupPosition(index, count)) {
        BrinkPlayerGroupPosition.Only -> MaterialTheme.shapes.extraLarge to MaterialTheme.shapes.large
        BrinkPlayerGroupPosition.Leading -> ButtonGroupDefaults.connectedLeadingButtonShape to ButtonGroupDefaults.connectedLeadingButtonPressShape
        BrinkPlayerGroupPosition.Middle -> MaterialTheme.shapes.small to MaterialTheme.shapes.extraSmall
        BrinkPlayerGroupPosition.Trailing -> ButtonGroupDefaults.connectedTrailingButtonShape to ButtonGroupDefaults.connectedTrailingButtonPressShape
    }

@Composable
internal fun BrinkPlayerControls(state: BrinkState, model: BrinkViewModel, compact: Boolean = false,
    openEpisodeActions: Boolean, onEpisodeActionsRequestConsumed: () -> Unit,
    scrubber: @Composable () -> Unit,
    shortcuts: @Composable (openSpeed: () -> Unit, openSleep: () -> Unit) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val playInteraction = remember { MutableInteractionSource() }
    var speedMenu by rememberSaveable { mutableStateOf(false) }
    var sleepMenu by rememberSaveable { mutableStateOf(false) }
    var effectsShowId by rememberSaveable { mutableStateOf<String?>(null) }
    var effectsShowTitle by rememberSaveable { mutableStateOf<String?>(null) }
    val tones = brinkPlayerButtonPalette(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.background)
    val secondaryColors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = tones.fill, contentColor = tones.ink)
    val sizing = brinkTransportSizing(compact)
    val labelFor: (BrinkPlayerButton) -> String = { button ->
        when (button) {
            BrinkPlayerButton.Back -> "Back ${state.skipBackSeconds} seconds"
            BrinkPlayerButton.Forward -> "Forward ${state.skipForwardSeconds} seconds"
            else -> if (state.playing) "Pause" else "Play"
        }
    }
    val perform: (BrinkPlayerButton) -> Unit = { button ->
        feedback(BrinkHaptic.Press)
        when (button) {
            BrinkPlayerButton.Back -> model.skip(-state.skipBackSeconds)
            BrinkPlayerButton.Forward -> model.skip(state.skipForwardSeconds)
            else -> model.togglePlayback()
        }
    }
    val sources = remember { List(2) { MutableInteractionSource() } }
    shortcuts(
        { effectsShowId = state.current?.showId; effectsShowTitle = state.current?.showTitle; speedMenu = true },
        { sleepMenu = true },
    )
    scrubber()
    Box(Modifier.fillMaxWidth().padding(top = if (compact) 3.dp else 8.dp), contentAlignment = Alignment.Center) {
        ButtonGroup(modifier = Modifier.widthIn(max = sizing.widthDp.dp).fillMaxWidth(),
            overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
            horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.CenterVertically) {
            BrinkPlayerButtonLayout.transport.forEachIndexed { index, button ->
                customItem(buttonGroupContent = {
                    val label = labelFor(button)
                    val (shape, pressedShape) = brinkPlayerGroupShapes(index, BrinkPlayerButtonLayout.transport.size)
                    val playingButton = button == BrinkPlayerButton.Play
                    val interaction = if (playingButton) playInteraction else sources[if (index == 0) 0 else 1]
                    val buttonModifier = Modifier.fillMaxWidth().height(sizing.heightDp.dp).semantics { contentDescription = label }
                    val shapes = IconButtonDefaults.shapes(shape = shape, pressedShape = pressedShape)
                    Box(Modifier.weight(if (playingButton) sizing.playWeight else 1f).animateWidth(interaction, 4.dp)) {
                        if (playingButton) FilledIconButton(onClick = { perform(button) }, enabled = state.connected,
                            modifier = buttonModifier, interactionSource = interaction, shapes = shapes,
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary)) {
                            if (state.buffering) BrinkControlLoadingIndicator(MaterialTheme.colorScheme.onPrimary, size = if (compact) 28.dp else 36.dp)
                            else Icon(if (state.playing) Icons.Default.Pause else Icons.Default.PlayArrow, null,
                                Modifier.size(sizing.playGlyphDp.dp))
                        } else {
                            val forward = button == BrinkPlayerButton.Forward
                            val seconds = if (forward) state.skipForwardSeconds else state.skipBackSeconds
                            val skip: @Composable (Modifier) -> Unit = { anchor ->
                                FilledTonalIconButton(onClick = { perform(button) }, enabled = state.connected,
                                    modifier = buttonModifier.then(anchor), interactionSource = interaction, shapes = shapes, colors = secondaryColors) {
                                    when (seconds) {
                                        30 -> Icon(if (forward) Icons.Default.Forward30 else Icons.Default.Replay30, null, Modifier.size(sizing.skipGlyphDp.dp))
                                        10 -> Icon(if (forward) Icons.Default.Forward10 else Icons.Default.Replay10, null, Modifier.size(sizing.skipGlyphDp.dp))
                                        5 -> Icon(if (forward) Icons.Default.Forward5 else Icons.Default.Replay5, null, Modifier.size(sizing.skipGlyphDp.dp))
                                        else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Icon(if (forward) Icons.Default.Forward else Icons.Default.Replay, null, Modifier.size((sizing.skipGlyphDp - 10).dp))
                                            Text("${seconds}s", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                        }
                                    }
                                }
                            }
                            if (forward) BrinkPlayerMenuAnchor(state, model, openEpisodeActions, onEpisodeActionsRequestConsumed, skip)
                            else skip(Modifier)
                        }
                    }
                }, menuContent = { menu ->
                    DropdownMenuItem(text = { Text(labelFor(button)) }, enabled = state.connected, onClick = {
                        menu.dismiss(); perform(button)
                    })
                })
            }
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
