@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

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
    BrinkPlaybackModalSheet("Bedtime", onDismiss) { dismiss ->
        if (timer.active) item {
            Text(when (timer.mode) {
                BrinkSleepMode.Time -> timestamp((remaining + 999) / 1000 * 1000)
                BrinkSleepMode.Episodes -> "In ${timer.remainingCount.coerceAtLeast(1)} ${if (timer.remainingCount == 1) "episode" else "episodes"}"
                BrinkSleepMode.Chapters -> "In ${timer.remainingCount.coerceAtLeast(1)} ${if (timer.remainingCount == 1) "chapter" else "chapters"}"
                BrinkSleepMode.Off -> ""
            }, style = MaterialTheme.typography.headlineLarge, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp))
            if (timer.mode == BrinkSleepMode.Time) {
                Text("Audio fades gently during the final five seconds.", style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
                ButtonGroup(modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    clickableItem(onClick = { feedback(BrinkHaptic.Selection); onAddMinutes(1) }, label = "+1 minute", enabled = enabled, weight = 1f)
                    clickableItem(onClick = { feedback(BrinkHaptic.Selection); onAddMinutes(5) }, label = "+5 minutes", enabled = enabled, weight = 1f)
                }
                ButtonGroup(modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    clickableItem(onClick = { startEpisodes(1, dismiss) }, label = "End of episode", enabled = canStart, weight = 1f)
                    clickableItem(onClick = { startChapters(1, dismiss) }, label = "End of chapter", enabled = canStartChapter, weight = 1f)
                }
            }
            ButtonGroup(modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                clickableItem(onClick = { feedback(BrinkHaptic.Selection); onRestart() }, label = "Restart", icon = { Icon(Icons.Default.RestartAlt, null) }, enabled = enabled && hasEpisode, weight = 1f)
                clickableItem(onClick = { feedback(BrinkHaptic.ToggleOff); onCancel(); dismiss() }, label = "Cancel timer", icon = { Icon(Icons.Default.Close, null) }, enabled = enabled, weight = 1f)
            }
            TextButton(onClick = { feedback(BrinkHaptic.Press); showSetup = !showSetup }, modifier = Modifier.fillMaxWidth()) {
                Text(if (showSetup) "Keep current timer" else "Change timer")
            }
        }
        if (!timer.active || showSetup) {
            item {
                Text("Stop after", style = MaterialTheme.typography.titleMedium)
                ButtonGroup(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                    overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) }, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(15, 30, 60).forEach { minutes -> clickableItem(onClick = { startMinutes(minutes, dismiss) },
                        label = if (minutes == 60) "1 hour" else "$minutes min", enabled = canStart, weight = 1f) }
                }
            }
            item {
                BrinkBedtimeStepper("Custom duration", "$customMinutes ${if (customMinutes == 1) "minute" else "minutes"}",
                    canStart, customMinutes > 1, customMinutes < 240,
                    onDecrease = {
                        customMinutes = (customMinutes - if (customMinutes <= 5) 1 else 5).coerceAtLeast(1)
                        onSettingsChange { it.copy(customMinutes = customMinutes) }
                    }, onIncrease = {
                        customMinutes = (customMinutes + if (customMinutes < 5) 1 else 5).coerceAtMost(240)
                        onSettingsChange { it.copy(customMinutes = customMinutes) }
                    }, onStart = { onSettingsChange { it.copy(customMinutes = customMinutes) }; startMinutes(customMinutes, dismiss) })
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
                if (chaptersLoading) Text("Loading chapters…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                else if (!hasChapters) Text("Chapter timers are available when this episode has chapters.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (!hasEpisode) Text("Choose an episode to start Bedtime.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (!timer.active && timer.lastMode != BrinkSleepMode.Off) item {
            FilledTonalButton(onClick = { feedback(BrinkHaptic.Confirm); onRestart(); dismiss() }, enabled = canStart,
                shapes = ButtonDefaults.shapes(), modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) {
                Icon(Icons.Default.RestartAlt, null); Spacer(Modifier.width(8.dp)); Text("Restart previous timer")
            }
        }
        item {
            HorizontalDivider(Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = .35f))
            Text("Bedtime settings", style = MaterialTheme.typography.titleMedium)
            BrinkPlaybackSwitch("Auto restart", "Restart when you resume playback within one minute after Bedtime ends.",
                settings.autoRestart, enabled) { value -> onSettingsChange { it.copy(autoRestart = value) } }
            BrinkPlaybackSwitch("Shake to restart", if (hasShakeSensor) "Reset an active countdown to its original duration by shaking your phone."
                else "Shake restart is unavailable on this device.", settings.shakeToRestart,
                enabled && (hasShakeSensor || settings.shakeToRestart)) { value -> onSettingsChange { it.copy(shakeToRestart = value) } }
            if (!enabled) Text("Bedtime controls are unavailable while your library is loading or restoring.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun BrinkBedtimeStepper(title: String, value: String, enabled: Boolean, canDecrease: Boolean, canIncrease: Boolean,
    onDecrease: () -> Unit, onIncrease: () -> Unit, onStart: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    ListItem(content = { Text(title) }, supportingContent = { Text(value) }, onClick = onStart, enabled = enabled,
        trailingContent = { BrinkIconActionGroup(listOf(
            BrinkIconAction(Icons.Default.Remove, "Decrease $title", enabled && canDecrease) { feedback(BrinkHaptic.Selection); onDecrease() },
            BrinkIconAction(Icons.Default.PlayArrow, "Start $value Bedtime", enabled, onStart),
            BrinkIconAction(Icons.Default.Add, "Increase $title", enabled && canIncrease) { feedback(BrinkHaptic.Selection); onIncrease() },
        )) }, colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerLow))
}
