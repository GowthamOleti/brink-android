package club.cred.brink

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics

/** Native determinate Material progress; seeking remains a Slider in the full player. */
@Composable
internal fun BrinkListeningProgress(positionMs: Long, durationMs: Long, modifier: Modifier = Modifier) {
    if (durationMs <= 0) return
    LinearProgressIndicator(progress = { (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().semantics { contentDescription = "Episode listening progress" })
}

@Composable
internal fun EpisodeListeningProgress(episode: Episode, state: BrinkState, modifier: Modifier = Modifier) {
    val current = state.current?.id == episode.id
    val duration = if (current && state.durationMs > 0) state.durationMs else episode.durationSeconds * 1000L
    val position = if (episode.id in state.completed) duration else if (current) state.positionMs else state.resumes[episode.id]?.positionMs ?: 0L
    if (position > 0) BrinkListeningProgress(position, duration, modifier)
}
