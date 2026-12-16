@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.core.content.edit

import android.hardware.Sensor
import android.hardware.SensorManager
import android.os.SystemClock
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.collectLatest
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
            headerIcon = BrinkSymbols.Schedule,
            itemSpacing = BrinkSpacing.space200,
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
                    Spacer(Modifier.width(BrinkSpacing.space100))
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
            val optionsRow: @Composable () -> Unit = {
                val turn by animateFloatAsState(if (showOptions) 180f else 0f, MaterialTheme.motionScheme.defaultSpatialSpec(),
                    label = "Bedtime options chevron")
                ListItem(
                    content = { Text(stringResource(R.string.brink_bedtime_options)) },
                    leadingContent = { BrinkSettingsGlyph(Icons.Default.Tune, MaterialShapes.Cookie4Sided, 2) },
                    trailingContent = { Icon(Icons.Default.ExpandMore, null, Modifier.graphicsLayer { rotationZ = turn }) },
                    onClick = { feedback(BrinkHaptic.Press); showOptions = !showOptions },
                    colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
                    modifier = Modifier.heightIn(min = 64.dp),
                )
                if (showOptions) BrinkBedtimeOptions(settings, canEdit, onSettingsChange)
            }
            if (managing) {
                item("running") {
                    BrinkBedtimeHero(stringResource(R.string.brink_bedtime_timer_running)) { BrinkBedtimeRemainingLabel(timer) }
                }
                if (timer.mode == BrinkSleepMode.Time) item("add-time") {
                    BrinkBedtimeExtendButtons(canEdit) { extra ->
                        feedback(BrinkHaptic.Selection)
                        onAddMinutes(extra)
                    }
                }
                item("actions") {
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
                        optionsRow()
                    }
                }
            } else {
                val chapterReady = hasChapters && !chaptersLoading
                val stepEnabled = canStart && (mode != BrinkSleepMode.Chapters || chapterReady)
                val value = amount ?: 1
                // Reads the live state, not the composed [value]: a held button repeats faster than recomposition.
                val step: (Int) -> Boolean = { direction ->
                    val current = when (mode) {
                        BrinkSleepMode.Time -> minutes
                        BrinkSleepMode.Episodes -> episodes
                        BrinkSleepMode.Chapters -> chapters
                        BrinkSleepMode.Off -> ""
                    }.toIntOrNull()?.coerceIn(1, 240) ?: 1
                    val next = when (mode) {
                        BrinkSleepMode.Time -> brinkBedtimeMinuteStep(current, direction)
                        else -> (current + direction).coerceIn(1, 240)
                    }
                    if (next != current) {
                        when (mode) {
                            BrinkSleepMode.Time -> {
                                minutes = next.toString()
                                customTime = next !in BedtimePresets
                                changedCustomMinutes = true
                            }
                            BrinkSleepMode.Episodes -> episodes = next.toString()
                            BrinkSleepMode.Chapters -> chapters = next.toString()
                            BrinkSleepMode.Off -> Unit
                        }
                    }
                    next != current
                }
                item("amount") {
                    val unit = stringResource(when (mode) {
                        BrinkSleepMode.Episodes -> R.string.brink_bedtime_episode_count
                        BrinkSleepMode.Chapters -> R.string.brink_bedtime_chapter_count
                        else -> R.string.brink_bedtime_minutes
                    })
                    BrinkBedtimeHero(stringResource(R.string.brink_bedtime_pause_after)) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
                            BrinkBedtimeStepButton(Icons.Default.Remove, stringResource(R.string.brink_bedtime_decrease, unit),
                                stepEnabled && value > 1) { step(-1) }
                            BrinkBedtimeAmount(mode, value, Modifier.weight(1f))
                            BrinkBedtimeStepButton(Icons.Default.Add, stringResource(R.string.brink_bedtime_increase, unit),
                                stepEnabled && value < 240) { step(1) }
                        }
                    }
                }
                item("timer-mode") {
                    Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100)) {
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
                        if (mode == BrinkSleepMode.Time) BrinkPlayerSettingsSegments(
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
                        val unavailable = when {
                            !enabled -> R.string.brink_ui_bedtime_controls_are_unavailable_while_your_librar_914b0a
                            !hasEpisode -> R.string.brink_bedtime_no_episode
                            mode == BrinkSleepMode.Chapters && chaptersLoading -> R.string.brink_ui_loading_chapters_487177
                            mode == BrinkSleepMode.Chapters && !hasChapters -> R.string.brink_bedtime_no_chapters
                            else -> null
                        }
                        if (unavailable != null) Text(
                            stringResource(unavailable), Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
                item("more") {
                    BrinkSegmentedColumn(MaterialTheme.colorScheme.surfaceContainerHigh, Modifier.fillMaxWidth()) {
                        if (!timer.active && restartMode != BrinkSleepMode.Off) BrinkSettingsAction(
                            stringResource(R.string.brink_ui_restart_previous_timer_b640e5),
                            brinkPreviousTimerLabel(restartMode, timer),
                            Icons.Default.RestartAlt,
                            canStart && (restartMode != BrinkSleepMode.Chapters || canStartChapter),
                            onClick = restart,
                        )
                        optionsRow()
                    }
                }
            }
        }
    }
}

