package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkProgressiveBlurPolicyTest {
    @Test fun restingPageCarriesNoEffect() {
        assertEquals(0f, BrinkProgressiveBlurPolicy.progress(0, 0, 300f))
    }

    @Test fun easesInInSteps() {
        assertEquals(.25f, BrinkProgressiveBlurPolicy.progress(0, 1, 300f))
        assertEquals(.5f, BrinkProgressiveBlurPolicy.progress(0, 150, 300f))
        assertEquals(1f, BrinkProgressiveBlurPolicy.progress(0, 299, 300f))
        assertEquals(1f, BrinkProgressiveBlurPolicy.progress(0, 900, 300f))
        assertEquals(1f, BrinkProgressiveBlurPolicy.progress(3, 0, 300f))
    }

    @Test fun nativeBlurNeedsApi33AndTheBackdropPolicy() {
        assertTrue(BrinkProgressiveBlurPolicy.available(33, true))
        assertFalse(BrinkProgressiveBlurPolicy.available(32, true))
        assertFalse(BrinkProgressiveBlurPolicy.available(37, false))
    }
}
