package club.cred.brink

import android.app.Application
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrinkWidgetArtTest {
    @Test fun artworkPaletteKeepsReadableInkAndAccentInBothModes() {
        val orange = androidx.compose.ui.graphics.Color(0xFFE8711C)
        for (night in listOf(false, true)) {
            val p = BrinkWidgetArt.fromFamily(orange, androidx.compose.ui.graphics.Color.hsv(25f, .3f, .98f),
                androidx.compose.ui.graphics.Color(0xFFB8520A), night)
            fun c(v: Int) = androidx.compose.ui.graphics.Color(v)
            assertTrue(BrinkArtworkTones.readable(c(p.surface), c(p.ink)))
            assertTrue(BrinkArtworkTones.contrast(c(p.surface), c(p.accent)) >= 3f)
            assertTrue(BrinkArtworkTones.contrast(c(p.accent), c(p.onAccent)) >= 3f)
        }
    }
    @Test fun cookieArtworkIsSquareTransparentAtCornersAndReusedForTheSameSource() {
        val source = android.graphics.Bitmap.createBitmap(160, 120, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF3366CC.toInt()) }
        val shaped = BrinkWidgetArt.cookie(source)!!
        assertEquals(120, shaped.width); assertEquals(120, shaped.height)
        assertEquals(0, shaped.getPixel(1, 1) ushr 24)
        assertEquals(0xFF, shaped.getPixel(60, 60) ushr 24)
        assertSame(shaped, BrinkWidgetArt.cookie(source))
    }
}