/** Minutes step by five (1–4 by one), snapping an odd custom value to the next multiple first. */
internal fun brinkBedtimeMinuteStep(value: Int, direction: Int): Int = when {
    direction > 0 && value < 5 -> value + 1
    direction > 0 -> (value / 5 + 1) * 5
    value <= 5 -> value - 1
    else -> (value - 1) / 5 * 5
}.coerceIn(1, 240)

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

/** The sheet's focal card: a moon on an inverted cookie over a soft pastel, the amount set large beneath. */
@Composable
private fun BrinkBedtimeHero(label: String, content: @Composable () -> Unit) {
    val (fill, ink) = brinkPastelPair(0)
    Surface(Modifier.fillMaxWidth(), color = fill, contentColor = ink, shape = MaterialTheme.shapes.extraLarge) {
        Column(
            Modifier.padding(horizontal = BrinkSpacing.space200, vertical = BrinkSpacing.space300),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
        ) {
            BrinkShapedIcon(Icons.Default.Bedtime, MaterialShapes.Cookie6Sided, ink, fill, size = 52.dp)
            Text(label, style = MaterialTheme.typography.labelLarge, color = ink.copy(alpha = .72f),
                textAlign = TextAlign.Center, modifier = Modifier.semantics { heading() })
            content()
        }
    }
}

@Composable
private fun BrinkBedtimeAmount(mode: BrinkSleepMode, value: Int, modifier: Modifier) {
    val text = when (mode) {
        BrinkSleepMode.Episodes -> pluralStringResource(R.plurals.brink_bedtime_episodes, value, value)
        BrinkSleepMode.Chapters -> pluralStringResource(R.plurals.brink_bedtime_chapters, value, value)
        else -> pluralStringResource(R.plurals.brink_bedtime_minutes, value, value)
    }
    val style = MaterialTheme.typography.headlineMediumEmphasized
    val shown: @Composable (String) -> Unit = { label ->
        Text(label, Modifier.fillMaxWidth(), style = style, textAlign = TextAlign.Center, maxLines = 1,
            autoSize = TextAutoSize.StepBased(minFontSize = 18.sp, maxFontSize = style.fontSize))
    }
    Box(modifier.semantics { liveRegion = LiveRegionMode.Polite }, contentAlignment = Alignment.Center) {
        if (rememberBrinkDeviceProfile().decorativeEffects) {
            AnimatedContent(
                targetState = mode to value,
                transitionSpec = {
                    val up = initialState.first == targetState.first && targetState.second > initialState.second
                    val down = initialState.first == targetState.first && targetState.second < initialState.second
                    val offset: (Int) -> Int = { if (up) it / 2 else if (down) -it / 2 else 0 }
                    (slideInVertically { offset(it) } + fadeIn()) togetherWith (slideOutVertically { -offset(it) } + fadeOut())
                },
                label = "Bedtime amount",
            ) { (shownMode, shownValue) ->
                shown(if (shownMode == mode && shownValue == value) text else when (shownMode) {
                    BrinkSleepMode.Episodes -> pluralStringResource(R.plurals.brink_bedtime_episodes, shownValue, shownValue)
                    BrinkSleepMode.Chapters -> pluralStringResource(R.plurals.brink_bedtime_chapters, shownValue, shownValue)
                    else -> pluralStringResource(R.plurals.brink_bedtime_minutes, shownValue, shownValue)
                })
            }
        } else shown(text)
    }
}

