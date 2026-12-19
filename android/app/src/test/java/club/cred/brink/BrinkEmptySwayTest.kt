package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkEmptySwayTest {
    @Test
    fun settlesOnTheStartingPoseAfterWholeCycles() {
        // The sway starts mid-swing (half of one 4.2 s swing in) and a cycle is a swing there and back.
        val start = 2_100L
        val end = start + EmptySwayCycles * 8_400L
        assertEquals(brinkEmptySway(start), brinkEmptySway(end), 1e-4f)
    }

    @Test
    fun staysWithinItsRange() {
        (0L..16_800L step 50L).forEach { assert(brinkEmptySway(it) in -1f..1f) }
    }
}
