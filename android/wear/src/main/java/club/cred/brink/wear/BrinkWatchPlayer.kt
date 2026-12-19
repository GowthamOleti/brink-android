package club.cred.brink.wear

import android.os.SystemClock
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import club.cred.brink.BrinkSpacing
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.material3.ButtonGroup
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.FilledTonalIconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Slider
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import club.cred.brink.wear.protocol.BrinkRemoteCommand
import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import club.cred.brink.wear.protocol.BrinkRemotePhase
import kotlinx.coroutines.delay

/*
 * Media players use the M3 non-scrolling layout: time text on top, a progress ring that hugs the round
 * edge, a morphing button group for transport, and an edge button for the secondary surface.
 */

@Composable
internal fun rememberNow(running: Boolean): Long {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var now by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    LaunchedEffect(running, lifecycle) {
        if (running) lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) { now = SystemClock.elapsedRealtime(); delay(1_000) }
        }
    }
    return if (running) now else SystemClock.elapsedRealtime()
}

internal fun phoneLine(remote: BrinkPhoneUi): String = when (remote.link) {
    BrinkPhoneLink.Searching -> "Looking for your phone…"
    BrinkPhoneLink.NoPhone -> "Open Brink on your phone"
    BrinkPhoneLink.Unreachable -> "Phone not reachable"
    BrinkPhoneLink.Connected -> remote.state?.phase?.let(BrinkWatchFormat::phase) ?: "Connected"
}

@Composable
private fun playbackTime(positionMs: Long, durationMs: Long): String {
    val position = BrinkWatchFormat.clock(positionMs)
    return if (durationMs > 0) stringResource(R.string.brink_watch_playback_position, position, BrinkWatchFormat.clock(durationMs)) else position
}

