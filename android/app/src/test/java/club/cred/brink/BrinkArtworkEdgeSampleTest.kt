package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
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
        val swatch = requireNotNull(BrinkArtworkTones.sample(source, width, height, width.toFloat() / height))
        assertEquals(green, swatch.playerAmbient?.toArgb())
    }

    @Test fun inboxExtensionEndsAtTheSampledTopEdgeInBothThemes() {
        val pixels = IntArray(100 * 10) { index -> if (index / 10 < 5) red else blue }
        val top = requireNotNull(BrinkArtworkEdgeSample.sample(pixels, 10, 100, 5).top)

        val light = brinkInboxHeroExtensionColors(top, Color.White)
        val dark = brinkInboxHeroExtensionColors(top, Color.Black)
        assertEquals(Color(red), light.last())
        assertEquals(light.last(), dark.last())
        assertTrue(light.first().red > dark.first().red)
        assertTrue(light.first().green > top.green)
        assertTrue(dark.first().red < top.red)
        assertTrue((light + dark).all { it.alpha == 1f })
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
        val swatch = requireNotNull(BrinkArtworkTones.sample(pixels, width, height, width.toFloat() / height))
        assertEquals(red, swatch.playerAmbient?.toArgb())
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
        assertEquals(0f, BrinkHeroReveal.alpha(.30f), 0f)
        assertTrue(BrinkHeroReveal.alpha(.45f) in 0.15f..0.35f)
        assertTrue(BrinkHeroReveal.alpha(.65f) > BrinkHeroReveal.alpha(.45f))
        assertEquals(1f, BrinkHeroReveal.alpha(1f), 0f)
    }
}
