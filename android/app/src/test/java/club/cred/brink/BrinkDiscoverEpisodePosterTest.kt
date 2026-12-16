package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkDiscoverEpisodePosterTest {
    @Test fun wholePosterAndDoubleDigitFitInsidePhoneMargins() {
        for (width in listOf(260f, 288f, 360f, 390f, 480f)) {
            val layout = brinkChartPosterGeometry(width, false)
            assertTrue(layout.width + layout.numeral(10).leading <= width)
            assertTrue(layout.numeral(1).leading <= layout.numeral(10).leading)
            assertTrue(layout.overlap <= 24f)
        }
    }

    @Test fun posterUsesIosRegularAndAccessibilityWidthCaps() {
        assertEquals(340f, brinkChartPosterGeometry(700f, false).width)
        assertEquals(440f, brinkChartPosterGeometry(700f, true).width)
        assertEquals(24f, brinkChartPosterGeometry(700f, true).overlap)
    }

    @Test fun phoneUsesIosViewportFormulaAndNumeralScale() {
        val layout = brinkChartPosterGeometry(360f, false)
        assertEquals(280.8f, layout.width, .01f)
        assertEquals(132, layout.numeral(1).fontSize)
        assertEquals(113, layout.numeral(10).fontSize)
        assertEquals(44, layout.numeral(1).leading)
        assertEquals(79, layout.numeral(10).leading)
    }
}
