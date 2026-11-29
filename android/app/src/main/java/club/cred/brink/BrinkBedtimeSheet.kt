@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private val BedtimeModes = listOf(BrinkSleepMode.Time, BrinkSleepMode.Episodes, BrinkSleepMode.Chapters)
private val BedtimePresets = listOf(15, 30, 60)

@Composable
internal fun BrinkBedtimeSheet(
    timer: BrinkSleepTimerState,
    settings: BrinkSleepSettings,
    hasEpisode: Boolean,
    hasChapters: Boolean,
    chaptersLoading: Boolean = false,
    enabled: Boolean = true,
    onStartMinutes: (Int) -> Unit,
    onStartEpisodes: (Int) -> Unit,
    onStartChapters: (Int) -> Unit,
    onAddMinutes: (Int) -> Unit,
    onRestart: () -> Unit,
    onCancel: () -> Unit,
    onSettingsChange: ((BrinkSleepSettings) -> BrinkSleepSettings) -> Unit,
    onDismiss: () -> Unit,
) {
    val feedback = LocalBrinkFeedback.current
    var editing by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(BrinkSleepMode.Time) }
    var minutes by rememberSaveable { mutableStateOf(settings.customMinutes.toString()) }
    var customTime by rememberSaveable { mutableStateOf(settings.customMinutes !in BedtimePresets) }
    var changedCustomMinutes by rememberSaveable { mutableStateOf(false) }
    var episodes by rememberSaveable { mutableStateOf(settings.episodeCount.toString()) }
    var chapters by rememberSaveable { mutableStateOf(settings.chapterCount.toString()) }
    var showOptions by rememberSaveable { mutableStateOf(false) }
    var submitting by remember { mutableStateOf(false) }
    val managing = timer.active && !editing
    val listState = key(managing) { rememberLazyListState() }
    val canEdit = enabled && !submitting
    val canStart = canEdit && hasEpisode
    val canStartChapter = canStart && hasChapters && !chaptersLoading
    val restartMode = if (timer.active) timer.mode else timer.lastMode
    val amount = when (mode) {
        BrinkSleepMode.Time -> minutes
        BrinkSleepMode.Episodes -> episodes
        BrinkSleepMode.Chapters -> chapters
        BrinkSleepMode.Off -> ""
    }.toIntOrNull()?.takeIf { it in 1..240 }
    val back = {
        feedback(BrinkHaptic.Press)
        editing = false
    }

    MaterialTheme(colorScheme = monochromeColors(LocalBrinkDarkTheme.current)) {
        BrinkPlaybackModalSheet(
            stringResource(R.string.brink_ui_bedtime_57f8d3),
            onDismiss,
            centeredTitle = true,
            itemSpacing = BrinkSpacing.large,
            listState = listState,
            onBack = back.takeIf { timer.active && editing },
            floatingActions = { dismiss ->
                val primaryLabel = when {
                    managing -> R.string.brink_bedtime_turn_off
                    timer.active -> R.string.brink_bedtime_update
                    else -> R.string.brink_bedtime_start
                }
                Button(
                    onClick = submit@{
                        if (submitting) return@submit
                        if (managing) {
                            submitting = true
                            feedback(BrinkHaptic.ToggleOff)
                            onCancel()
                        } else {
                            val value = amount ?: return@submit
                            submitting = true
                            feedback(BrinkHaptic.Confirm)
                            when (mode) {
                                BrinkSleepMode.Time -> {
                                    if (customTime && changedCustomMinutes && settings.customMinutes != value) {
                                        onSettingsChange { it.copy(customMinutes = value) }
                                    }
                                    onStartMinutes(value)
                                }
                                BrinkSleepMode.Episodes -> onStartEpisodes(value)
                                BrinkSleepMode.Chapters -> onStartChapters(value)
                                BrinkSleepMode.Off -> Unit
                            }
                        }
                        dismiss()
                    },
                    enabled = if (managing) canEdit else amount != null && canStart &&
                        (mode != BrinkSleepMode.Chapters || canStartChapter),
                    modifier = Modifier.widthIn(max = 400.dp).fillMaxWidth().heightIn(min = 56.dp),
                    shapes = ButtonDefaults.shapes(),
                ) {
                    Icon(if (managing) Icons.Default.Stop else Icons.Default.Bedtime, null)
                    Spacer(Modifier.width(BrinkSpacing.medium))
                    Text(stringResource(primaryLabel))
                }
            },
        ) { dismiss ->
            val restart = {
                if (!submitting) {
                    submitting = true
                    onRestart()
                    dismiss()
                }
            }
            if (managing) {
                item("running") { BrinkBedtimeRemaining(timer) }
                if (timer.mode == BrinkSleepMode.Time) item("add-time") {
                    BrinkBedtimeExtendButtons(canEdit) { extra ->
                        feedback(BrinkHaptic.Selection)
                        onAddMinutes(extra)
                    }
                }
                item("change-timer") {
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                        BrinkSettingsAction(
                            stringResource(R.string.brink_bedtime_change_timer), "", Icons.Default.Timer, canStart,
                        ) {
                            mode = timer.mode
                            when (timer.mode) {
                                BrinkSleepMode.Time -> {
                                    val remaining = (timer.deadlineMs - System.currentTimeMillis()).coerceIn(0, 240 * 60_000L)
                                    val roundedMinutes = ((remaining + 59_999) / 60_000).toInt().coerceAtLeast(1)
                                    minutes = roundedMinutes.toString()
                                    customTime = roundedMinutes !in BedtimePresets
                                    changedCustomMinutes = false
                                }
                                BrinkSleepMode.Episodes -> episodes = timer.remainingCount.toString()
                                BrinkSleepMode.Chapters -> chapters = timer.remainingCount.toString()
                                BrinkSleepMode.Off -> Unit
                            }
                            editing = true
                        }
                        BrinkSettingsAction(
                            stringResource(R.string.brink_bedtime_restart_current), "", Icons.Default.RestartAlt,
                            canStart && (restartMode != BrinkSleepMode.Chapters || canStartChapter),
                            onClick = restart,
                        )
                    }
                }
            } else {
                item("timer-mode") {
                    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                        Text(
                            stringResource(R.string.brink_bedtime_pause_after),
                            Modifier.padding(horizontal = BrinkSpacing.small).semantics { heading() },
                            style = MaterialTheme.typography.titleMediumEmphasized,
                        )
                        BrinkPlayerSettingsSegments(
                            listOf(
                                stringResource(R.string.brink_bedtime_minutes),
                                stringResource(R.string.brink_bedtime_episode),
                                stringResource(R.string.brink_bedtime_chapter),
                            ),
                            selected = BedtimeModes.indexOf(mode),
                            enabled = { canEdit },
                            onSelect = { mode = BedtimeModes[it] },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        val unavailable = when {
                            !enabled -> R.string.brink_ui_bedtime_controls_are_unavailable_while_your_librar_914b0a
                            !hasEpisode -> R.string.brink_bedtime_no_episode
                            mode == BrinkSleepMode.Chapters && chaptersLoading -> R.string.brink_ui_loading_chapters_487177
                            mode == BrinkSleepMode.Chapters && !hasChapters -> R.string.brink_bedtime_no_chapters
                            else -> null
                        }
                        if (unavailable != null) Text(
                            stringResource(unavailable), Modifier.padding(horizontal = BrinkSpacing.small),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                when (mode) {
                    BrinkSleepMode.Time -> item("duration") {
                        Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                            BrinkPlayerSettingsSegments(
                                BedtimePresets.map { stringResource(R.string.brink_bedtime_preset, it) },
                                selected = if (customTime) -1 else BedtimePresets.indexOf(amount),
                                enabled = { canStart },
                                onSelect = {
                                    minutes = BedtimePresets[it].toString()
                                    customTime = false
                                    changedCustomMinutes = false
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                            if (customTime) {
                                BrinkBedtimeNumberInput(minutes, R.string.brink_bedtime_enter_minutes, canStart) {
                                    minutes = it
                                    changedCustomMinutes = true
                                }
                            } else {
                                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                                    BrinkSettingsAction(
                                        stringResource(R.string.brink_bedtime_custom_duration),
                                        stringResource(R.string.brink_bedtime_duration_range), Icons.Default.Edit, canStart,
                                    ) { customTime = true }
                                }
                            }
                        }
                    }
                    BrinkSleepMode.Episodes -> item("episodes") {
                        BrinkBedtimeNumberInput(episodes, R.string.brink_bedtime_enter_episodes, canStart) { episodes = it }
                    }
                    BrinkSleepMode.Chapters -> if (hasChapters && !chaptersLoading) item("chapters") {
                        BrinkBedtimeNumberInput(chapters, R.string.brink_bedtime_enter_chapters, canStartChapter) { chapters = it }
                    }
                    BrinkSleepMode.Off -> Unit
                }
                if (!timer.active && restartMode != BrinkSleepMode.Off) item("last-timer") {
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                        BrinkSettingsAction(
                            stringResource(R.string.brink_ui_restart_previous_timer_b640e5),
                            brinkPreviousTimerLabel(restartMode, timer),
                            Icons.Default.RestartAlt,
                            canStart && (restartMode != BrinkSleepMode.Chapters || canStartChapter),
                            onClick = restart,
                        )
                    }
                }
            }
            item("options") {
                BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                    ListItem(
                        content = { Text(stringResource(R.string.brink_bedtime_options)) },
                        leadingContent = { Icon(Icons.Default.Tune, null) },
                        trailingContent = { Icon(if (showOptions) Icons.Default.ExpandLess else Icons.Default.ExpandMore, null) },
                        onClick = { feedback(BrinkHaptic.Press); showOptions = !showOptions },
                        colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                        modifier = Modifier.heightIn(min = 56.dp),
                    )
                    if (showOptions) BrinkBedtimeOptions(settings, canEdit, onSettingsChange)
                }
            }
        }
    }
}

