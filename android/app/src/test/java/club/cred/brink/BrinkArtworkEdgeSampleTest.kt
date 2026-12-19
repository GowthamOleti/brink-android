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

    @Test fun coverFadeFollowsTopChangesEvenWhenBottomStaysTheSame() {
        val bottom = Color(blue)
        for (top in listOf(Color(red), Color(green))) {
            val stops = brinkCoverEdgeStops(top, bottom)
            assertEquals(0f to top, stops.first())
            assertEquals(1f to bottom, stops.last())
            assertTrue(stops[1].second.alpha in 0.34f..0.36f)
            assertEquals(.05f to top.copy(alpha = 0f), stops[2])
            assertEquals(.95f to bottom.copy(alpha = 0f), stops[3])
        }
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
