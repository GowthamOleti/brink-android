@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.WavyProgressIndicatorDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * Live playback position of the current episode. It ticks while playing, so read `.value` only
 * in the smallest composable — or a draw/layout lambda — that shows it, never near the root.
 */
internal val LocalBrinkPlaybackPosition = staticCompositionLocalOf<State<Long>> { mutableLongStateOf(0L) }

/**
 * Steps for a list row's progress bar: finer than a pixel on a phone-width bar, so the drawing looks continuous.
 * See [brinkProgressStep].
 */
internal const val BrinkBarProgressSteps = 1000

/**
 * [positionMs] of [durationMs] as a fraction, rounded down to whole 1/[steps].
 *
 * Material's progress indicators read their progress inside their semantics block. Fed the raw position, the
 * indicator's semantics changed on every playback tick (twice a second), and every semantics change in the window
 * makes an accessibility service or content capture rebuild and re-sort the window's whole semantics tree, even when
 * the indicator sits inside a row whose semantics are cleared. Read through a derived state of this, the semantics
 * and the drawing change only when the indicator would move by a step smaller than a pixel: every few seconds for a
 * long episode instead of every tick.
 */
internal fun brinkProgressStep(positionMs: Long, durationMs: Long, steps: Int): Float {
    if (durationMs <= 0L || steps <= 0) return 0f
    val fraction = (positionMs.toDouble() / durationMs).coerceIn(0.0, 1.0)
    return (kotlin.math.floor(fraction * steps) / steps).toFloat()
}

/** Native determinate Material progress; seeking remains a Slider in the full player. */
@Composable
internal fun BrinkListeningProgress(positionMs: Long, durationMs: Long, modifier: Modifier = Modifier, active: Boolean = false) {
    BrinkListeningProgress({ positionMs }, durationMs, modifier, active)
}

/** [positionMs] is read while drawing, so a ticking position redraws without recomposing. */
@Composable
internal fun BrinkListeningProgress(positionMs: () -> Long, durationMs: Long, modifier: Modifier = Modifier, active: Boolean = false) {
    if (durationMs <= 0) return
    val progressLabel = stringResource(R.string.brink_episode_listening_progress)
    val step = remember(positionMs, durationMs) {
        derivedStateOf { brinkProgressStep(positionMs(), durationMs, BrinkBarProgressSteps) }
    }
    if (rememberBrinkDeviceProfile().decorativeEffects) {
        LinearWavyProgressIndicator(
            progress = { step.value },
            modifier = modifier.fillMaxWidth().semantics { contentDescription = progressLabel },
            waveSpeed = if (active) WavyProgressIndicatorDefaults.LinearDeterminateWavelength else 0.dp,
        )
    } else {
        LinearProgressIndicator(progress = { step.value },
            modifier = modifier.fillMaxWidth().semantics { contentDescription = progressLabel })
    }
}

@Composable
internal fun EpisodeListeningProgress(episode: Episode, state: BrinkState, modifier: Modifier = Modifier) {
    val current = state.current?.id == episode.id
    val duration = if (current && state.durationMs > 0) state.durationMs else episode.durationSeconds * 1000L
    EpisodeListeningProgress(current, episode.id in state.completed, duration,
        state.resumes[episode.id]?.positionMs ?: 0L, modifier)
}

@Composable
internal fun EpisodeListeningProgress(current: Boolean, completed: Boolean, durationMs: Long, resumePositionMs: Long,
    modifier: Modifier = Modifier) {
    if (current && !completed) {
        val live = LocalBrinkPlaybackPosition.current
        val started by remember(live) { derivedStateOf { live.value > 0 } }
        if (started) BrinkListeningProgress({ live.value }, durationMs, modifier, active = true)
        return
    }
    val position = if (completed) durationMs else resumePositionMs
    if (position > 0) BrinkListeningProgress(position, durationMs, modifier)
}

@Composable
internal fun BrinkShowListeningProgress(ui: BrinkEpisodeRowUi, modifier: Modifier = Modifier) {
    if (ui.completed) return
    val live = LocalBrinkPlaybackPosition.current
    val position = remember(live, ui.active, ui.resumePositionMs) {
        { if (ui.active) live.value else ui.resumePositionMs }
    }
    val elapsed by remember(position, ui.durationMs) { derivedStateOf {
        val played = position()
        brinkDuration(if (ui.durationMs > 0) minOf(played, ui.durationMs) else played)
            .takeIf { played > 0 }
    } }
    val label = elapsed ?: return
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space75)) {
        Text(if (ui.durationMs > 0) stringResource(R.string.brink_show_listened, label, brinkDuration(ui.durationMs))
            else stringResource(R.string.brink_show_listened_unknown_duration, label),
            style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (ui.durationMs > 0) {
            val progressLabel = stringResource(R.string.brink_episode_listening_progress)
            val step = remember(position, ui.durationMs) {
                derivedStateOf { brinkProgressStep(position(), ui.durationMs, BrinkBarProgressSteps) }
            }
            if (rememberBrinkDeviceProfile().decorativeEffects) {
                LinearWavyProgressIndicator(
                    progress = { step.value },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = progressLabel },
                    trackColor = MaterialTheme.colorScheme.secondaryContainer,
                    waveSpeed = if (ui.active) WavyProgressIndicatorDefaults.LinearDeterminateWavelength else 0.dp,
                )
            } else {
                LinearProgressIndicator(
                    progress = { step.value },
                    modifier = Modifier.fillMaxWidth().height(4.dp).semantics { contentDescription = progressLabel },
                    trackColor = MaterialTheme.colorScheme.secondaryContainer, gapSize = 0.dp, drawStopIndicator = {},
                )
            }
        }
    }
}
