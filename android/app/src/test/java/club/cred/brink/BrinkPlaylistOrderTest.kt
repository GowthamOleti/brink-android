package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkPlaylistOrderTest {
    private val manual = "manual:one"
    private val smart = "smart:one"
    private val next = "manual:two"

    @Test fun droppingPlacesBothPlaylistKindsInTheTargetSlot() {
        val order = listOf(manual, smart, next)
        assertEquals(listOf(smart, next, manual), BrinkPlaylistOrder.move(order, manual, next))
        assertEquals(listOf(smart, manual, next), BrinkPlaylistOrder.move(order, smart, manual))
        assertEquals(order, BrinkPlaylistOrder.move(order, smart, "deleted"))
        assertEquals(order, BrinkPlaylistOrder.move(order, smart, smart))
    }

    @Test fun persistedOrderLeadsWithNewEntriesAndSkipsDeletedOnes() {
        assertEquals(listOf(next, smart, manual),
            BrinkPlaylistOrder.ordered(listOf(next, manual, smart), listOf(smart, "deleted", manual, smart)))
    }
}
