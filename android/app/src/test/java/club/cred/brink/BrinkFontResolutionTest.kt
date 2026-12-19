package club.cred.brink

import android.app.Application
import android.content.res.Configuration
import android.graphics.Paint
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowPaint

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class, shadows = [BrinkFontResolutionTest.RecordingPaint::class])
class BrinkFontResolutionTest {
    @Implements(Paint::class)
    class RecordingPaint : ShadowPaint() {
        companion object { var axes: String? = null }

        @Implementation
        override fun setFontVariationSettings(settings: String?): Boolean {
            axes = settings
            return true
        }
    }

    @Test fun episodeTitleUsesSemiboldWithoutWeakeningAccessibilityBold() {
        val regular = brinkTypography()
        assertEquals(regular.headlineSmallEmphasized.copy(fontWeight = FontWeight.SemiBold), regular.brinkEpisodeTitle)
        assertEquals(regular.titleLargeEmphasized.copy(fontWeight = FontWeight.SemiBold), regular.brinkCarouselEpisodeTitle)
        val bold = brinkTypography(bold = true)
        assertEquals(bold.headlineSmallEmphasized, bold.brinkEpisodeTitle)
        assertEquals(bold.titleLargeEmphasized, bold.brinkCarouselEpisodeTitle)
    }

    @Suppress("DEPRECATION")
    @Test fun androidWeightAdjustmentReachesTheVariableFontOnce() {
        val app = RuntimeEnvironment.getApplication()
        val body = brinkTypography().bodyMedium
        assertEquals(FontWeight.Normal, body.fontWeight)
        for ((adjustment, expected) in listOf(0 to 400, 100 to 500, 300 to 700)) {
            val config = Configuration(app.resources.configuration).apply { fontWeightAdjustment = adjustment }
            app.resources.updateConfiguration(config, app.resources.displayMetrics)
            RecordingPaint.axes = null
            createFontFamilyResolver(app).resolve(body.fontFamily, body.fontWeight!!).value
            assertEquals("'wght' $expected, 'opsz' 14.0, 'ROND' 0.0", RecordingPaint.axes)
        }
    }
}
