package club.cred.brink.wear

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkWatchArtworkTest {
    @Test fun appleCoversAreRequestedAtOneHundredPixels() {
        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Podcasts/ab/cover.jpg/100x100bb.jpg",
            BrinkWatchArtwork.smallCover("https://is1-ssl.mzstatic.com/image/thumb/Podcasts/ab/cover.jpg/600x600bb.jpg"))
        val feedImage = "https://example.com/art/show-3000.jpg"
        assertEquals(feedImage, BrinkWatchArtwork.smallCover(feedImage))
    }

    @Test fun greyCoversStayMonochrome() {
        val pixels = IntArray(400) { if (it % 2 == 0) Color(0xFF808080).toArgb() else Color(0xFFF2F2F2).toArgb() }
        assertNull(BrinkWatchArtwork.family(pixels))
    }

    @Test fun aColourFamilyNeedsAFourteenthOfTheCover() {
        val pixels = IntArray(400) { if (it < 60) Color(0xFFD03A2F).toArgb() else Color(0xFF111111).toArgb() }
        val family = BrinkWatchArtwork.family(pixels)
        assertNotNull(family)
        assertTrue(BrinkWatchArtwork.hue(family!!) < 15f || BrinkWatchArtwork.hue(family) > 345f)
        assertNull(BrinkWatchArtwork.family(IntArray(400) { if (it < 20) Color(0xFFD03A2F).toArgb() else Color(0xFF111111).toArgb() }))
    }

    @Test fun portraitCoversStayMonochrome() {
        // A face filling 40% of a black-and-white photo cover isn't the show's colour.
        val pixels = IntArray(400) { if (it < 160) Color(0xFFD9A07F).toArgb() else Color(0xFF3A3A3A).toArgb() }
        assertNull(BrinkWatchArtwork.family(pixels))
    }

    @Test fun accentsReadOnBlackAndContainersCarryWhiteText() {
        for (family in listOf(Color(0xFF1A237E), Color(0xFF4A148C), Color(0xFFD03A2F), Color(0xFFFFD54F), Color(0xFF00897B))) {
            val tones = BrinkWatchArtwork.fromFamily(family)
            assertTrue("accent on black for $family", BrinkWatchArtwork.contrast(tones.accent, Color.Black) >= 4.5f)
            assertTrue("ink on accent for $family", BrinkWatchArtwork.contrast(tones.accent, tones.onAccent) >= 4.5f)
            assertTrue("white on container for $family", BrinkWatchArtwork.contrast(tones.container, Color.White) >= 7f)
        }
    }
}
