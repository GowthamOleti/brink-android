package club.cred.brink

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/** Use the normal heap budget; largeHeap would hide regressions on entry-level phones. */
internal data class BrinkDeviceProfile(val constrained: Boolean, val imageCacheBytes: Long) {
    val decorativeEffects: Boolean get() = !constrained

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
    return remember(context) { BrinkDeviceProfile.from(context) }
}
