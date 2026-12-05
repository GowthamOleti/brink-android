package club.cred.brink

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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

/** Native determinate Material progress; seeking remains a Slider in the full player. */
@Composable
internal fun BrinkListeningProgress(positionMs: Long, durationMs: Long, modifier: Modifier = Modifier) {
    BrinkListeningProgress({ positionMs }, durationMs, modifier)
}

/** [positionMs] is read while drawing, so a ticking position redraws without recomposing. */
@Composable
internal fun BrinkListeningProgress(positionMs: () -> Long, durationMs: Long, modifier: Modifier = Modifier) {
    if (durationMs <= 0) return
    val progressLabel = stringResource(R.string.brink_episode_listening_progress)
    LinearProgressIndicator(progress = { (positionMs().toFloat() / durationMs).coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().semantics { contentDescription = progressLabel })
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
        if (started) BrinkListeningProgress({ live.value }, durationMs, modifier)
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
            LinearProgressIndicator(
                progress = { (position().toFloat() / ui.durationMs).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp).semantics { contentDescription = progressLabel },
                trackColor = MaterialTheme.colorScheme.secondaryContainer, gapSize = 0.dp, drawStopIndicator = {},
            )
        }
    }
}
