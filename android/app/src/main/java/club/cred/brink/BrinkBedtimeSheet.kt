@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.ui.res.stringResource

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Callback-only UI. The service owns clocks, chapter/episode boundaries, fade and shake handling. */
@Composable
internal fun BrinkBedtimeSheet(timer: BrinkSleepTimerState, settings: BrinkSleepSettings,
    hasEpisode: Boolean, hasChapters: Boolean, chaptersLoading: Boolean = false, enabled: Boolean = true,
    onStartMinutes: (Int) -> Unit, onStartEpisodes: (Int) -> Unit, onStartChapters: (Int) -> Unit,
    onAddMinutes: (Int) -> Unit, onRestart: () -> Unit, onCancel: () -> Unit,
    onSettingsChange: ((BrinkSleepSettings) -> BrinkSleepSettings) -> Unit, onDismiss: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    val context = LocalContext.current
    val hasShakeSensor = remember(context) {
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }
    var customMinutes by rememberSaveable { mutableIntStateOf(settings.customMinutes) }
    var episodes by rememberSaveable { mutableIntStateOf(settings.episodeCount) }
    var chapters by rememberSaveable { mutableIntStateOf(settings.chapterCount) }
    var showSetup by rememberSaveable { mutableStateOf(!timer.active) }
    val targetElapsed = remember(timer.generation, timer.deadlineMs) {
        SystemClock.elapsedRealtime() + (timer.deadlineMs - System.currentTimeMillis()).coerceIn(0, 24 * 60 * 60_000L)
    }
    val remaining by produceState((targetElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0), targetElapsed, timer.mode) {
        while (timer.mode == BrinkSleepMode.Time) {
            value = (targetElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0)
            delay(1000)
        }
    }
    val canStart = enabled && hasEpisode
    val canStartChapter = canStart && hasChapters && !chaptersLoading
    fun startMinutes(minutes: Int, dismiss: () -> Unit) { feedback(BrinkHaptic.Confirm); onStartMinutes(minutes); dismiss() }
    fun startEpisodes(count: Int, dismiss: () -> Unit) { feedback(BrinkHaptic.Confirm); onStartEpisodes(count); dismiss() }
    fun startChapters(count: Int, dismiss: () -> Unit) { feedback(BrinkHaptic.Confirm); onStartChapters(count); dismiss() }
    val artworkColors = MaterialTheme.colorScheme
    val darkColors = remember(artworkColors) {
        val accent = androidx.compose.ui.graphics.lerp(artworkColors.primary, androidx.compose.ui.graphics.Color.White, .35f)
        val container = androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.Color(0xFF303030), artworkColors.secondaryContainer, .18f)
        monochromeColors(true).copy(
            background = androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.Color.Black, artworkColors.background, .10f),
            surfaceContainerLow = androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.Color(0xFF171717), artworkColors.background, .10f),
            surfaceContainerHigh = androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.Color(0xFF282828), artworkColors.background, .10f),
            primary = accent, onPrimary = BrinkArtworkTones.ink(accent),
            secondaryContainer = container, onSecondaryContainer = androidx.compose.ui.graphics.Color.White)
    }
    MaterialTheme(colorScheme = darkColors) {
    BrinkPlaybackModalSheet(stringResource(R.string.brink_ui_bedtime_57f8d3), onDismiss) { dismiss ->
        if (timer.active) item { BrinkSettingsSection(stringResource(R.string.brink_ui_current_timer_9f9a34), stringResource(R.string.brink_ui_playback_stops_automatically_when_this_timer_finis_86567d)) {
            Column(Modifier.padding(16.dp)) {
            Text(when (timer.mode) {
                BrinkSleepMode.Time -> timestamp((remaining + 999) / 1000 * 1000)
                BrinkSleepMode.Episodes -> "In ${timer.remainingCount.coerceAtLeast(1)} ${if (timer.remainingCount == 1) "episode" else "episodes"}"
                BrinkSleepMode.Chapters -> "In ${timer.remainingCount.coerceAtLeast(1)} ${if (timer.remainingCount == 1) "chapter" else "chapters"}"
                BrinkSleepMode.Off -> ""
            }, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
            if (timer.mode == BrinkSleepMode.Time) {
                Text(stringResource(R.string.brink_ui_audio_fades_gently_during_the_final_five_seconds_95697e), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                BrinkBedtimeActionGroup(listOf(
                    BedtimeAction("+1 minute", enabled) { feedback(BrinkHaptic.Selection); onAddMinutes(1) },
                    BedtimeAction("+5 minutes", enabled) { feedback(BrinkHaptic.Selection); onAddMinutes(5) },
                ), Modifier.padding(top = 16.dp))
                BrinkBedtimeActionGroup(listOf(
                    BedtimeAction("End of episode", canStart) { startEpisodes(1, dismiss) },
                    BedtimeAction("End of chapter", canStartChapter) { startChapters(1, dismiss) },
                ), Modifier.padding(top = 8.dp))
            }
            BrinkBedtimeActionGroup(listOf(
                BedtimeAction("Restart", enabled && hasEpisode) { feedback(BrinkHaptic.Selection); onRestart() },
                BedtimeAction("Cancel timer", enabled) { feedback(BrinkHaptic.ToggleOff); onCancel(); dismiss() },
            ), Modifier.padding(top = 16.dp))
            }
            BrinkSettingsSwitch(stringResource(R.string.brink_ui_change_timer_0a3f68), stringResource(R.string.brink_ui_choose_a_new_duration_or_ending_5c0d38), showSetup, enabled) { showSetup = it }
        } }
        if (!timer.active || showSetup) {
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_duration_4fc52a), stringResource(R.string.brink_ui_choose_a_preset_or_set_a_custom_countdown_2cf2b8)) {
                BrinkBedtimeActionGroup(listOf(15, 30, 60).map { minutes ->
                    BedtimeAction(if (minutes == 60) "1 hour" else "$minutes min", canStart) { startMinutes(minutes, dismiss) }
                }, Modifier.padding(16.dp))
                BrinkBedtimeStepper("Custom duration", "$customMinutes ${if (customMinutes == 1) "minute" else "minutes"}",
                    canStart, customMinutes > 1, customMinutes < 240,
                    onDecrease = {
                        customMinutes = (customMinutes - if (customMinutes <= 5) 1 else 5).coerceAtLeast(1)
                        onSettingsChange { it.copy(customMinutes = customMinutes) }
                    }, onIncrease = {
                        customMinutes = (customMinutes + if (customMinutes < 5) 1 else 5).coerceAtMost(240)
                        onSettingsChange { it.copy(customMinutes = customMinutes) }
                    }, onStart = { onSettingsChange { it.copy(customMinutes = customMinutes) }; startMinutes(customMinutes, dismiss) })
            } }
            item { BrinkSettingsSection(stringResource(R.string.brink_ui_episode_chapter_endings_c43780), stringResource(R.string.brink_ui_stop_at_a_natural_break_instead_of_a_set_time_0dab1a)) {
                BrinkBedtimeStepper("End of episodes", "In $episodes ${if (episodes == 1) "episode" else "episodes"}",
                    canStart, episodes > 1, episodes < 240,
                    onDecrease = { episodes--; onSettingsChange { it.copy(episodeCount = episodes) } },
                    onIncrease = { episodes++; onSettingsChange { it.copy(episodeCount = episodes) } },
                    onStart = { startEpisodes(episodes, dismiss) })
                BrinkBedtimeStepper("End of chapters", "In $chapters ${if (chapters == 1) "chapter" else "chapters"}",
                    canStartChapter, chapters > 1, chapters < 240,
                    onDecrease = { chapters--; onSettingsChange { it.copy(chapterCount = chapters) } },
                    onIncrease = { chapters++; onSettingsChange { it.copy(chapterCount = chapters) } },
                    onStart = { startChapters(chapters, dismiss) })
                if (chaptersLoading || !hasChapters || !hasEpisode) Text(
                    if (!hasEpisode) "Choose an episode to start Bedtime." else if (chaptersLoading) "Loading chapters…"
                    else "Chapter timers are available when this episode has chapters.",
                    modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } }
        }
        item { BrinkSettingsSection(stringResource(R.string.brink_ui_restart_options_b11f88), stringResource(R.string.brink_ui_choose_how_bedtime_starts_again_5167d2)) {
            if (!timer.active && timer.lastMode != BrinkSleepMode.Off) {
                BrinkSettingsAction(stringResource(R.string.brink_ui_restart_previous_timer_b640e5), stringResource(R.string.brink_ui_use_your_last_bedtime_timer_f8b96a), Icons.Default.RestartAlt, canStart) {
                    feedback(BrinkHaptic.Confirm); onRestart(); dismiss()
                }
            }
            BrinkPlaybackSwitch("Auto restart", "Restart when you resume playback within one minute after Bedtime ends.",
                settings.autoRestart, enabled) { value -> onSettingsChange { it.copy(autoRestart = value) } }
            BrinkPlaybackSwitch("Shake to restart", if (hasShakeSensor) "Reset an active countdown to its original duration by shaking your phone."
                else "Shake restart is unavailable on this device.", settings.shakeToRestart,
                enabled && (hasShakeSensor || settings.shakeToRestart)) { value -> onSettingsChange { it.copy(shakeToRestart = value) } }
            if (!enabled) Text(stringResource(R.string.brink_ui_bedtime_controls_are_unavailable_while_your_librar_914b0a),
                modifier = Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } }
    }
    }
}

