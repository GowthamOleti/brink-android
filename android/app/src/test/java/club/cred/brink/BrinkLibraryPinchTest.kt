package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkLibraryPinchTest {
    @Test fun crossesBothStepsAndReversesWithoutJitter() {
        val pinch = LibraryPinch(BrinkLibraryLayout.LargeGrid, 8f)
        assertNull(pinch.move(300f))
        assertNull(pinch.move(250f))
        assertEquals(BrinkLibraryLayout.SmallGrid, pinch.move(240f))
        assertNull(pinch.move(244f))
        assertEquals(BrinkLibraryLayout.DenseGrid, pinch.move(190f))
        assertNull(pinch.move(140f))
        assertEquals(BrinkLibraryLayout.SmallGrid, pinch.move(171f))
        assertEquals(BrinkLibraryLayout.LargeGrid, pinch.move(210f))
        assertNull(pinch.move(300f))
    }

    @Test fun closeFingersRespectTouchSlop() {
        val pinch = LibraryPinch(BrinkLibraryLayout.SmallGrid, 10f)
        assertNull(pinch.move(60f))
        assertNull(pinch.move(75f))
        assertEquals(BrinkLibraryLayout.LargeGrid, pinch.move(81f))
    }

    @Test fun allLayoutPreferencesRoundTrip() {
        BrinkLibraryLayout.entries.forEach { layout ->
            val settings = BrinkLibrarySettings(layout = layout)
            assertEquals(layout, BrinkLibrarySettingsCodec.decode(BrinkLibrarySettingsCodec.encode(settings)).layout)
        }
    }

    @Test fun foldingKeepsTheChosenDensityAndBoundsWideGrids() {
        fun counts(width: Float) = BrinkLibraryLayout.entries.map { it.columnsForPane(width) }
        assertEquals(listOf(2, 3, 4, 1), counts(300f))
        assertEquals(listOf(3, 5, 6, 1), counts(600f))
        assertEquals(listOf(4, 6, 8, 1), counts(720f))
        assertEquals(listOf(5, 7, 10, 1), counts(1200f))
    }
}
