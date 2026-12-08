package club.cred.brink

import android.content.ComponentCallbacks2
import org.junit.Assert.*
import org.junit.Test

class BrinkBackdropBlurPolicyTest {
    @Test fun admitsOnlySupportedUnconstrainedHealthyDevices() {
        assertTrue(BrinkBackdropBlurPolicy.enabled(37, false, false, false, true))
        assertTrue(BrinkBackdropBlurPolicy.enabled(31, false, false, false, true))
        assertFalse(BrinkBackdropBlurPolicy.enabled(30, false, false, false, true))
        assertFalse(BrinkBackdropBlurPolicy.enabled(37, true, false, false, true))
        assertFalse(BrinkBackdropBlurPolicy.enabled(37, false, true, false, true))
        assertFalse(BrinkBackdropBlurPolicy.enabled(37, false, false, true, true))
        assertFalse(BrinkBackdropBlurPolicy.enabled(37, false, false, false, false))
    }

    @Test fun separateWindowsAndMissingProvidersAlwaysUseOpaqueFallback() {
        val root = Any()
        assertTrue(BrinkBackdropBlurPolicy.canSample(true, root, root))
        assertFalse(BrinkBackdropBlurPolicy.canSample(true, root, Any()))
        assertFalse(BrinkBackdropBlurPolicy.canSample(true, null, root))
        assertFalse(BrinkBackdropBlurPolicy.canSample(true, null, null))
        assertFalse(BrinkBackdropBlurPolicy.canSample(false, root, root))
    }

    @Test fun onlyCriticalForegroundMemoryTrimDisablesBlur() {
        assertTrue(BrinkBackdropBlurPolicy.disablesOnTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL))
        assertFalse(BrinkBackdropBlurPolicy.disablesOnTrimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW))
        assertFalse(BrinkBackdropBlurPolicy.disablesOnTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertFalse(BrinkBackdropBlurPolicy.disablesOnTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND))
        assertFalse(BrinkBackdropBlurPolicy.disablesOnTrimMemory(ComponentCallbacks2.TRIM_MEMORY_MODERATE))
    }
}
