package club.cred.brink

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkGridMotionTest {
    @Test fun ordinaryGridResizeLeavesPlacementToLazyGrid() {
        val delta = brinkGridResizeDelta(IntSize(180, 212), IntSize(120, 158), Offset.Zero, Rect.Zero)
        assertEquals(Rect(0f, 0f, 60f, 54f), delta)
    }

    @Test fun anchoredResizePreservesThePreviousBounds() {
        val delta = brinkGridResizeDelta(IntSize(90, 90), IntSize(120, 120), Offset(-30f, 15f), Rect.Zero)
        assertEquals(Rect(-30f, 15f, -60f, -15f), delta)
    }

    @Test fun reversingAnUnfinishedResizeStartsAtTheVisibleBounds() {
        // Target was 120 px, currently drawn at 150 px, 10 px right and 5 px up.
        val running = Rect(10f, -5f, 40f, 25f)
        val delta = brinkGridResizeDelta(IntSize(120, 120), IntSize(180, 180), Offset(20f, 10f), running)
        assertEquals(Rect(30f, 5f, 0f, -25f), delta)
    }
}
