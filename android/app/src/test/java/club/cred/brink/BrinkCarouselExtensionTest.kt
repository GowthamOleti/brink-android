package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkCarouselExtensionTest {
    @Test fun stretchPreservesLeftAndRightThroughTheDetails() {
        val pixels = IntArray(96) { i ->
            when {
                i < 48 -> 0xffff0000.toInt()
                else -> 0xff00ff00.toInt()
            }
        }
        val strip = carouselExtensionPixels(pixels)
        assertEquals(96 * 106, strip.size)
        assertEquals(0xff0000, strip[10 * 96] and 0xffffff)
        assertEquals(0x00ff00, strip[11 * 96 - 1] and 0xffffff)
        assertEquals(0x00ff00, strip.last() and 0xffffff)
        assertEquals(0xff0000, strip[105 * 96] and 0xffffff)
        assertEquals(strip[10 * 96], strip[10 * 96 + 1])
        assertTrue(strip[10 * 96 + 48] shr 16 and 255 in 1..254)
        assertEquals(0, strip.first() ushr 24)
        assertTrue(strip[22 * 96] ushr 24 in 30..40)
    }

    @Test fun whiteBorderNeverCreatesABrightStripeAtTheTitle() {
        val strip = carouselExtensionPixels(IntArray(96) { -1 })
        val alpha = (0 until 106).map { strip[it * 96] ushr 24 }
        assertTrue(alpha.all { it <= 36 })
        assertTrue(alpha.zipWithNext().all { (a, b) -> b - a in 0..6 })
        assertEquals(alpha[10], alpha.last())
    }

    @Test fun transparentCoverLeavesPageVisible() {
        assertTrue(carouselExtensionPixels(IntArray(96)).all { it == 0 })
    }
}
