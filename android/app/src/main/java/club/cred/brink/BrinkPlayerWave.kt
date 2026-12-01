package club.cred.brink

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.MotionDurationScale
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.coroutines.coroutineContext

internal fun brinkPlayerWaveActive(
    playing: Boolean,
    scrubbing: Boolean,
    foreground: Boolean,
    motionAllowed: Boolean,
): Boolean = playing && !scrubbing && foreground && motionAllowed

/** Only the expanded scrubber's drawing layer moves. Playback ticks and gestures still own its value. */
@Composable
internal fun rememberBrinkPlayerWaveActive(playing: Boolean, scrubbing: Boolean): Boolean {
    if (!rememberBrinkDeviceProfile().decorativeEffects) return false
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var animationsEnabled by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val scale = coroutineContext[MotionDurationScale]
        snapshotFlow { (scale?.scaleFactor ?: 1f) > 0f }.collect { animationsEnabled = it }
    }
    return brinkPlayerWaveActive(playing, scrubbing, lifecycle.isAtLeast(Lifecycle.State.RESUMED), animationsEnabled)
}
