package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkDeviceProfileTest {
    @Test fun simpleSlidesOnlyOnConstrainedDevicesWithMotionEnabled() {
        val small = BrinkDeviceProfile.forMemory(true, 128)
        assertTrue(small.simpleNavigation)
        assertFalse(small.decorativeEffects)
        assertFalse(small.copy(reduceMotion = true).simpleNavigation)
        assertFalse(small.copy(constrained = false).simpleNavigation)
    }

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
    @Test fun entryLevelPhonesWithRoomyHeapsAreStillConstrained() {
        val gib = 1024L * 1024 * 1024
        assertTrue(BrinkDeviceProfile.forMemory(false, 256, 3 * gib + gib / 2).constrained)
        assertTrue(BrinkDeviceProfile.forMemory(false, 192, 2 * gib).constrained)
        assertFalse(BrinkDeviceProfile.forMemory(false, 256, 6 * gib).constrained)
        assertTrue(BrinkDeviceProfile.forMemory(false, 512, 8 * gib).decorativeEffects)
        // Unknown total RAM falls back to the heap and low-RAM signals.
        assertFalse(BrinkDeviceProfile.forMemory(false, 256, 0).constrained)
    }
}
