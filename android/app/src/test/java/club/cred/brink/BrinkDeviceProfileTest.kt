package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkDeviceProfileTest {
    @Test fun budgetScalesDownWithSmallHeaps() {
        for (heap in listOf(16, 32, 64, 128, 256, 512)) {
            val profile = BrinkDeviceProfile.forMemory(false, heap)
            assertTrue(profile.imageCacheBytes <= heap.toLong() * 1024 * 1024 / 16)
            assertTrue(profile.imageCacheBytes <= 24L * 1024 * 1024)
            assertEquals(heap <= 128, profile.constrained)
        }
    }
    @Test fun systemLowRamFlagDisablesDecorativeEffectsEvenWithLargerHeap() {
        val profile = BrinkDeviceProfile.forMemory(true, 256)
        assertFalse(profile.decorativeEffects)
        assertEquals(8L * 1024 * 1024, profile.imageCacheBytes)
    }
}
