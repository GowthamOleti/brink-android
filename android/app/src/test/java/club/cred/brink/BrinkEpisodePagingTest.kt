package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkEpisodePagingTest {
    @Test fun pageWindowsAreBoundedAndNeverOverflow() {
        assertEquals(80, BrinkEpisodePaging.next(40, 120))
        assertEquals(41, BrinkEpisodePaging.next(40, 41))
        assertEquals(Int.MAX_VALUE, BrinkEpisodePaging.next(Int.MAX_VALUE - 1, Int.MAX_VALUE))
    }
    @Test fun emptyAndShrinkingResultsCannotCreatePhantomRows() {
        assertEquals(0, BrinkEpisodePaging.next(40, 0))
        assertEquals(10, BrinkEpisodePaging.next(80, 10))
        assertFalse(BrinkEpisodePaging.nearEnd(-1, 0))
    }
    @Test fun prefetchOccursOnlyNearTheRenderedEnd() {
        assertFalse(BrinkEpisodePaging.nearEnd(10, 44))
        assertTrue(BrinkEpisodePaging.nearEnd(40, 44))
    }
}
