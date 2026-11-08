package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkAutoQueueReceiptsTest {
    @Test fun olderSnapshotCannotAcknowledgeLaterAppliedTokens() {
        val receipts = BrinkAppliedAutoQueueReceipts()
        receipts.applied("g", 1, listOf("a")); val captured = receipts.capture(1)!!
        receipts.applied("g", 1, listOf("b"))
        assertEquals(listOf("a"), captured.tokens)
        receipts.acknowledge(captured)
        assertEquals(listOf("b"), receipts.capture(1)!!.tokens)
    }
    @Test fun failedCheckpointLeavesOwnershipSoManualRemovalDoesNotPermitReaddition() {
        val receipts = BrinkAppliedAutoQueueReceipts()
        receipts.applied("g", 1, listOf("a"))
        val failed = receipts.capture(1)!!
        assertEquals(listOf("a"), receipts.capture(1)!!.tokens)
        receipts.applied("g", 1, listOf("a"))
        assertEquals(listOf("a"), receipts.capture(1)!!.tokens)
        receipts.acknowledge(failed)
        assertNull(receipts.capture(1))
    }
    @Test fun libraryAndGenerationChangesRejectStaleReceipts() {
        val receipts = BrinkAppliedAutoQueueReceipts()
        receipts.applied("old", 1, listOf("a")); val old = receipts.capture(1)!!
        receipts.align("new", 2); receipts.applied("new", 2, listOf("b"))
        receipts.acknowledge(old)
        assertEquals(listOf("b"), receipts.capture(2)!!.tokens)
        assertNull(receipts.capture(3))
    }
    @Test fun tokenCollectionsAreCapturedByValue() {
        val input = mutableListOf("a"); val receipts = BrinkAppliedAutoQueueReceipts()
        receipts.applied("g", 1, input); val snapshot = receipts.capture(1)!!
        input += "b"
        assertEquals(listOf("a"), snapshot.tokens)
        assertEquals(listOf("a"), receipts.capture(1)!!.tokens)
    }
}
