package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkBulkQueuePolicyTest {
    @Test fun playNextKeepsChosenOrderMovesExistingEntriesAndExcludesCurrent() {
        assertEquals(listOf("c", "b", "a", "d"), BrinkBulkQueuePolicy.merge(
            pending = listOf("a", "b", "c", "d"), selected = listOf("c", "b", "c", "playing"), currentId = "playing", next = true))
    }
    @Test fun playLastPreservesTheRestOfTheQueueAndNeverDuplicatesAnEpisode() {
        assertEquals(listOf("a", "d", "c", "b"), BrinkBulkQueuePolicy.merge(
            pending = listOf("a", "b", "c", "a", "d"), selected = listOf("c", "b", "c"), currentId = null, next = false))
    }
    @Test fun largeSelectionsAreBoundedBeforeTheNativeQueueIsUpdated() {
        val selected = (0..1000).map { "episode-$it" }
        val queue = BrinkBulkQueuePolicy.merge(listOf("existing"), selected, null, true)
        assertEquals(101, queue.size)
        assertEquals("episode-0", queue.first())
        assertEquals("existing", queue.last())
        assertFalse("episode-100" in queue)
    }
    @Test fun repeatedBatchHasStableOrderAndEmptySelectionLeavesPendingIntact() {
        val initial = listOf("a", "b", "c")
        assertEquals(initial, BrinkBulkQueuePolicy.merge(initial, emptyList(), "playing", false))
        val once = BrinkBulkQueuePolicy.merge(initial, listOf("c", "b"), "playing", true)
        assertEquals(once, BrinkBulkQueuePolicy.merge(once, listOf("c", "b"), "playing", true))
    }
}
