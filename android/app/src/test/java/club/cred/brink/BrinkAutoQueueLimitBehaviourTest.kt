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

    @Test fun onlyAddToTopDisplacesTheLastEpisodeForPlayNextReleases() {
        val merged = BrinkAutoQueuePolicy.merge(batch(command("n", 1), command("m", 2)), listOf("a", "b", "c"), top, context("n", "m"))
        assertEquals(listOf("n", "m", "a"), merged.pendingIds)
        assertEquals(listOf("c", "b"), merged.removedIds)
        assertEquals(3, merged.pendingIds.size)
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

    @Test fun displacementKeepsTheCurrentBatchAnchorAndStopsWhenNothingCanMove() {
        val anchored = BrinkAutoQueuePolicy.merge(batch(command("n", 1)), listOf("a", "x"), BrinkAutoQueueSettings(2, BrinkAutoQueueLimitBehaviour.OnlyAddToTop), context("n", anchor = "x"))
        assertEquals(listOf("a"), anchored.removedIds)
        assertEquals(listOf("x", "n"), anchored.pendingIds)
        val single = BrinkAutoQueueSettings(1, BrinkAutoQueueLimitBehaviour.OnlyAddToTop)
        val merged = BrinkAutoQueuePolicy.merge(batch(command("n", 1), command("m", 2)), listOf("a"), single, context("n", "m"))
        assertEquals(listOf("n"), merged.pendingIds)
        assertEquals(listOf("a"), merged.removedIds)
    }

    @Test fun producerAdmitsPlayNextBeyondTheCapOnlyForOnlyAddToTop() {
        val pending = listOf("a", "b", "c")
        val next = command("n", 1); val last = command("l", 2, BrinkAutoQueueMode.Last)
        assertEquals(listOf("token-n"), BrinkAutoQueuePolicy.admit(emptyList(), listOf(next, last), top, pending).accepted.map { it.token })
        assertTrue(BrinkAutoQueuePolicy.admit(emptyList(), listOf(next), BrinkAutoQueueSettings(3), pending).accepted.isEmpty())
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