/** Non-scrolling now-playing layout shared by the watch player and the phone remote. */
@Composable
internal fun BrinkWatchNowPlaying(
    title: String,
    subtitle: String?,
    pauses: Boolean,
    enabled: Boolean,
    positionMs: Long,
    durationMs: Long,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onForward: () -> Unit,
    edgeLabel: String?,
    edgeIcon: Int? = null,
    edgeEnabled: Boolean = true,
    onEdge: () -> Unit = {},
) {
    ScreenScaffold { _ ->
        // A soft glow of the show's tint behind the controls; the round edge stays black.
        val glow = MaterialTheme.colorScheme.surfaceContainer
        BoxWithConstraints(Modifier.fillMaxSize().drawBehind {
            drawRect(Brush.radialGradient(listOf(glow, Color.Black), radius = size.minDimension * .55f))
        }) {
            val large = maxWidth.value >= BrinkWatchScreen.LARGE_DP
            if (durationMs > 0) CircularProgressIndicator(
                progress = { (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) },
                // Leave the bottom arc open for the edge button.
                modifier = Modifier.fillMaxSize().padding(BrinkSpacing.space25), strokeWidth = 4.dp,
                startAngle = 135f, endAngle = 405f, enabled = enabled,
            )
            Column(
                Modifier.fillMaxSize().padding(horizontal = maxWidth * 0.12f)
                    .padding(top = maxHeight * 0.16f, bottom = if (edgeLabel != null) maxHeight * 0.24f else maxHeight * 0.12f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Text(title, style = MaterialTheme.typography.titleSmall, textAlign = TextAlign.Center,
                    maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth())
                subtitle?.let {
                    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center, maxLines = if (large) 2 else 1, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth())
                }
                Spacer(Modifier.height(BrinkSpacing.space75))
                BrinkWatchTransport(pauses, enabled, if (large) 56.dp else 48.dp, onBack, onToggle, onForward)
                Spacer(Modifier.height(BrinkSpacing.space50))
                Text(playbackTime(positionMs, durationMs), style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
            }
            if (edgeLabel != null) Box(Modifier.align(Alignment.BottomCenter)) {
                WatchEdgeButton(edgeLabel, edgeIcon, edgeEnabled, tonal = true, onClick = onEdge)
            }
        }
    }
}

/** Skip back, play/pause and skip forward as an M3E button group: the pressed button widens and morphs. */
@Composable
private fun BrinkWatchTransport(pauses: Boolean, enabled: Boolean, height: androidx.compose.ui.unit.Dp,
    onBack: () -> Unit, onToggle: () -> Unit, onForward: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val back = remember { MutableInteractionSource() }
    val toggle = remember { MutableInteractionSource() }
    val forward = remember { MutableInteractionSource() }
    ButtonGroup(Modifier.fillMaxWidth().height(height)) {
        FilledTonalIconButton(onClick = onBack, enabled = enabled, interactionSource = back,
            shapes = IconButtonDefaults.animatedShapes(), modifier = Modifier.weight(1f).animateWidth(back).fillMaxHeight()) {
            WatchIcon(R.drawable.ic_skip_back, description = stringResource(R.string.brink_watch_skip_back))
        }
        FilledIconButton(onClick = {
            haptics.performHapticFeedback(if (pauses) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn)
            onToggle()
        }, enabled = enabled, interactionSource = toggle, shapes = IconButtonDefaults.animatedShapes(),
            modifier = Modifier.weight(1.5f).animateWidth(toggle).fillMaxHeight()) {
            WatchIcon(if (pauses) R.drawable.ic_pause else R.drawable.ic_play,
                Modifier.size(30.dp), description = stringResource(if (pauses) R.string.brink_watch_pause else R.string.brink_watch_play))
        }
        FilledTonalIconButton(onClick = onForward, enabled = enabled, interactionSource = forward,
            shapes = IconButtonDefaults.animatedShapes(), modifier = Modifier.weight(1f).animateWidth(forward).fillMaxHeight()) {
            WatchIcon(R.drawable.ic_skip_forward, description = stringResource(R.string.brink_watch_skip_forward))
        }
    }
}

@Composable
internal fun LocalPlayerScreen(state: BrinkLocalState?, local: BrinkLocalPlayer, options: () -> Unit) {
    if (state == null) {
        ListScreen { watchNote(R.string.brink_watch_nothing_playing) }
        return
    }
    BrinkWatchNowPlaying(
        title = state.title.ifBlank { stringResource(R.string.brink_watch_nothing_playing) },
        subtitle = if (state.playbackError) stringResource(R.string.brink_watch_stream_error) else state.showTitle,
        pauses = state.playing, enabled = true, positionMs = state.positionMs, durationMs = state.durationMs,
        onBack = local::back, onToggle = local::toggle, onForward = local::forward,
        edgeLabel = stringResource(R.string.brink_watch_more), onEdge = options,
    )
}

@Composable
internal fun PhoneScreen(remote: BrinkPhoneUi, send: (BrinkRemoteCommand) -> Unit,
    saved: List<BrinkWatchEpisode>, onTakeOver: (BrinkWatchEpisode) -> Unit, onSave: (BrinkRemoteEpisode, Long) -> Unit) {
    val state = remote.state
    val now = rememberNow(state?.phase == BrinkRemotePhase.Playing)
    val current = state?.current
    if (current == null) {
        ListScreen {
            WatchHeader("Phone")
            watchNote(phoneLine(remote))
            remote.message?.let { watchNote(it) }
        }
        return
    }
    val haptics = LocalHapticFeedback.current
    val exists = saved.any { it.id == current.id }
    val copy = saved.firstOrNull { it.id == current.id && BrinkWatchQueue.eligible(it) && remote.takeoverSupported }
    val canSave = !exists && (current.downloadable || remote.peerSupported) && saved.size < BrinkWatchStoragePolicy.MAX_EPISODES
    BrinkWatchNowPlaying(
        title = current.title,
        subtitle = remote.message ?: if (remote.stale()) stringResource(R.string.brink_watch_reconnecting) else current.showTitle,
        pauses = state.phase.pauses, enabled = remote.link == BrinkPhoneLink.Connected && !remote.stale(),
        positionMs = remote.position(now), durationMs = state.durationMs,
        onBack = { send(BrinkRemoteCommand.SkipBack) }, onForward = { send(BrinkRemoteCommand.SkipForward) },
        onToggle = { send(if (state.phase.pauses) BrinkRemoteCommand.Pause else BrinkRemoteCommand.Play) },
        edgeLabel = stringResource(if (copy != null) R.string.brink_watch_play_here else if (exists) R.string.brink_watch_saved else R.string.brink_watch_save),
        edgeIcon = if (copy != null) R.drawable.ic_play else if (exists) R.drawable.ic_check else R.drawable.ic_download,
        edgeEnabled = canSave || (copy != null && !remote.transferring && remote.link == BrinkPhoneLink.Connected && !remote.stale()),
        onEdge = {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            if (copy != null) onTakeOver(copy) else onSave(current, remote.position(SystemClock.elapsedRealtime()))
        },
    )
}

/** Scrolling settings for watch playback: position, handoff, speed, effects, volume and sleep timer. */
@Composable
internal fun PlayerOptionsScreen(state: BrinkLocalState?, local: BrinkLocalPlayer, message: String?,
    nextTitle: String?, onQueue: () -> Unit, canHandoff: Boolean, onPhone: (String, Long) -> Unit, onTimerSet: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val speed = state?.speed ?: 1f
    val sleepUntil = state?.sleepUntil ?: 0L
    ListScreen {
        WatchHeader(R.string.brink_watch_playback)
        if (state != null && state.seekable && state.durationMs > 0) {
            item {
                val fraction = (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f)
                val label = stringResource(R.string.brink_watch_seek)
                Slider(value = fraction, onValueChange = { local.seekTo(state.id, (it.toDouble() * state.durationMs).toLong()) },
                    // Wear's Slider defaults to 0..steps+1, not 0..1; pin the range so a step is 5% of the episode.
                    steps = 19, valueRange = 0f..1f, modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
            }
            item { WatchNoteText(playbackTime(state.positionMs, state.durationMs)) }
        }
        item {
            WatchCatalogRow(stringResource(R.string.watch_up_next), nextTitle, R.drawable.ic_up_next,
                this, detailLines = 2, onClick = onQueue)
        }
        if (state != null && canHandoff) item {
            WatchCatalogRow(stringResource(R.string.brink_watch_continue_on_phone), icon = R.drawable.ic_phone, scope = this) {
                onPhone(state.id, state.positionMs)
            }
        }
        message?.let { watchNote(it) }

        WatchHeader(R.string.brink_watch_speed)
        item { Text(stringResource(R.string.brink_watch_speed_value, speed.toString()), style = MaterialTheme.typography.numeralSmall,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) }
        item { StepperGroup(
            stringResource(R.string.brink_watch_slower), "−0.1", { local.speed(BrinkWatchControlPolicy.adjustSpeed(speed, -1)) },
            stringResource(R.string.brink_watch_faster), "+0.1", { local.speed(BrinkWatchControlPolicy.adjustSpeed(speed, 1)) }) }
        BrinkWatchControlPolicy.speeds.forEach { value -> item(key = "speed-$value") {
            val motion = rememberTransformationSpec()
            RadioButton(selected = speed == value, onSelect = { local.speed(value) },
                modifier = Modifier.fillMaxWidth().transformedHeight(this, motion), transformation = SurfaceTransformation(motion),
                label = { Text(stringResource(R.string.brink_watch_speed_value, value.toString())) })
        } }

        WatchHeader(R.string.brink_watch_audio_effects)
        item {
            val motion = rememberTransformationSpec()
            SwitchButton(checked = state?.trimSilence == true, onCheckedChange = { local.effects(it, state?.volumeBoost == true) },
                modifier = Modifier.fillMaxWidth().transformedHeight(this, motion), transformation = SurfaceTransformation(motion),
                label = { Text(stringResource(R.string.brink_watch_trim_silence)) })
        }
        item {
            val motion = rememberTransformationSpec()
            SwitchButton(checked = state?.volumeBoost == true, onCheckedChange = { local.effects(state?.trimSilence == true, it) },
                modifier = Modifier.fillMaxWidth().transformedHeight(this, motion), transformation = SurfaceTransformation(motion),
                label = { Text(stringResource(R.string.brink_watch_volume_boost)) },
                secondaryLabel = { Text(stringResource(R.string.brink_watch_where_supported)) })
        }

        WatchHeader(R.string.brink_watch_volume)
        item { StepperGroup(stringResource(R.string.brink_watch_volume_down), "−", { local.volume(false) },
            stringResource(R.string.brink_watch_volume_up), "+", { local.volume(true) }) }

        WatchHeader(R.string.brink_watch_sleep_timer)
        if (sleepUntil > 0) item {
            val left = (((sleepUntil - System.currentTimeMillis()).coerceAtLeast(0) + 59_999) / 60_000).toInt()
            WatchNoteText(pluralStringResource(R.plurals.brink_watch_sleep_left, left, left))
        }
        listOf(0, -1, 10, 15, 30, 45, 60, 90).forEach { minutes -> item(key = "sleep-$minutes") {
            val motion = rememberTransformationSpec()
            val selected = when (minutes) { 0 -> sleepUntil == 0L; -1 -> sleepUntil == -1L; else -> false }
            RadioButton(selected = selected, onSelect = {
                haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                local.sleep(minutes)
                if (minutes != 0) onTimerSet()
            }, modifier = Modifier.fillMaxWidth().transformedHeight(this, motion), transformation = SurfaceTransformation(motion),
                label = { Text(when (minutes) {
                    0 -> stringResource(R.string.brink_watch_sleep_off)
                    -1 -> stringResource(R.string.brink_watch_sleep_end)
                    else -> pluralStringResource(R.plurals.brink_watch_sleep_minutes, minutes, minutes)
                }) })
        } }
    }
}

/** Two adjacent actions grouped as an M3E connected pair. */
@Composable
private fun StepperGroup(downLabel: String, downText: String, onDown: () -> Unit, upLabel: String, upText: String, onUp: () -> Unit) {
    val down = remember { MutableInteractionSource() }
    val up = remember { MutableInteractionSource() }
    ButtonGroup(Modifier.fillMaxWidth()) {
        FilledTonalButton(onClick = onDown, interactionSource = down,
            modifier = Modifier.weight(1f).animateWidth(down).semantics { contentDescription = downLabel },
            label = { Text(downText, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) })
        FilledTonalButton(onClick = onUp, interactionSource = up,
            modifier = Modifier.weight(1f).animateWidth(up).semantics { contentDescription = upLabel },
            label = { Text(upText, textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth()) })
    }
}
