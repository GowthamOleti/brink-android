package club.cred.brink

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.preferredFrameRate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs

internal data class BrinkRatePoint(val speed: Float, val fps: Float)

internal fun brinkScrollRate(points: List<BrinkRatePoint>, dpPerSecond: Float): Float {
    if (dpPerSecond <= 0f || !dpPerSecond.isFinite()) return 0f
    return (points.lastOrNull { dpPerSecond >= it.speed } ?: points.firstOrNull())?.fps ?: 0f
}

/** Observe actual consumed distance, including flings, without consuming any of the gesture. */
private class ScrollRateObserver(private val scope: CoroutineScope, private val density: Float,
    private val points: List<BrinkRatePoint>) : NestedScrollConnection {
    var request by mutableFloatStateOf(0f)
        private set
    private var pixels = 0f
    private var job: Job? = null

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y == 0f) return Offset.Zero
        pixels += abs(consumed.y)
        if (job?.isActive != true) job = scope.launch {
            var last = withFrameNanos { it }
            pixels = 0f
            var idle = 0L
            while (idle < 90_000_000L) {
                val now = withFrameNanos { it }
                val elapsed = (now - last).coerceAtLeast(1L)
                if (elapsed < 40_000_000L) continue
                last = now
                if (pixels > 0f) {
                    request = brinkScrollRate(points, pixels / density * 1e9f / elapsed)
                    pixels = 0f
                    idle = 0L
                } else idle += elapsed
            }
            request = 0f
        }
        return Offset.Zero
    }

    fun dispose() { job?.cancel() }
}

internal fun Modifier.brinkVelocityRate(): Modifier {
    if (Build.VERSION.SDK_INT < 37) return this
    return composed {
        if (!rememberBrinkDeviceProfile().decorativeEffects) return@composed this
        val view = LocalView.current
        val density = LocalDensity.current.density
        val scope = rememberCoroutineScope()
        var points by remember(view) { mutableStateOf(emptyList<BrinkRatePoint>()) }
        DisposableEffect(view) {
            val manager = view.context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            fun refresh() {
                points = runCatching {
                    view.display?.frameRateVelocityMapping.orEmpty().map {
                        BrinkRatePoint(it.dpPerSecond, it.framePerSecond)
                    }.filter { it.speed.isFinite() && it.fps.isFinite() && it.fps > 0 }.sortedBy { it.speed }
                }.getOrDefault(emptyList())
            }
            val listener = object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(id: Int) = Unit
                override fun onDisplayRemoved(id: Int) = Unit
                override fun onDisplayChanged(id: Int) { if (id == view.display?.displayId) refresh() }
            }
            refresh()
            manager.registerDisplayListener(listener, Handler(Looper.getMainLooper()))
            onDispose { manager.unregisterDisplayListener(listener) }
        }
        if (points.isEmpty()) return@composed this
        val observer = remember(points, density) { ScrollRateObserver(scope, density, points) }
        DisposableEffect(observer) { onDispose { observer.dispose() } }
        val observed = nestedScroll(observer)
        if (observer.request > 0f) observed.preferredFrameRate(observer.request) else observed
    }
}
