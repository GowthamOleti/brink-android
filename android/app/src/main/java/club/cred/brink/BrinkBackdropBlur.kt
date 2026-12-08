package club.cred.brink

import android.app.ActivityManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.os.Build
import android.os.PowerManager
import android.view.View
import android.view.WindowManager
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.content.ContextCompat
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeSourceRetention
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.hazeBlur
import java.util.function.Consumer

/** Pure admission policy: effects never compete with a constrained device or memory pressure. */
internal object BrinkBackdropBlurPolicy {
    fun enabled(sdk: Int, constrained: Boolean, memoryPressure: Boolean, powerSave: Boolean,
                systemBlurEnabled: Boolean): Boolean =
        sdk >= 31 && !constrained && !memoryPressure && !powerSave && systemBlurEnabled

    fun canSample(enabled: Boolean, ownerWindow: Any?, currentWindow: Any?): Boolean =
        enabled && ownerWindow != null && ownerWindow === currentWindow

    /** Only critical foreground pressure turns off blur; routine background or moderate trims keep it on. */
    fun disablesOnTrimMemory(level: Int): Boolean =
        level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
}

@Stable
internal class BrinkBackdropBlurState internal constructor(
    internal val ownerRoot: View? = null,
    private val sdk: Int = 0,
    private val constrained: Boolean = true,
) {
    internal val haze = HazeState()
    internal var powerSave by mutableStateOf(true)
    internal var systemBlurEnabled by mutableStateOf(false)
    // Release effects under pressure; reconsider once when returning to the foreground.
    internal var memoryPressure by mutableStateOf(false)
    val enabled: Boolean get() = BrinkBackdropBlurPolicy.enabled(
        sdk, constrained, memoryPressure, powerSave, systemBlurEnabled,
    )
}

internal val LocalBrinkBackdropBlur = staticCompositionLocalOf { BrinkBackdropBlurState() }

@Composable
internal fun rememberBrinkBackdropBlurState(): BrinkBackdropBlurState {
    val context = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val root = LocalView.current.rootView
    val profile = rememberBrinkDeviceProfile()
    val state = remember(root, profile) { BrinkBackdropBlurState(root, Build.VERSION.SDK_INT, profile.constrained) }
    DisposableEffect(context, state, lifecycle) {
        val recovery = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && state.memoryPressure) {
                val info = ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java)?.let { manager ->
                    manager.getMemoryInfo(info)
                    if (!info.lowMemory) state.memoryPressure = false
                }
            }
        }
        lifecycle.addObserver(recovery)
        val power = context.getSystemService(PowerManager::class.java)
        val windows = context.getSystemService(WindowManager::class.java)
        state.powerSave = power?.isPowerSaveMode != false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                state.powerSave = power?.isPowerSaveMode != false
            }
        }
        ContextCompat.registerReceiver(context, receiver, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
        val memory = object : ComponentCallbacks2 {
            override fun onConfigurationChanged(newConfig: Configuration) = Unit
            override fun onLowMemory() { state.memoryPressure = true }
            override fun onTrimMemory(level: Int) {
                if (BrinkBackdropBlurPolicy.disablesOnTrimMemory(level)) {
                    state.memoryPressure = true
                }
            }
        }
        context.registerComponentCallbacks(memory)
        val listener = Consumer<Boolean> { state.systemBlurEnabled = it }
        var observingBlur = false
        if (Build.VERSION.SDK_INT >= 31 && !profile.constrained) {
            try {
                state.systemBlurEnabled = windows?.isCrossWindowBlurEnabled == true
                windows?.addCrossWindowBlurEnabledListener(ContextCompat.getMainExecutor(context), listener)
                observingBlur = windows != null
            } catch (_: RuntimeException) {
                state.systemBlurEnabled = false
            }
        }
        onDispose {
            lifecycle.removeObserver(recovery)
            context.unregisterReceiver(receiver)
            context.unregisterComponentCallbacks(memory)
            if (Build.VERSION.SDK_INT >= 31 && observingBlur) {
                try { windows?.removeCrossWindowBlurEnabledListener(listener) } catch (_: RuntimeException) { }
            }
        }
    }
    return state
}

