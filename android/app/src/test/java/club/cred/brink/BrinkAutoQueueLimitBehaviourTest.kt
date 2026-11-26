package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkAutoQueueLimitBehaviourTest {
    private fun command(id: String, sequence: Long, mode: BrinkAutoQueueMode = BrinkAutoQueueMode.Next) =
        BrinkAutoQueueCommand("token-$id", "library", sequence, "show", id, mode, 1_000)
    private fun batch(vararg commands: BrinkAutoQueueCommand) = BrinkAutoQueueBatch("library", 1, commands.toList())
    private fun context(vararg available: String, anchor: String? = null) =
        BrinkAutoQueueEligibility(setOf("show"), emptySet(), emptySet(), available.toSet(), nextAnchorId = anchor)
    private val top = BrinkAutoQueueSettings(3, BrinkAutoQueueLimitBehaviour.OnlyAddToTop)

    @Test fun stopAddingNeverTouchesAFullQueue() {
        val merged = BrinkAutoQueuePolicy.merge(batch(command("n", 1)), listOf("a", "b", "c"), BrinkAutoQueueSettings(3), context("n"))
        assertEquals(listOf("a", "b", "c"), merged.pendingIds)
        assertTrue(merged.removedIds.isEmpty() && merged.addedIds.isEmpty())
        assertEquals(listOf("token-n"), merged.handledTokens)
    }

    @Test fun onlyAddToTopPreservesAllExistingRowsWhenOwnershipIsUnknown() {
        val merged = BrinkAutoQueuePolicy.merge(batch(command("n", 1), command("m", 2)), listOf("a", "b", "c"), top, context("n", "m"))
        assertEquals(listOf("a", "b", "c"), merged.pendingIds)
        assertTrue(merged.removedIds.isEmpty())
        assertTrue(merged.addedIds.isEmpty())
        assertEquals(listOf("token-n", "token-m"), merged.handledTokens)
    }

    @Test fun onlyAddToTopStillSkipsPlayLastWhenFull() {
        val merged = BrinkAutoQueuePolicy.merge(batch(command("l", 1, BrinkAutoQueueMode.Last)), listOf("a", "b", "c"), top, context("l"))
        assertEquals(listOf("a", "b", "c"), merged.pendingIds)
        assertTrue(merged.removedIds.isEmpty())
    }

    @Test fun newestAutomaticPlayLastIsDisplacedBeforeExistingRows() {
        val merged = BrinkAutoQueuePolicy.merge(batch(command("l", 1, BrinkAutoQueueMode.Last), command("n", 2)), listOf("a", "b"), top, context("l", "n"))
        assertEquals(listOf("n", "a", "b"), merged.pendingIds)
        assertTrue(merged.removedIds.isEmpty())
        assertEquals(listOf("n"), merged.addedIds)
    }

    @Test fun aSavedAnchorDoesNotMakeAnyExistingRowTrimmable() {
        val anchored = BrinkAutoQueuePolicy.merge(batch(command("n", 1)), listOf("a", "x"), BrinkAutoQueueSettings(2, BrinkAutoQueueLimitBehaviour.OnlyAddToTop), context("n", anchor = "x"))
        assertTrue(anchored.removedIds.isEmpty())
        assertEquals(listOf("a", "x"), anchored.pendingIds)
        assertEquals("x", anchored.nextAnchorId)
    }

    @Test fun producerWillNotReserveExistingRowsForReplacement() {
        val pending = listOf("a", "b", "c")
        val next = command("n", 1); val last = command("l", 2, BrinkAutoQueueMode.Last)
        assertEquals(listOf("token-n", "token-l"), BrinkAutoQueuePolicy.admit(emptyList(), listOf(next, last), top, pending).rejectedTokens)
        assertTrue(BrinkAutoQueuePolicy.admit(emptyList(), listOf(next), BrinkAutoQueueSettings(3), pending).accepted.isEmpty())
    }

    @Test fun producerCanReserveOneReplacementPerProvisionalLastEntry() {
        val pending = listOf("a", "b")
        val provisional = command("last", 1, BrinkAutoQueueMode.Last)
        val next = command("next", 2)
        val another = command("another", 3)
        val separate = BrinkAutoQueuePolicy.admit(listOf(provisional), listOf(next, another), top, pending)
        assertEquals(listOf(next), separate.accepted)
        assertEquals(listOf(another.token), separate.rejectedTokens)

        val together = BrinkAutoQueuePolicy.admit(emptyList(), listOf(provisional, next, another), top, pending)
        assertEquals(listOf(provisional, next), together.accepted)
        val merged = BrinkAutoQueuePolicy.merge(batch(*together.accepted.toTypedArray()), pending, top, context("last", "next"))
        assertEquals(listOf("next", "a", "b"), merged.pendingIds)
        assertTrue(merged.removedIds.isEmpty())
    }

    @Test fun producerDoesNotTreatAnAlreadySavedMailboxEntryAsProvisional() {
        val pending = listOf("a", "b", "last")
        val provisional = command("last", 1, BrinkAutoQueueMode.Last)
        val next = command("next", 2)
        val admission = BrinkAutoQueuePolicy.admit(listOf(provisional), listOf(next), top, pending)
        assertTrue(admission.accepted.isEmpty())
        assertEquals(listOf(next.token), admission.rejectedTokens)
    }

    @Test fun producerDoesNotReplaceAnAutomaticLastFromAnEarlierDrainBatch() {
        val batchSize = BrinkAutoQueuePolicy.MAX_BATCH
        val prior = (1 until batchSize).map { command("early-$it", it.toLong()) } +
            command("last-in-first-batch", batchSize.toLong(), BrinkAutoQueueMode.Last)
        val next = command("next-in-second-batch", batchSize + 1L)
        val admission = BrinkAutoQueuePolicy.admit(prior, listOf(next), top.copy(limit = batchSize), emptyList())
        assertTrue(admission.accepted.isEmpty())
        assertEquals(listOf(next.token), admission.rejectedTokens)
    }

    @Test fun rulesCodecRoundTripsBehaviourAndOlderRulesStaySafe() {
        val rules = BrinkAutoQueueStore.Rules(top, mapOf("show" to BrinkAutoQueueMode.Next))
        assertEquals(rules, BrinkAutoQueueStore.decodeRules(BrinkAutoQueueStore.encodeRules(rules)))
        val old = org.json.JSONObject().put("version", 1).put("limit", 50).put("modes", org.json.JSONObject())
        assertEquals(BrinkAutoQueueLimitBehaviour.StopAdding, BrinkAutoQueueStore.decodeRules(old).settings.limitBehaviour)
        assertFalse(BrinkAutoQueueStore.encodeRules(BrinkAutoQueueStore.Rules()).has("limitBehaviour"))
        assertTrue(runCatching { BrinkAutoQueueStore.decodeRules(old.put("limitBehaviour", "Sometimes")) }.isFailure)
    }
}