@Composable
internal fun BrinkBedtimeOptions(
    settings: BrinkSleepSettings,
    enabled: Boolean,
    onChange: ((BrinkSleepSettings) -> BrinkSleepSettings) -> Unit,
) {
    val context = LocalContext.current
    val hasShakeSensor = remember(context) {
        context.getSystemService(SensorManager::class.java)?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null
    }
    BrinkSettingsSwitch(
        stringResource(R.string.brink_bedtime_auto_restart),
        stringResource(R.string.brink_bedtime_auto_restart_help),
        settings.autoRestart, enabled,
    ) { value -> onChange { it.copy(autoRestart = value) } }
    BrinkSettingsSwitch(
        stringResource(R.string.brink_bedtime_shake),
        stringResource(if (hasShakeSensor) R.string.brink_bedtime_shake_help else R.string.brink_bedtime_shake_unavailable),
        settings.shakeToRestart,
        enabled && (hasShakeSensor || settings.shakeToRestart),
    ) { value -> onChange { it.copy(shakeToRestart = value) } }
}

@Composable
private fun brinkPreviousTimerLabel(mode: BrinkSleepMode, timer: BrinkSleepTimerState): String = when (mode) {
    BrinkSleepMode.Time -> {
        val duration = ((timer.durationMs + 59_999) / 60_000).toInt()
        pluralStringResource(R.plurals.brink_bedtime_minutes, duration, duration)
    }
    BrinkSleepMode.Episodes -> pluralStringResource(R.plurals.brink_bedtime_episodes, timer.requestedCount, timer.requestedCount)
    BrinkSleepMode.Chapters -> pluralStringResource(R.plurals.brink_bedtime_chapters, timer.requestedCount, timer.requestedCount)
    BrinkSleepMode.Off -> ""
}

