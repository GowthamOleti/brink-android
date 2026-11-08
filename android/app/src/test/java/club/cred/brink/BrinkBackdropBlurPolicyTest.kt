package club.cred.brink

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
}
