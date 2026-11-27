package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkArtworkSwatchStoreTest {
    private val full = BrinkArtworkSwatch(Color(0xFFE8D5F2), Color(0xFF5B2C83), Color(0x335B2C83), source = Color(0xFF7A3FA8),
        showEdges = BrinkArtworkEdgeSample.Edges(Color(0xFF101010), null),
        playerEdges = BrinkArtworkEdgeSample.Edges(Color(0xFF202020), Color(0xFFF0F0F0)),
        playerAmbient = Color(0xFF334455), dominant = Color(0xFF112233), aspectRatio = 1.5f)

    @Test fun savedSwatchesComeBackWithEveryColour() {
        val key = "2131231000|https://megaphone-images.spotifycdn.com/podcasts/a/image/b.jpg?max-w=3000"
        val (decodedKey, decoded) = BrinkArtworkSwatchStore.decode(BrinkArtworkSwatchStore.encode(key, full))!!
        assertEquals(key, decodedKey)
        assertEquals(full.background.toArgb(), decoded.background.toArgb())
        assertEquals(full.stroke.toArgb(), decoded.stroke.toArgb())
        assertEquals(full.showEdges!!.top!!.toArgb(), decoded.showEdges!!.top!!.toArgb())
        assertNull(decoded.showEdges!!.bottom)
        assertEquals(full.playerEdges!!.bottom!!.toArgb(), decoded.playerEdges!!.bottom!!.toArgb())
        assertEquals(full.dominant!!.toArgb(), decoded.dominant!!.toArgb())
        assertEquals(1.5f, decoded.aspectRatio)
    }

    @Test fun missingOptionalColoursStayMissing() {
        val bare = BrinkArtworkSwatch(Color.White, Color.Black, Color.Gray)
        val decoded = BrinkArtworkSwatchStore.decode(BrinkArtworkSwatchStore.encode("0|https://a.test/x.jpg", bare))!!.second
        assertNull(decoded.source); assertNull(decoded.showEdges); assertNull(decoded.playerEdges)
        assertNull(decoded.playerAmbient); assertNull(decoded.dominant)
    }

    @Test fun damagedLinesAreSkipped() {
        assertNull(BrinkArtworkSwatchStore.decode("only\tthree\tfields"))
        assertNull(BrinkArtworkSwatchStore.decode("k\tzz\tff000000\tff000000\t-\t~\t~\t-\t-\t1.0"))
    }
}
