package club.cred.brink

import androidx.compose.ui.graphics.Color
import org.junit.Assert.*
import org.junit.Test

class BrinkArtworkEdgeSampleTest {
    private val red = 0xFFD5303C.toInt()
    private val blue = 0xFF306BCC.toInt()
    private val green = 0xFF36BA55.toInt()

    @Test fun showSamplesOnlyOuterFivePercentEvenWhenInteriorIsDifferent() {
        val width = 32
        val height = 100
        val source = IntArray(width * height) { i ->
            when (i / width) {
                in 0..4 -> red
                in 95..99 -> blue
                else -> green
            }
        }
        val edges = BrinkArtworkEdgeSample.sample(source, width, height, percent = 5)
        assertEquals(Color(red), edges.top)
        assertEquals(Color(blue), edges.bottom)
        assertNotEquals(edges.bottom, BrinkArtworkEdgeSample.playerAmbient(source))
    }

    @Test fun playerKeepsLongerLowerBandAndIgnoresBlankMarginsForAmbient() {
        val width = 40
        val height = 100
        val pixels = IntArray(width * height) { i ->
            when (i / width) {
                95 -> if (i % width < width / 2) green else blue
                in 96..99 -> blue
                in 90..94 -> green
                in 24..39 -> red
                else -> 0xFFFFFFFF.toInt()
            }
        }
        assertEquals(Color(blue), BrinkArtworkEdgeSample.sample(pixels, width, height, 5).bottom)
        assertEquals(Color(green), BrinkArtworkEdgeSample.sample(pixels, width, height, 10).bottom)
        val ambient = requireNotNull(BrinkArtworkEdgeSample.playerAmbient(pixels))
        assertTrue(ambient.red > ambient.green && ambient.red > ambient.blue)
        assertTrue(ambient.red > Color(red).red)
        assertNull(BrinkArtworkEdgeSample.playerAmbient(intArrayOf(0, 0xFFFFFFFF.toInt(), 0xFF101010.toInt())))
    }

    @Test fun darkTitleShadowOnlyYieldsToMatchingVividCorners() {
        val width = 40
        val height = 20
        val source = IntArray(width * height) { red }
        val offset = (height - 1) * width
        for (x in 2..37) source[offset + x] = 0xFF161616.toInt()
        for (x in listOf(0, 1, 38, 39)) source[offset + x] = blue
        assertEquals(Color(blue), BrinkArtworkEdgeSample.sample(source, width, height, 5).bottom)
        source[offset + 38] = red
        source[offset + 39] = red
        assertEquals(Color(0xFF161616), BrinkArtworkEdgeSample.sample(source, width, height, 5).bottom)
    }

    @Test fun transparentEdgeDoesNotUseOtherSide() {
        val pixels = IntArray(100) { if (it < 10) 0x12FF0000 else blue }
        val edges = BrinkArtworkEdgeSample.sample(pixels, 10, 10, 5)
        assertNull(edges.top)
        assertEquals(Color(blue), edges.bottom)
    }
}

class BrinkHeroRevealTest {
    @Test fun artworkOnlyAtRestAndTextFadesInDuringExpansion() {
        assertEquals(0f, BrinkHeroReveal.alpha(0f), 0f)
        assertEquals(0f, BrinkHeroReveal.alpha(.05f), 0f)
        assertTrue(BrinkHeroReveal.alpha(.10f) in 0.01f..0.20f)
        assertTrue(BrinkHeroReveal.alpha(.40f) > BrinkHeroReveal.alpha(.10f))
        assertEquals(1f, BrinkHeroReveal.alpha(1f), 0f)
    }
}
