package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkQueueOrderTest {
    @Test fun dragMovesOnceToTheFinalIndexWithoutMutatingTheSource() {
        val original = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "d", "a"), BrinkQueueOrder.move(original, "a", 3))
        assertEquals(listOf("a", "d", "b", "c"), BrinkQueueOrder.move(original, "d", 1))
        assertEquals(listOf("a", "b", "c", "d"), original)
    }
    @Test fun autoAdvancedItemCannotBeDraggedBackIntoThePendingQueue() {
        val queue = listOf("b", "c")
        assertSame(queue, BrinkQueueOrder.move(queue, "a", 1))
        assertEquals(listOf("c", "b"), BrinkQueueOrder.move(queue, "c", -10))
        assertEquals(listOf("c", "b"), BrinkQueueOrder.move(queue, "b", 100))
    }
    @Test fun noOpAndEmptyDropsDoNotProduceAWrite() {
        val queue = listOf("a", "b")
        assertSame(queue, BrinkQueueOrder.move(queue, "a", 0))
        val empty = emptyList<String>()
        assertSame(empty, BrinkQueueOrder.move(empty, "a", 0))
    }
}