@Composable
private fun BrinkBedtimeRemaining(timer: BrinkSleepTimerState) {
    val (fill, ink) = brinkPastelPair(0)
    Surface(
        Modifier.fillMaxWidth(),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Row(
            Modifier.padding(BrinkSpacing.large),
            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.large),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BrinkShapedIcon(Icons.Default.Bedtime, MaterialShapes.Cookie6Sided, fill, ink)
            Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.small)) {
                Text(stringResource(R.string.brink_bedtime_timer_running), style = MaterialTheme.typography.labelLarge)
                BrinkBedtimeRemainingLabel(timer)
            }
        }
    }
}

@Composable
private fun BrinkBedtimeRemainingLabel(timer: BrinkSleepTimerState) {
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
        style = MaterialTheme.typography.headlineSmallEmphasized,
    )
}

@Composable
private fun BrinkBedtimeNumberInput(value: String, label: Int, enabled: Boolean, onChange: (String) -> Unit) {
    OutlinedTextField(
        value,
        onValueChange = { if (it.length <= 3 && it.all(Char::isDigit)) onChange(it) },
        modifier = Modifier.fillMaxWidth(),
        label = { Text(stringResource(label)) },
        singleLine = true,
        shape = MaterialTheme.shapes.large,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        isError = value.isNotEmpty() && value.toIntOrNull()?.let { it !in 1..240 } != false,
        enabled = enabled,
    )
}

@Composable
private fun BrinkBedtimeExtendButtons(enabled: Boolean, onExtend: (Int) -> Unit) {
    val sources = remember { List(2) { MutableInteractionSource() } }
    ButtonGroup(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        overflowIndicator = { ButtonGroupDefaults.OverflowIndicator(it) },
    ) {
        listOf(1, 5).forEachIndexed { index, minutes ->
            customItem(
                buttonGroupContent = {
                    val source = sources[index]
                    FilledTonalButton(
                        onClick = { onExtend(minutes) }, enabled = enabled, interactionSource = source,
                        shapes = ButtonDefaults.shapes(
                            shape = if (index == 0) ButtonGroupDefaults.connectedLeadingButtonShape
                            else ButtonGroupDefaults.connectedTrailingButtonShape,
                            pressedShape = if (index == 0) ButtonGroupDefaults.connectedLeadingButtonPressShape
                            else ButtonGroupDefaults.connectedTrailingButtonPressShape,
                        ),
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp).animateWidth(source, 4.dp),
                    ) { Text(stringResource(R.string.brink_bedtime_extend, minutes)) }
                },
                menuContent = { menu ->
                    DropdownMenuItem(
                        text = { Text(stringResource(R.string.brink_bedtime_extend, minutes)) },
                        onClick = { menu.dismiss(); onExtend(minutes) },
                        enabled = enabled,
                    )
                },
            )
        }
    }
}