/**
 * Apply only to page content beneath floating surfaces, never their controls. No shared full-screen buffer.
 *
 * Haze samples the page again only when the source node draws: it records the page, bumps the area's content
 * version and, on the next frame, every frosted surface re-records its blur, so the bars' blurred layers are
 * rendered again. Without a layer of its own the page was recorded straight into the window's display list, and any
 * draw change anywhere in the window (a layer invalidation calls AndroidComposeView.invalidate()) ran the source
 * again and re-blurred both bars, even for changes nowhere near them. The plain layer in front of the source keeps
 * the page in its own display list: it is recorded again only when the page itself changes. It has no offscreen
 * buffer (the compositing strategy stays Auto), so it costs one RenderNode.
 */
internal fun Modifier.brinkBackdropSource(state: BrinkBackdropBlurState): Modifier =
    if (state.enabled) graphicsLayer().hazeSource(state.haze) else this

@Composable
private fun backdropAvailable(state: BrinkBackdropBlurState): Boolean =
    BrinkBackdropBlurPolicy.canSample(state.enabled, state.ownerRoot, LocalView.current.rootView)

/** Source-backed blur processes the capsule background; descendants remain sharp. */
@Composable
internal fun Modifier.brinkFrostedSurface(shape: Shape, tint: Color): Modifier {
    val state = LocalBrinkBackdropBlur.current
    val clipped = clip(shape)
    if (!backdropAvailable(state)) return clipped.background(tint.copy(alpha = 1f))
    val input = remember(state) { HazeInput.Sources(state.haze, retention = HazeSourceRetention.ClearWhenUnavailable) }
    val backdropBase = MaterialTheme.colorScheme.background.copy(alpha = 1f)
    val style = remember(backdropBase) {
        HazeBlurStyle {
            blurRadius(20.dp)
            noiseFactor(0f)
            backgroundColor(backdropBase)
        }
    }
    return clipped.hazeBlur(input, style, HazePerformanceMode.Performance)
        .background(tint.copy(alpha = .74f))
}

/** Local-source blur for controls floating directly over a sibling surface (such as hero artwork). */
@Composable
internal fun Modifier.brinkFrostedSurface(shape: Shape, tint: Color, source: HazeState): Modifier {
    val state = LocalBrinkBackdropBlur.current
    val clipped = clip(shape)
    if (!state.enabled) return clipped.background(tint.copy(alpha = .92f))
    val input = remember(source) { HazeInput.Sources(source, retention = HazeSourceRetention.ClearWhenUnavailable) }
    val style = remember { HazeBlurStyle { blurRadius(18.dp); noiseFactor(0f) } }
    return clipped.hazeBlur(input, style, HazePerformanceMode.Performance)
        .background(tint.copy(alpha = .56f))
}

/** Dialogs and popup windows require their own host/source; otherwise retain an opaque container. */
@Composable
internal fun brinkFloatingContainerColor(fallback: Color): Color =
    if (backdropAvailable(LocalBrinkBackdropBlur.current)) Color.Transparent else fallback.copy(alpha = 1f)

/** How far the app behind a dialog or sheet is blurred while it is open. */
internal val BrinkWindowBlurBehindRadius = 24.dp

/**
 * The blur-behind radius for a modal window, or zero where cross-window blur is off (API < 31, the system or battery
 * setting, memory pressure) or the device is constrained, leaving the plain scrim.
 */
@Composable
internal fun brinkWindowBlurBehindRadius(): Dp =
    if (LocalBrinkBackdropBlur.current.enabled) BrinkWindowBlurBehindRadius else 0.dp

/**
 * Blurs the app behind the modal window hosting this composition (a Material bottom sheet, which has no blur
 * property of its own). Call it inside the window's content; it does nothing outside a dialog window.
 */
@Composable
internal fun BrinkModalWindowBlurBehind(radius: Dp) {
    if (Build.VERSION.SDK_INT < 31 || radius <= 0.dp) return
    val view = LocalView.current
    val px = with(LocalDensity.current) { radius.roundToPx() }
    DisposableEffect(view, px) {
        val window = generateSequence(view.parent) { it.parent }
            .filterIsInstance<DialogWindowProvider>().firstOrNull()?.window
            ?: (view as? DialogWindowProvider)?.window
        if (window != null) {
            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            window.attributes = window.attributes.also { it.blurBehindRadius = px }
        }
        onDispose { }
    }
}
