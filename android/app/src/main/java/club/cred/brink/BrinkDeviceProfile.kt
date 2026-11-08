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
        fun forMemory(lowRam: Boolean, memoryClassMb: Int): BrinkDeviceProfile {
            val constrained = lowRam || memoryClassMb <= 128
            val heapBytes = memoryClassMb.coerceAtLeast(16).toLong() * 1024 * 1024
            return BrinkDeviceProfile(constrained, minOf(heapBytes / 16, (if (constrained) 8L else 24L) * 1024 * 1024))
        }

        fun from(context: Context): BrinkDeviceProfile {
            val manager = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            return forMemory(manager.isLowRamDevice, manager.memoryClass)
        }
    }
}

@Composable
internal fun rememberBrinkDeviceProfile(): BrinkDeviceProfile {
    val context = LocalContext.current.applicationContext
    return remember(context) { BrinkDeviceProfile.from(context) }
}
