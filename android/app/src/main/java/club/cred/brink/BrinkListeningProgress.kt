package club.cred.brink

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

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
    LinearProgressIndicator(progress = { (positionMs().toFloat() / durationMs).coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().semantics { contentDescription = "Episode listening progress" })
}

@Composable
internal fun EpisodeListeningProgress(episode: Episode, state: BrinkState, modifier: Modifier = Modifier) {
    val current = state.current?.id == episode.id
    val duration = if (current && state.durationMs > 0) state.durationMs else episode.durationSeconds * 1000L
    if (current && episode.id !in state.completed) {
        val live = LocalBrinkPlaybackPosition.current
        val started by remember(live) { derivedStateOf { live.value > 0 } }
        if (started) BrinkListeningProgress({ live.value }, duration, modifier)
        return
    }
    val position = if (episode.id in state.completed) duration else state.resumes[episode.id]?.positionMs ?: 0L
    if (position > 0) BrinkListeningProgress(position, duration, modifier)
}
