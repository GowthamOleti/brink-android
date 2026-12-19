package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkPlayerZoomTest {
    @Test
    fun fullControlsStayHiddenWhileTheSurfaceIsCompact() {
        assertEquals(0f, brinkPlayerZoomAlpha(0f), 0f)
        assertEquals(0f, brinkPlayerZoomAlpha(.5f), 0f)
        assertEquals(1f, brinkPlayerZoomAlpha(1f), 0f)
    }

    @Test
    fun fadesTheSheetAsAGroupBeforeTheCompactHandoff() {
        val almostOpen = brinkPlayerZoomAlpha(.8f)
        val closing = brinkPlayerZoomAlpha(.65f)
        assertEquals(1f, brinkPlayerZoomAlpha(.85f), 0f)
        assertTrue(almostOpen < 1f && almostOpen > closing)
        assertTrue(closing > 0f && closing < .5f)
    }
}
