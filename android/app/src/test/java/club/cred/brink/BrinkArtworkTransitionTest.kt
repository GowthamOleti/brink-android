package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import org.junit.Assert.*
import org.junit.Test

class BrinkArtworkTransitionTest {
    @Test fun blendsInLinearLightAndPreservesEndpoints() {
        val middle = brinkArtworkBlend(Color.Black, Color.White, .5f)
        assertEquals(.735f, middle.red, .005f)
        assertEquals(middle.red, middle.blue, .001f)
        val wide = Color(.8f, .25f, .33f, 1f, ColorSpaces.DisplayP3)
        assertEquals(Color.Black, brinkArtworkBlend(Color.Black, wide, 0f))
        assertEquals(wide.colorSpace, brinkArtworkBlend(Color.Black, wide, .5f).colorSpace)
        assertEquals(wide, brinkArtworkBlend(Color.Black, wide, 1f))
    }
}
