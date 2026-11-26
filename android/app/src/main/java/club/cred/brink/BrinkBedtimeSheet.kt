@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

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
    var mode by rememberSaveable {
        mutableStateOf(if (timer.active) timer.mode else BrinkSleepMode.Time)
    }
    var minutes by rememberSaveable {
        val remaining = (timer.deadlineMs - System.currentTimeMillis()).coerceIn(0, 240 * 60_000L)
        mutableIntStateOf(if (timer.mode == BrinkSleepMode.Time) ((remaining + 59_999) / 60_000).toInt().coerceAtLeast(1) else settings.customMinutes)
    }
    var editedCustomMinutes by rememberSaveable { mutableStateOf(false) }
    var episodes by rememberSaveable {
        mutableIntStateOf(if (timer.mode == BrinkSleepMode.Episodes) timer.remainingCount else settings.episodeCount)
    }
    var chapters by rememberSaveable {
        mutableIntStateOf(if (timer.mode == BrinkSleepMode.Chapters) timer.remainingCount else settings.chapterCount)
    }
    var showOptions by rememberSaveable { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    val canEdit = enabled && !submitting
    val canStart = canEdit && hasEpisode
    val canStartChapter = canStart && hasChapters && !chaptersLoading
    val modes = listOf(BrinkSleepMode.Time, BrinkSleepMode.Episodes, BrinkSleepMode.Chapters)
    val restartMode = if (timer.active) timer.mode else timer.lastMode

    MaterialTheme(colorScheme = brinkPlayerSettingsColors(useArtwork = true)) {
        BrinkPlaybackModalSheet(
            stringResource(R.string.brink_ui_bedtime_57f8d3),
            onDismiss,
            centeredTitle = true,
            itemSpacing = BrinkSpacing.large,
            floatingActions = { dismiss ->
                BrinkBedtimeControls(
                    timer,
                    canStart && (mode != BrinkSleepMode.Chapters || canStartChapter),
                    canEdit,
                    onStart = start@{
                        if (submitting) return@start
                        submitting = true
                        feedback(BrinkHaptic.Confirm)
                        when (mode) {
                            BrinkSleepMode.Time -> {
                                if (editedCustomMinutes && settings.customMinutes != minutes) {
                                    val duration = minutes
                                    onSettingsChange { it.copy(customMinutes = duration) }
                                }
                                onStartMinutes(minutes)
                            }
                            BrinkSleepMode.Episodes -> onStartEpisodes(episodes)
                            BrinkSleepMode.Chapters -> onStartChapters(chapters)
                            BrinkSleepMode.Off -> Unit
                        }
                        dismiss()
                    },
                    onExtend = { feedback(BrinkHaptic.Selection); onAddMinutes(it) },
                    onStop = stop@{
                        if (submitting) return@stop
                        submitting = true
                        feedback(BrinkHaptic.ToggleOff)
                        onCancel()
                        dismiss()
                    },
                )
            },
        ) { dismiss ->
            item {
                Column(
                    Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium),
                ) {
                    val value = when (mode) {
                        BrinkSleepMode.Time -> pluralStringResource(R.plurals.brink_bedtime_minutes, minutes, minutes)
                        BrinkSleepMode.Episodes -> pluralStringResource(R.plurals.brink_bedtime_episodes, episodes, episodes)
                        BrinkSleepMode.Chapters -> pluralStringResource(R.plurals.brink_bedtime_chapters, chapters, chapters)
                        BrinkSleepMode.Off -> ""
                    }
                    Text(
                        value,
                        style = MaterialTheme.typography.displaySmall,
                        textAlign = TextAlign.Center,
                    )
                    if (timer.active) BrinkBedtimeRemaining(timer)
                    BrinkPlayerSettingsSegments(
                        listOf(
                            stringResource(R.string.brink_bedtime_minutes),
                            stringResource(R.string.brink_bedtime_episode),
                            stringResource(R.string.brink_bedtime_chapter),
                        ),
                        selected = modes.indexOf(mode),
                        enabled = { index -> canEdit && (modes[index] != BrinkSleepMode.Chapters || hasChapters || mode == BrinkSleepMode.Chapters) },
                        onSelect = { mode = modes[it] },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    when (mode) {
                        BrinkSleepMode.Time -> BrinkBedtimeDuration(
                            minutes,
                            canStart,
                            onChange = {
                                if (minutes != it) {
                                    minutes = it
                                    editedCustomMinutes = true
                                }
                            },
                            onPreset = {
                                minutes = it
                                editedCustomMinutes = false
                            },
                        )
                        BrinkSleepMode.Episodes -> BrinkBedtimeStepper(
                            stringResource(R.string.brink_bedtime_episode_count),
                            episodes,
                            canStart,
                        ) { episodes = it }
                        BrinkSleepMode.Chapters -> BrinkBedtimeStepper(
                            stringResource(R.string.brink_bedtime_chapter_count),
                            chapters,
                            canStartChapter,
                        ) { chapters = it }
                        BrinkSleepMode.Off -> Unit
                    }
                    val unavailable = when {
                        !enabled -> R.string.brink_ui_bedtime_controls_are_unavailable_while_your_librar_914b0a
                        !hasEpisode -> R.string.brink_bedtime_no_episode
                        chaptersLoading -> R.string.brink_ui_loading_chapters_487177
                        !hasChapters -> R.string.brink_bedtime_no_chapters
                        else -> null
                    }
                    if (unavailable != null) Text(
                        stringResource(unavailable),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                    ListItem(
                        content = { Text(stringResource(R.string.brink_bedtime_options)) },
                        trailingContent = { Icon(if (showOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null) },
                        onClick = { showOptions = !showOptions },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.heightIn(min = 56.dp),
                    )
                    if (showOptions) {
                        BrinkPlaybackSwitch(
                            stringResource(R.string.brink_bedtime_auto_restart),
                            stringResource(R.string.brink_bedtime_auto_restart_help),
                            settings.autoRestart,
                            canEdit,
                        ) { value -> onSettingsChange { it.copy(autoRestart = value) } }
                        BrinkPlaybackSwitch(
                            stringResource(R.string.brink_bedtime_shake),
                            stringResource(if (hasShakeSensor) R.string.brink_bedtime_shake_help else R.string.brink_bedtime_shake_unavailable),
                            settings.shakeToRestart,
                            canEdit && (hasShakeSensor || settings.shakeToRestart),
                        ) { value -> onSettingsChange { it.copy(shakeToRestart = value) } }
                    }
                }
            }
            if (restartMode != BrinkSleepMode.Off) item {
                TextButton(
                    onClick = restart@{
                        if (submitting) return@restart
                        submitting = true
                        feedback(BrinkHaptic.Confirm)
                        onRestart()
                        dismiss()
                    },
                    enabled = canStart && (restartMode != BrinkSleepMode.Chapters || canStartChapter),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.RestartAlt, null)
                    Spacer(Modifier.width(BrinkSpacing.medium))
                    Text(stringResource(
                        if (timer.active) R.string.brink_bedtime_restart_current else R.string.brink_ui_restart_previous_timer_b640e5,
                    ))
                }
            }
        }
    }
}

@Composable
private fun BrinkBedtimeRemaining(timer: BrinkSleepTimerState) {
    val remaining = when (timer.mode) {
        BrinkSleepMode.Time -> {
            val targetElapsed = remember(timer.deadlineMs) {
                SystemClock.elapsedRealtime() + (timer.deadlineMs - System.currentTimeMillis()).coerceIn(0, 24 * 60 * 60_000L)
            }
            val seconds by produceState(
                ((targetElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0) + 999) / 1000,
                targetElapsed,
            ) {
                do {
                    val left = (targetElapsed - SystemClock.elapsedRealtime()).coerceAtLeast(0)
                    value = (left + 999) / 1000
                    if (left > 0) delay((left % 1_000).takeIf { it != 0L } ?: 1_000)
                } while (left > 0)
            }
            timestamp(seconds * 1000)
        }
        BrinkSleepMode.Episodes -> pluralStringResource(R.plurals.brink_bedtime_episodes, timer.remainingCount, timer.remainingCount)
        BrinkSleepMode.Chapters -> pluralStringResource(R.plurals.brink_bedtime_chapters, timer.remainingCount, timer.remainingCount)
        BrinkSleepMode.Off -> return
    }
    Text(
        stringResource(R.string.brink_bedtime_remaining, remaining),
        style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun BrinkBedtimeDuration(minutes: Int, enabled: Boolean, onChange: (Int) -> Unit, onPreset: (Int) -> Unit) {
    val sliderLabel = stringResource(R.string.brink_ui_duration_4fc52a)
    val feedback = LocalBrinkFeedback.current
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        Slider(
            value = minutes.toFloat(),
            onValueChange = { onChange(it.roundToInt()) },
            onValueChangeFinished = { feedback(BrinkHaptic.Selection) },
            valueRange = 1f..240f,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth().semantics { contentDescription = sliderLabel },
        )
        BrinkBedtimeStepper(sliderLabel, minutes, enabled, onChange)
        BrinkBedtimeActionGroup(listOf(15, 30, 60).map { preset ->
            BedtimeAction(
                pluralStringResource(R.plurals.brink_bedtime_minutes, preset, preset),
                enabled,
            ) {
                feedback(BrinkHaptic.Selection)
                onPreset(preset)
            }
        }, Modifier.padding(top = BrinkSpacing.medium))
    }
}

@Composable
private fun BrinkBedtimeStepper(label: String, value: Int, enabled: Boolean, onChange: (Int) -> Unit) {
    val feedback = LocalBrinkFeedback.current
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
    ) {
        BrinkIconActionGroup(listOf(
            BrinkIconAction(
                Icons.Default.Remove,
                stringResource(R.string.brink_bedtime_decrease, label),
                enabled && value > 1,
            ) { feedback(BrinkHaptic.Selection); onChange(value - 1) },
            BrinkIconAction(
                Icons.Default.Add,
                stringResource(R.string.brink_bedtime_increase, label),
                enabled && value < 240,
            ) { feedback(BrinkHaptic.Selection); onChange(value + 1) },
        ))
    }
}

@Composable
private fun BrinkBedtimeControls(
    timer: BrinkSleepTimerState,
    canStart: Boolean,
    enabled: Boolean,
    onStart: () -> Unit,
    onExtend: (Int) -> Unit,
    onStop: () -> Unit,
) {
    Surface(
        modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
            Button(onClick = onStart, enabled = canStart, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                shapes = ButtonDefaults.shapes()) {
                Text(stringResource(if (timer.active) R.string.brink_bedtime_update else R.string.brink_bedtime_start))
            }
            if (timer.mode == BrinkSleepMode.Time) {
                BrinkBedtimeActionGroup(listOf(
                    BedtimeAction(stringResource(R.string.brink_bedtime_extend, 1), enabled) { onExtend(1) },
                    BedtimeAction(stringResource(R.string.brink_bedtime_extend, 5), enabled) { onExtend(5) },
                    BedtimeAction(stringResource(R.string.brink_bedtime_turn_off), enabled, onStop),
                ))
            } else if (timer.active) {
                FilledTonalButton(onClick = onStop, enabled = enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                    shapes = ButtonDefaults.shapes()) {
                    Text(stringResource(R.string.brink_bedtime_turn_off))
                }
            }
        }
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
                    modifier = Modifier.weight(1f).heightIn(min = 48.dp).animateWidth(sources[index], BrinkSpacing.small),
                    contentPadding = PaddingValues(BrinkSpacing.medium)) {
                    Text(action.label, textAlign = TextAlign.Center)
                }
            }, menuContent = { menu -> DropdownMenuItem(text = { Text(action.label) }, enabled = action.enabled,
                onClick = { menu.dismiss(); action.onClick() }) })
        }
    }
}
