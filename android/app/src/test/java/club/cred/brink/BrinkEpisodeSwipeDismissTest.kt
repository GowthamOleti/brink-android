package club.cred.brink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkEpisodeSwipeDismissTest {
    @Test fun onlyAClearDownwardPullReachesTheDismissThreshold() {
        assertTrue(BrinkEpisodeSwipeDismiss.reached(20f, 80f, 72f))
        assertFalse(BrinkEpisodeSwipeDismiss.reached(20f, 40f, 72f))
        assertFalse(BrinkEpisodeSwipeDismiss.reached(0f, -90f, 72f))
        assertFalse(BrinkEpisodeSwipeDismiss.reached(70f, 80f, 72f))
    }

    @Test fun initialHorizontalOrUpwardMotionDoesNotBecomeDismissal() {
        assertTrue(BrinkEpisodeSwipeDismiss.conflicts(16f, 5f, 8f))
        assertTrue(BrinkEpisodeSwipeDismiss.conflicts(1f, -10f, 8f))
        assertFalse(BrinkEpisodeSwipeDismiss.conflicts(1f, -5f, 8f))
        assertFalse(BrinkEpisodeSwipeDismiss.conflicts(16f, 28f, 8f))
    }
}
