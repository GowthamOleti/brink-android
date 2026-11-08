package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkDetachedQueueEditTest {
    @Test fun manualAddAfterAnAcknowledgedAutomaticMergeRetainsUnseenItems() {
        val durable = listOf("auto-next", "old", "auto-last")
        assertEquals(listOf("auto-next", "old", "auto-last", "manual"), BrinkDetachedQueueEdit.Add(listOf("manual"), false).apply(durable))
        assertEquals(listOf("manual", "auto-next", "old", "auto-last"), BrinkDetachedQueueEdit.Add(listOf("manual"), true).apply(durable))
    }
    @Test fun removeAndReorderDoNotReplaceConcurrentAutomaticItems() {
        val durable = listOf("auto-next", "a", "b", "auto-last")
        assertEquals(listOf("auto-next", "b", "auto-last"), BrinkDetachedQueueEdit.Remove(setOf("a")).apply(durable))
        assertEquals(listOf("auto-next", "b", "a", "auto-last"), BrinkDetachedQueueEdit.Move("b", "a").apply(durable))
        assertEquals(durable, BrinkDetachedQueueEdit.Move("missing", "a").apply(durable))
    }
    @Test fun rebasedMoveDoesNotResurrectAnItemRemovedByAnotherOwner() {
        assertEquals(listOf("new"), BrinkDetachedQueueEdit.Move("removed", null).apply(listOf("new")))
        assertEquals(listOf("a", "b"), BrinkDetachedQueueEdit.Add(listOf("b", "b"), false).apply(listOf("a", "b")))
    }
}
