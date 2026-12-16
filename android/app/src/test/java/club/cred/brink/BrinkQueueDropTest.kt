package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkQueueDropTest {
    private fun drop(queue: List<String>) = BrinkQueueDrop.capture("x", "now", 7L, queue)

    @Test fun ignoresCurrentAndAlreadyNext() {
        assertNull(BrinkQueueDrop.capture("now", "now", 7L, emptyList()))
        assertNull(drop(listOf("x", "a")))
    }

    @Test fun undoRemovesOnlyNewEntry() {
        val edit = requireNotNull(drop(listOf("a")))
        assertEquals(-1, edit.undoIndex("now", 7L, listOf("x", "a", "b")))
    }

    @Test fun existingEpisodeMovesBackWithoutDuplicatingOrLosingOtherEdits() {
        val edit = requireNotNull(drop(listOf("a", "b", "x", "c")))
        fun restore(queue: List<String>) = BrinkQueueOrder.move(queue, "x", requireNotNull(edit.undoIndex("now", 7L, queue)))
        assertEquals(listOf("a", "b", "x", "c", "d"), restore(listOf("x", "a", "b", "c", "d")))
        assertEquals(listOf("a", "x", "c", "d"), restore(listOf("x", "a", "c", "d")))
        assertEquals(listOf("x"), restore(listOf("x")))
    }

    @Test fun staleUndoCannotTouchTheCurrentQueue() {
        val edit = requireNotNull(drop(emptyList()))
        assertNull(edit.undoIndex("x", 7L, listOf("a")))
        assertNull(edit.undoIndex("now", 8L, listOf("x")))
        assertNull(edit.undoIndex("now", 7L, listOf("a", "x")))
        assertNull(edit.undoIndex("now", 7L, emptyList()))
    }
}
