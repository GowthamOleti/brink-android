package club.cred.brink

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkArtworkExtensionTest {
    @Test fun topEdgeMatchesVisibleCrop() {
        assertEquals(IntSize(400, 400), brinkTopCrop(600, 400, 1f))
        assertEquals(IntSize(400, 400), brinkTopCrop(400, 600, 1f))
        assertEquals(IntSize(400, 200), brinkTopCrop(400, 400, 2f))
        assertEquals(IntSize(600, 300), brinkTopCrop(600, 400, 2f))
    }
}