/** Tap steps once; holding repeats after a short pause, so 15 → 240 minutes doesn't take fifty taps. */
@Composable
private fun BrinkBedtimeStepButton(icon: ImageVector, description: String, enabled: Boolean, onStep: () -> Boolean) {
    val feedback = LocalBrinkFeedback.current
    val source = remember { MutableInteractionSource() }
    val step by rememberUpdatedState(onStep)
    var repeated by remember { mutableStateOf(false) }
    LaunchedEffect(source, enabled) {
        if (!enabled) return@LaunchedEffect
        source.interactions.collectLatest { interaction ->
            if (interaction is PressInteraction.Press) {
                repeated = false
                delay(450)
                while (true) {
                    repeated = true
                    if (step()) feedback(BrinkHaptic.SliderTick) else break
                    delay(90)
                }
            }
        }
    }
    FilledIconButton(
        onClick = {
            if (!repeated && step()) feedback(BrinkHaptic.Selection)
            repeated = false
        },
        enabled = enabled,
        interactionSource = source,
        shapes = IconButtonDefaults.shapes(),
        colors = IconButtonDefaults.filledIconButtonColors(
            containerColor = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .12f),
            disabledContentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = .38f),
        ),
        modifier = Modifier.size(56.dp),
    ) { Icon(icon, description) }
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
        Modifier.fillMaxWidth(),
        style = MaterialTheme.typography.headlineMediumEmphasized.brinkTabular(),
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun BrinkBedtimeExtendButtons(enabled: Boolean, onExtend: (Int) -> Unit) {
    val sources = remember { List(2) { MutableInteractionSource() } }
    ButtonGroup(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space25),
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

/** iPhone Bedtime Reminder: a late-night sleep timer prompt, at most once a night and only every few nights. */
internal object BrinkBedtimeReminderPolicy {
    const val KEY = "bedtimeReminderNight"
    const val EVERY_NIGHTS = 3L
    private const val START_HOUR = 22
    private const val END_HOUR = 4

    /** The night a moment belongs to: after midnight still counts as the evening before. */
    fun night(moment: java.time.LocalDateTime): Long =
        (if (moment.hour < END_HOUR) moment.toLocalDate().minusDays(1) else moment.toLocalDate()).toEpochDay()

    fun due(moment: java.time.LocalDateTime, lastNight: Long?, enabled: Boolean, playing: Boolean, timerOn: Boolean): Boolean {
        if (!enabled || !playing || timerOn) return false
        if (moment.hour in END_HOUR until START_HOUR) return false
        return lastNight == null || night(moment) - lastNight >= EVERY_NIGHTS
    }
}

@Composable
internal fun BrinkBedtimeReminder(state: BrinkState, available: Boolean, onSetTimer: () -> Unit) {
    val context = LocalContext.current
    var shown by rememberSaveable { mutableStateOf(false) }
    val active = available && state.loaded && !state.restoring && state.playing &&
        state.playbackSettings.bedtimeReminder && state.sleepTimer.mode == BrinkSleepMode.Off
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        // Once playback has run a minute, so a quick check of the player at night doesn't count.
        delay(60_000L)
        val preferences = BrinkStorage.preferences(context.applicationContext, "brink-native")
        val now = java.time.LocalDateTime.now()
        val last = preferences.getLong(BrinkBedtimeReminderPolicy.KEY, Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE }
        if (BrinkBedtimeReminderPolicy.due(now, last, enabled = true, playing = true, timerOn = false)) {
            preferences.edit { putLong(BrinkBedtimeReminderPolicy.KEY, BrinkBedtimeReminderPolicy.night(now)) }
            shown = true
        }
    }
    if (shown) BrinkAlertDialog(onDismissRequest = { shown = false },
        title = { Text(stringResource(R.string.brink_p15_au_bedtime_title)) },
        text = { Text(stringResource(R.string.brink_p15_au_bedtime_body)) },
        confirmButton = { TextButton(onClick = { shown = false; onSetTimer() }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_p15_au_bedtime_set)) } },
        dismissButton = { TextButton(onClick = { shown = false }, shapes = ButtonDefaults.shapes()) {
            Text(stringResource(R.string.brink_p15_au_bedtime_not_now)) } })
}
