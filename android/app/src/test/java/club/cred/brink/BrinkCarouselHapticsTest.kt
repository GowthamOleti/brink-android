package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkCarouselHapticsTest {
    @Test fun initialLayoutAndInertialScrollingAreSilent() {
        val h = BrinkCarouselHaptics()
        assertNull(h.sample("a", .1f, false, 0))
        assertNull(h.sample("a", .3f, false, 20))
        assertNull(h.sample("a", 1f, false, 40))
    }
    @Test fun continuedDragUpdatesIntensityInsteadOfOnlyStartingAnEnvelope() {
        val h = BrinkCarouselHaptics()
        h.sample("a", .1f, false, 0)
        assertNotNull(h.sample("a", .2f, true, 32))
        assertNotNull(h.sample("a", .4f, true, 64))
        assertNotNull(h.sample("a", .6f, true, 96))
    }
    @Test fun releaseAndStationaryCardProduceNoFurtherUpdates() {
        val h = BrinkCarouselHaptics()
        h.sample("a", .1f, false, 0)
        assertNotNull(h.sample("a", .2f, true, 32))
        assertNull(h.sample("a", .4f, false, 64))
        assertNull(h.sample("a", .4f, true, 96))
    }
    @Test fun fasterStretchHasMoreIntensity() {
        fun amplitude(time: Long) = BrinkCarouselHaptics().let {
            it.sample("a", .1f, false, 0); it.sample("a", .2f, true, time)!!
        }
        assertTrue(amplitude(16) > amplitude(80))
    }
    @Test fun shrinkingNeighbourAndHighFrequencySamplesDoNotCompete() {
        val h = BrinkCarouselHaptics()
        h.sample("a", .8f, false, 0); h.sample("b", .1f, false, 0)
        assertNull(h.sample("a", .6f, true, 32))
        assertNotNull(h.sample("b", .3f, true, 32))
        assertNull(h.sample("b", .4f, true, 40))
        assertNotNull(h.sample("b", .6f, true, 72))
    }
    @Test fun invalidGeometryAndStaleSamplesAreSilent() {
        val h = BrinkCarouselHaptics()
        assertNull(h.sample("a", Float.NaN, true, 0))
        h.sample("a", .1f, false, 0)
        assertNull(h.sample("a", .4f, true, 1000))
    }
}
