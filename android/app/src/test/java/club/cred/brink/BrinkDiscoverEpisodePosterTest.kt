package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkDiscoverEpisodePosterTest {
    @Test fun homePostersAreLargerWithRoomForTheNextCard() {
        for (width in listOf(320f, 360f, 392f, 432f)) {
            for (accessible in listOf(false, true)) {
                val card = brinkHomePosterGeometry(width, accessible)
                assertTrue(card.width > brinkChartPosterGeometry(width - 32f, accessible).width)
                assertEquals(40f, width - 16f - card.width - 8f, .01f)
                assertEquals(width - 32f, brinkHomePosterGeometry(width, accessible, single = true).width, .01f)
            }
        }
        assertEquals(400f, brinkHomePosterGeometry(900f, false).width, .01f)
        assertEquals(480f, brinkHomePosterGeometry(900f, true).width, .01f)
    }

    @Test fun wholePosterAndDoubleDigitFitInsidePhoneMargins() {
        for (width in listOf(260f, 288f, 360f, 390f, 480f)) {
            val layout = brinkChartPosterGeometry(width, false)
            assertTrue(layout.width + layout.leading(10) <= width)
            assertTrue(layout.leading(1) <= layout.leading(10))
            assertTrue(layout.overlap <= 24f)
        }
    }

    @Test fun posterUsesIosRegularAndAccessibilityWidthCaps() {
        assertEquals(340f, brinkChartPosterGeometry(700f, false).width)
        assertEquals(440f, brinkChartPosterGeometry(700f, true).width)
        assertEquals(24f, brinkChartPosterGeometry(700f, true).overlap)
    }

    @Test fun phoneUsesSharedRankWidthWithoutChangingThePoster() {
        val layout = brinkChartPosterGeometry(360f, false)
        assertEquals(280.8f, layout.width, .01f)
        assertEquals(60, layout.leading(1))
        assertEquals(79, layout.leading(10))
    }

    @Test fun cardCoversOnlyTheTrailingEdgeOfTheInkInBothDirections() {
        for (width in listOf(34f, 68f, 87f)) {
            val leading = if (width > 68f) 79f else 60f
            val center = brinkRankCenter(leading, width, 12f, false)
            val mirrored = brinkRankCenter(leading, width, 12f, true)
            val hidden = center + width / 2f - leading
            assertTrue(hidden > 0f && hidden <= 12.01f)
            assertTrue(hidden <= width * .18f)
            assertTrue(center >= width / 2f)
            assertEquals(leading + 12f, center + mirrored, .01f)
        }
    }

    @Test fun narrowRanksAndDoubleDigitsKeepTheSameVisibleHeight() {
        for (width in listOf(48f, 60f, 71f)) {
            for ((w, h) in listOf(37 to 92, 65 to 97, 126 to 98)) {
                val scale = brinkRankScale(width, 112f, w, h)
                assertEquals(112f, h * scale.y, .01f)
                assertTrue(w * scale.x <= width + .01f)
                assertTrue(scale.x <= scale.y)
            }
        }
    }
}
