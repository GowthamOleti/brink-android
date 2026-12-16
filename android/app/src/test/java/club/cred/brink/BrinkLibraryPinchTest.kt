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
}
