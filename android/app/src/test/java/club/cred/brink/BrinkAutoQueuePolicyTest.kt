package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkAutoQueuePolicyTest {
    private fun episode(id: String, date: Long, show: String = "show") =
        Episode(id, show, "Episode $id", "Show", "", "https://example.com/$id.mp3", 60, "", 0, publishedAt = date)
    private fun command(id: String, sequence: Long = 1, mode: BrinkAutoQueueMode = BrinkAutoQueueMode.Next,
        show: String = "show", token: String = "token-$id", generation: String = "library") =
        BrinkAutoQueueCommand(token, generation, sequence, show, id, mode, 1_000)
    private fun context(vararg available: String) = BrinkAutoQueueEligibility(setOf("show"), emptySet(), emptySet(), available.toSet())
    private fun batch(vararg commands: BrinkAutoQueueCommand) = BrinkAutoQueueBatch("library", 1, commands.toList())

    @Test fun firstSuccessfulEnableOrReenableOnlyEstablishesBaseline() {
        val backlog = listOf(episode("old", 10), episode("latest", 20))
        val baseline = BrinkAutoQueuePolicy.releases(null, backlog, 100)
        assertTrue(baseline.releases.isEmpty())
        assertEquals(20, baseline.ledger.watermark)
        assertEquals(listOf("latest"), baseline.ledger.seen)
        assertTrue(BrinkAutoQueuePolicy.releases(null, backlog + episode("while-disabled", 30), 100).releases.isEmpty())
        assertEquals(listOf("new"), BrinkAutoQueuePolicy.releases(baseline.ledger, backlog + episode("new", 30), 100).releases.map { it.id })
    }

    @Test fun futureUnknownDatesAndDuplicateRowsCannotCreateReleases() {
        val previous = BrinkAutoQueueLedger(10, listOf("old"))
        val feed = listOf(episode("old", 10), episode("new", 20), episode("new", 20), episode("future", 101), episode("unknown", 0))
        val update = BrinkAutoQueuePolicy.releases(previous, feed, 100)
        assertEquals(listOf("new"), update.releases.map { it.id })
        assertEquals(20, update.ledger.watermark)
        assertTrue(BrinkAutoQueuePolicy.releases(update.ledger, feed, 100).releases.isEmpty())
    }

    @Test fun equalDateBoundaryFindsUnseenIdsOnceAndClosesOversizedTies() {
        val previous = BrinkAutoQueueLedger(100, listOf("a"))
        val tie = listOf(episode("a", 100), episode("b", 100))
        val update = BrinkAutoQueuePolicy.releases(previous, tie, 100)
        assertEquals(listOf("b"), update.releases.map { it.id })
        assertTrue(BrinkAutoQueuePolicy.releases(update.ledger, tie.reversed(), 100).releases.isEmpty())
        val large = (0..40).map { episode("tie-$it", 100) }
        val saturated = BrinkAutoQueuePolicy.releases(previous, large, 100)
        assertTrue(saturated.ledger.saturated)
        assertEquals(32, saturated.ledger.seen.size)
        assertEquals(saturated.ledger, BrinkAutoQueuePolicy.releases(previous, large.reversed(), 100).ledger)
        assertTrue(BrinkAutoQueuePolicy.releases(saturated.ledger, large + episode("late-tie", 100), 100).releases.isEmpty())
        assertEquals(listOf("newer"), BrinkAutoQueuePolicy.releases(saturated.ledger, large + episode("newer", 101), 101).releases.map { it.id })
    }

    @Test fun baselineNeverMovesBackwardAndNoFetchCannotEraseIt() {
        val previous = BrinkAutoQueueLedger(100, listOf("latest"))
        val update = BrinkAutoQueuePolicy.releases(previous, listOf(episode("older", 50)), 100)
        assertEquals(previous, update.ledger)
        assertTrue(update.releases.isEmpty())
        assertEquals(previous, BrinkAutoQueuePolicy.releases(previous, emptyList(), 100).ledger)
    }

    @Test fun eligibleReleasesExcludeEveryUnsafeCandidateAndSortByReleaseThenId() {
        val feed = listOf(episode("z", 40), episode("b", 30), episode("a", 30), episode("a", 30),
            episode("current", 10), episode("queued", 20), episode("completed", 30), episode("archived", 30),
            episode("missing", 30), episode("other", 30, "other"))
        val context = context(*feed.map { it.id }.filter { it != "missing" }.toTypedArray()).copy(
            currentId = "current", queuedIds = setOf("queued"), completed = setOf("completed"), archived = setOf("archived"))
        assertEquals(listOf("a", "b", "z"), BrinkAutoQueuePolicy.eligible(feed, "show", BrinkAutoQueueMode.Next, context).map { it.id })
        assertTrue(BrinkAutoQueuePolicy.eligible(feed, "show", BrinkAutoQueueMode.Off, context).isEmpty())
        assertTrue(BrinkAutoQueuePolicy.eligible(feed, "show", BrinkAutoQueueMode.Next, context.copy(followed = emptySet())).isEmpty())
        assertTrue(BrinkAutoQueuePolicy.eligible(feed, "show", BrinkAutoQueueMode.Next, context.copy(currentModes = emptyMap())).isEmpty())
    }

    @Test fun nextAndLastGroupsRetainAcceptanceOrderWithoutMovingManualItems() {
        val commands = arrayOf(command("next-b", 4), command("last-b", 5, BrinkAutoQueueMode.Last),
            command("next-a", 1), command("last-a", 2, BrinkAutoQueueMode.Last))
        val merged = BrinkAutoQueuePolicy.merge(batch(*commands), listOf("manual-b", "manual-a"), BrinkAutoQueueSettings(),
            context("next-a", "next-b", "last-a", "last-b").copy(currentId = "current"))
        assertEquals(listOf("next-a", "next-b", "manual-b", "manual-a", "last-a", "last-b"), merged.pendingIds)
        assertEquals(listOf("next-a", "next-b", "last-a", "last-b"), merged.addedIds)
        assertEquals("next-b", merged.nextAnchorId)
        assertFalse(merged.pendingIds.contains("current"))
    }

    @Test fun nextOrderRemainsStableAcrossThreeBoundedMailboxBatches() {
        val commands = (1L..65).map { command("new-$it", it) }
        var pending = listOf("manual")
        var context = context(*commands.map { it.episodeId }.toTypedArray())
        commands.chunked(32).forEach { chunk ->
            val merged = BrinkAutoQueuePolicy.merge(BrinkAutoQueueBatch("library", 1, chunk), pending, BrinkAutoQueueSettings(), context)
            pending = merged.pendingIds
            context = context.copy(nextAnchorId = merged.nextAnchorId)
        }
        assertEquals(commands.map { it.episodeId } + "manual", pending)
    }

    @Test fun fullOrLegacyOversizeQueueIsPreservedAndCommandsHandledTerminally() {
        val legacy = (1..151).map { "manual-$it" }
        val commands = batch(command("next"), command("last", 2, BrinkAutoQueueMode.Last))
        val merged = BrinkAutoQueuePolicy.merge(commands, legacy, BrinkAutoQueueSettings(100), context("next", "last"))
        assertSame(legacy, merged.pendingIds)
        assertTrue(merged.addedIds.isEmpty())
        assertEquals(listOf("token-next", "token-last"), merged.handledTokens)
        val one = BrinkAutoQueuePolicy.merge(commands, listOf("manual"), BrinkAutoQueueSettings(2), context("next", "last"))
        assertEquals(listOf("next", "manual"), one.pendingIds)
        assertEquals(2, one.handledTokens.size)
    }

    @Test fun duplicateTokensIdsCurrentAndIneligibleCommandsAreIdempotentlyHandled() {
        val commands = batch(command("new"), command("new"), command("new", 2, token = "another-new-token"),
            command("current", 3), command("existing", 4), command("complete", 5), command("archive", 6),
            command("other", 7, show = "unfollowed"), command("unknown", 8))
        val context = context("new", "current", "existing", "complete", "archive", "other").copy(
            currentId = "current", completed = setOf("complete"), archived = setOf("archive"))
        val merged = BrinkAutoQueuePolicy.merge(commands, listOf("existing"), BrinkAutoQueueSettings(), context)
        assertEquals(listOf("new", "existing"), merged.pendingIds)
        assertEquals(commands.commands.map { it.token }.distinct().size, merged.handledTokens.size)
        assertEquals(listOf("new"), merged.addedIds)
        val retried = BrinkAutoQueuePolicy.merge(commands, merged.pendingIds, BrinkAutoQueueSettings(), context)
        assertEquals(merged.pendingIds, retried.pendingIds)
        assertTrue(retried.addedIds.isEmpty())
    }

    @Test fun producerAdmissionReservesQueuedCurrentAndExistingMailboxIds() {
        val mailbox = listOf(command("pending", 1))
        val proposed = listOf(command("pending", 2, token = "duplicate-id"), command("current", 3),
            command("manual", 4), command("new", 5), command("over-cap", 6))
        val admitted = BrinkAutoQueuePolicy.admit(mailbox, proposed, BrinkAutoQueueSettings(3), listOf("manual"), "current")
        assertEquals(listOf("new"), admitted.accepted.map { it.episodeId })
        assertEquals(listOf("duplicate-id", "token-current", "token-manual", "token-over-cap"), admitted.rejectedTokens)
        val replay = BrinkAutoQueuePolicy.admit(mailbox + admitted.accepted, proposed, BrinkAutoQueueSettings(3), listOf("manual"), "current")
        assertTrue(replay.accepted.isEmpty())
    }

    @Test fun mailboxCountAndByteBudgetsStopAddingWithoutDroppingOlderCommands() {
        val first = command("first")
        val second = command("second", 2)
        val byCount = BrinkAutoQueuePolicy.admit(listOf(first), listOf(second), BrinkAutoQueueSettings(), emptyList(), maxCommands = 1)
        assertTrue(byCount.accepted.isEmpty())
        assertEquals(listOf(second.token), byCount.rejectedTokens)
        val limit = 256 + BrinkAutoQueuePolicy.estimatedCommandBytes(first)
        val byBytes = BrinkAutoQueuePolicy.admit(emptyList(), listOf(first, second), BrinkAutoQueueSettings(), emptyList(), maxBytes = limit)
        assertEquals(listOf(first), byBytes.accepted)
        assertEquals(listOf(second.token), byBytes.rejectedTokens)
        val duplicate = BrinkAutoQueuePolicy.admit(emptyList(), listOf(first, first), BrinkAutoQueueSettings(), emptyList())
        assertEquals(listOf(first), duplicate.accepted)
        assertTrue(duplicate.rejectedTokens.isEmpty())
    }

    @Test fun utf8BudgetAndValidationCannotHideLargeOrForeignGenerationCommands() {
        val ascii = command("a")
        val unicode = command("ह😀\"\\")
        assertTrue(BrinkAutoQueuePolicy.estimatedCommandBytes(unicode) > BrinkAutoQueuePolicy.estimatedCommandBytes(ascii))
        assertThrows(IllegalArgumentException::class.java) { BrinkAutoQueueSettings(0).validated() }
        assertThrows(IllegalArgumentException::class.java) { BrinkAutoQueueSettings(501).validated() }
        assertThrows(IllegalArgumentException::class.java) { ascii.copy(mode = BrinkAutoQueueMode.Off).validated() }
        assertThrows(IllegalArgumentException::class.java) { ascii.copy(sequence = 0).validated() }
        assertThrows(IllegalArgumentException::class.java) { batch(ascii.copy(generation = "old-library")).validated() }
        assertThrows(IllegalArgumentException::class.java) {
            BrinkAutoQueuePolicy.admit(listOf(ascii), listOf(command("b", generation = "old-library")), BrinkAutoQueueSettings(), emptyList())
        }
        assertThrows(IllegalArgumentException::class.java) { BrinkAutoQueueBatch("library", 1, List(33) { command("$it", it + 1L) }).validated() }
    }

    @Test fun perShowCapKeepsNewestReleasesAndRespectsQueuedCount() {
        val burst = listOf(episode("ep1", 100), episode("ep2", 100), episode("ep3", 200), episode("ep4", 300))
        assertEquals(listOf("ep4"), BrinkAutoQueuePolicy.capForShow(burst, "show", 1, 0).map { it.id })
        assertEquals(listOf("ep3", "ep4"), BrinkAutoQueuePolicy.capForShow(burst, "show", 2, 0).map { it.id })
        assertEquals(listOf("ep4"), BrinkAutoQueuePolicy.capForShow(burst, "show", 2, 1).map { it.id })
        assertTrue(BrinkAutoQueuePolicy.capForShow(burst, "show", 1, 1).isEmpty())
        assertEquals(burst, BrinkAutoQueuePolicy.capForShow(burst, "show", null, 5))
    }

    @Test fun mergeAndAdmitEnforcePerShowLimits() {
        val commands = listOf(command("a", 1, show = "show"), command("b", 2, show = "show"), command("c", 3, show = "other"))
        val admitted = BrinkAutoQueuePolicy.admit(emptyList(), commands, BrinkAutoQueueSettings(10), emptyList(),
            showLimits = mapOf("show" to 1), queuedShowCounts = emptyMap())
        assertEquals(listOf("a", "c"), admitted.accepted.map { it.episodeId })
        assertEquals(listOf("token-b"), admitted.rejectedTokens)

        val merged = BrinkAutoQueuePolicy.merge(batch(*commands.toTypedArray()), listOf("existing-show"),
            BrinkAutoQueueSettings(10), context("a", "b", "c").copy(
                followed = setOf("show", "other"),
                showLimits = mapOf("show" to 1),
                queuedShowCounts = mapOf("show" to 1),
            ))
        assertEquals(listOf("c", "existing-show"), merged.pendingIds)
        assertEquals(listOf("c"), merged.addedIds)
        assertEquals(listOf("token-a", "token-b", "token-c"), merged.handledTokens)
    }
}
