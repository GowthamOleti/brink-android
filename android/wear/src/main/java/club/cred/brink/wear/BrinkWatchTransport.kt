package club.cred.brink.wear

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.CircularProgressIndicator
import androidx.wear.compose.material3.FilledIconButton
import androidx.wear.compose.material3.IconButtonDefaults
import androidx.wear.compose.material3.OutlinedIconButton

@Composable
internal fun BrinkWatchTransport(
    pauses: Boolean,
    enabled: Boolean,
    positionMs: Long,
    durationMs: Long,
    onBack: () -> Unit,
    onToggle: () -> Unit,
    onForward: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically) {
        OutlinedIconButton(onClick = onBack, enabled = enabled, shapes = IconButtonDefaults.animatedShapes()) {
            WatchIcon(R.drawable.ic_skip_back, stringResource(R.string.brink_watch_skip_back))
        }
        Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
            if (durationMs > 0) CircularProgressIndicator(
                progress = { (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) },
                modifier = Modifier.matchParentSize(), strokeWidth = 3.dp, startAngle = 140f, endAngle = 400f,
            )
            FilledIconButton(onClick = onToggle, enabled = enabled, modifier = Modifier.size(58.dp),
                shapes = IconButtonDefaults.animatedShapes()) {
                WatchIcon(if (pauses) R.drawable.ic_pause else R.drawable.ic_play,
                    stringResource(if (pauses) R.string.brink_watch_pause else R.string.brink_watch_play), Modifier.size(30.dp))
            }
        }
        OutlinedIconButton(onClick = onForward, enabled = enabled, shapes = IconButtonDefaults.animatedShapes()) {
            WatchIcon(R.drawable.ic_skip_forward, stringResource(R.string.brink_watch_skip_forward))
        }
    }
}
