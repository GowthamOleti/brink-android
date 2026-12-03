package club.cred.brink

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkListeningEntrancesTest {
    @Test
    fun aRowScrolledBackStaysSettledUntilItsDataChanges() {
        val entrances = BrinkListeningEntrances()
        assertTrue(entrances.first(site = 7L, key = listOf(1, 2)))
        // The same row composed again (scrolled away and back) with equal data does not replay.
        assertFalse(entrances.first(site = 7L, key = listOf(1, 2)))
        // Another call site has its own entrance.
        assertTrue(entrances.first(site = 8L, key = listOf(1, 2)))
        // New data at the same site plays again, once.
        assertTrue(entrances.first(site = 7L, key = listOf(3)))
        assertFalse(entrances.first(site = 7L, key = listOf(3)))
    }

    @Test
    fun aNullKeyIsRememberedLikeAnyOther() {
        val entrances = BrinkListeningEntrances()
        assertTrue(entrances.first(site = 1L, key = null))
        assertFalse(entrances.first(site = 1L, key = null))
    }
}
