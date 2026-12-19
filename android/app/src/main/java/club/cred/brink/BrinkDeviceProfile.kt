package club.cred.brink

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Use the normal heap budget; largeHeap would hide regressions on entry-level phones. */
internal data class BrinkDeviceProfile(val constrained: Boolean, val imageCacheBytes: Long,
    /** Settings › Appearance › Reduce animations, or the system's Remove animations. Memory choices ignore it. */
    val reduceMotion: Boolean = false) {
    val decorativeEffects: Boolean get() = !constrained && !reduceMotion
    val simpleNavigation: Boolean get() = constrained && !reduceMotion
    /** Item placement and press morphs stay off on low-RAM phones and when motion is reduced. */
    val calmMotion: Boolean get() = constrained || reduceMotion

    companion object {
        @Volatile private var cached: BrinkDeviceProfile? = null
        /** Phones sold as 4 GB report a little under 4 GiB of total RAM; 4.5 GiB leaves headroom. */
        internal const val CONSTRAINED_TOTAL_RAM_BYTES = 4_608L * 1024 * 1024

        /**
         * isLowRamDevice is essentially Android Go only, and many 2–4 GB phones report a 192–256 MB
         * app heap, so total RAM is the signal that actually reaches entry-level hardware.
         */
        fun forMemory(lowRam: Boolean, memoryClassMb: Int, totalRamBytes: Long = Long.MAX_VALUE): BrinkDeviceProfile {
            val constrained = lowRam || memoryClassMb <= 128 || totalRamBytes in 1 until CONSTRAINED_TOTAL_RAM_BYTES
            val heapBytes = memoryClassMb.coerceAtLeast(16).toLong() * 1024 * 1024
            return BrinkDeviceProfile(constrained, minOf(heapBytes / 16, (if (constrained) 8L else 24L) * 1024 * 1024))
        }

        fun from(context: Context): BrinkDeviceProfile {
            cached?.let { return it }
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            val memory = ActivityManager.MemoryInfo().also(manager::getMemoryInfo)
            return forMemory(manager.isLowRamDevice, manager.memoryClass, memory.totalMem).also { cached = it }
        }

        internal fun clearForTests() {
            cached = null
        }
    }
}

@Composable
internal fun rememberBrinkDeviceProfile(): BrinkDeviceProfile {
    val context = LocalContext.current.applicationContext
    val base = remember(context) { BrinkDeviceProfile.from(context) }
    val reduce = rememberBrinkExperience().value.reduceAnimations || LocalBrinkSystemMotionOff.current
    return if (reduce) remember(base) { base.copy(reduceMotion = true) } else base
}

/** Developer options or Accessibility › Remove animations sets the animator scale to 0. */
internal fun brinkSystemAnimationsOff(context: android.content.Context): Boolean = runCatching {
    android.provider.Settings.Global.getFloat(context.contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

internal val LocalBrinkSystemMotionOff = compositionLocalOf { false }

@Composable
internal fun rememberSystemMotionOff(): Boolean {
    val context = LocalContext.current.applicationContext
    var off by remember(context) { mutableStateOf(brinkSystemAnimationsOff(context)) }
    LifecycleResumeEffect(context) {
        val observer = object : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) { off = brinkSystemAnimationsOff(context) }
        }
        val settings = android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.ANIMATOR_DURATION_SCALE)
        context.contentResolver.registerContentObserver(settings, false, observer)
        off = brinkSystemAnimationsOff(context)
        onPauseOrDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    return off
}