@Composable
private fun BrinkBedtimeStepper(title: String, value: String, enabled: Boolean, canDecrease: Boolean, canIncrease: Boolean,
    onDecrease: () -> Unit, onIncrease: () -> Unit, onStart: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        BrinkIconActionGroup(listOf(
            BrinkIconAction(Icons.Default.Remove, "Decrease $title", enabled && canDecrease) { feedback(BrinkHaptic.Selection); onDecrease() },
            BrinkIconAction(Icons.Default.PlayArrow, "Start $value Bedtime", enabled, onStart),
            BrinkIconAction(Icons.Default.Add, "Increase $title", enabled && canIncrease) { feedback(BrinkHaptic.Selection); onIncrease() },
        ), Modifier.width(144.dp))
    }
}

private data class BedtimeAction(val label: String, val enabled: Boolean, val onClick: () -> Unit)

@Composable
private fun BrinkBedtimeActionGroup(actions: List<BedtimeAction>, modifier: Modifier = Modifier) {
    val sources = remember(actions.size) { List(actions.size) { androidx.compose.foundation.interaction.MutableInteractionSource() } }
    ButtonGroup(modifier = modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }) {
        actions.forEachIndexed { index, action ->
            customItem(buttonGroupContent = {
                val shape = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShape
                    actions.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShape
                    else -> MaterialTheme.shapes.small
                }
                FilledTonalButton(onClick = action.onClick, enabled = action.enabled, interactionSource = sources[index],
                    shapes = ButtonDefaults.shapes(shape = shape, pressedShape = shape),
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).animateWidth(sources[index], 4.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 12.dp)) {
                    Text(brinkUiLabel(action.label), textAlign = TextAlign.Center)
                }
            }, menuContent = { menu -> DropdownMenuItem(text = { Text(brinkUiLabel(action.label)) }, enabled = action.enabled,
                onClick = { menu.dismiss(); action.onClick() }) })
        }
    }
}
