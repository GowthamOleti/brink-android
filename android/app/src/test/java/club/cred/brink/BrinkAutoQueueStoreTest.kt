package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkAutoQueueStoreTest {
    private class Memory : BrinkAutoQueueStore.Records {
        val values = linkedMapOf<String, String>()
        var ruleJson: String? = null
        var eventRevision = 0L
        var eventGeneration = ""
        var epoch = 1L
        var restoring = false
        var saved = PlaybackSnapshot()
        var following = setOf("show")
        var finished = emptySet<String>()
        var archived = emptySet<String>()
        var unavailable = emptySet<String>()
        val episodeShows = linkedMapOf<String, String>()
        var failAfter: Int? = null
        private var depth = 0
        private fun writing() { failAfter?.let { if (it == 0) error("Disk full") else failAfter = it - 1 } }
        override fun read(key: String) = values[key]
        override fun write(key: String, value: String) { writing(); values[key] = value }
        override fun remove(key: String) { writing(); values.remove(key) }
        override fun rules() = ruleJson
        override fun saveRules(value: String) { writing(); ruleJson = value }
        override fun changed(revision: Long, generation: String) { writing(); eventRevision = revision; eventGeneration = generation }
        override fun validEpoch(epoch: Long) = !restoring && this.epoch == epoch
        override fun playback() = saved
        override fun savePlayback(value: PlaybackSnapshot) { writing(); saved = value }
        override fun followed() = following
        override fun completed() = finished
        override fun archived(id: String) = id in archived
        override fun available(id: String) = id !in unavailable
        override fun showIdOf(episodeId: String) = episodeShows[episodeId]
        override fun <T> transaction(action: () -> T): T {
            if (depth > 0) return action()
            val before = LinkedHashMap(values); val rules = ruleJson; val playback = saved
            val revision = eventRevision; val generation = eventGeneration
            depth++
            return try { action() } catch (failure: Throwable) {
                values.clear(); values.putAll(before); ruleJson = rules; saved = playback
                eventRevision = revision; eventGeneration = generation
                throw failure
            } finally { depth-- }
        }
    }
    private var sequence = 0
    private fun store(memory: Memory) = BrinkAutoQueueStore.Repository(memory) { "generation-${++sequence}" }
    private fun episode(id: String, at: Long, show: String = "show") = Episode(id, show, "Episode $id", "Show", "", "https://example.com/audio", 60, "", 0, publishedAt = at)
    private fun setup(memory: Memory, mode: BrinkAutoQueueMode = BrinkAutoQueueMode.Next): BrinkAutoQueueStore.Repository = store(memory).also {
        assertTrue(it.setMode("show", mode, memory.epoch))
    }
    private fun refresh(store: BrinkAutoQueueStore.Repository, episodes: List<Episode>, state: BrinkAutoQueueStore.State = store.state(), epoch: Long = 1): BrinkAutoQueueStore.AdmissionResult? =
        store.baselineAndEnqueue("show", episodes, BrinkAutoQueueEligibility(setOf("show"), emptySet(), emptySet(), episodes.mapTo(HashSet()) { it.id }),
            epoch, state.generation, state.rulesRevision, 10_000)
    private fun refresh(memory: Memory, store: BrinkAutoQueueStore.Repository, episodes: List<Episode>): BrinkAutoQueueStore.AdmissionResult? {
        episodes.forEach { memory.episodeShows[it.id] = it.showId }
        return refresh(store, episodes)
    }
    private fun baseline(store: BrinkAutoQueueStore.Repository) = refresh(store, listOf(episode("old", 100)))

    @Test fun firstSuccessfulRefreshOnlyBaselinesAndRetryDoesNotDuplicate() {
        val memory = Memory(); val store = setup(memory)
        assertTrue(baseline(store)!!.baselined)
        assertTrue(store.readBatch().commands.isEmpty())
        assertEquals(1, refresh(store, listOf(episode("old", 100), episode("new", 200)))!!.acceptedTokens.size)
        val first = store.readBatch()
        assertEquals(listOf("new"), first.commands.map { it.episodeId })
        refresh(store, listOf(episode("old", 100), episode("new", 200)))
        assertEquals(first, store.readBatch())
        val reopened = store(memory)
        assertEquals(first, reopened.readBatch())
    }
    @Test fun staleEpochGenerationAndDisableReenableFetchCannotQueueBacklog() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        val old = store.state()
        store.setMode("show", BrinkAutoQueueMode.Off, 1); store.setMode("show", BrinkAutoQueueMode.Next, 1)
        val feed = listOf(episode("old", 100), episode("new", 200))
        assertNull(refresh(store, feed, old))
        assertTrue(refresh(store, feed)!!.baselined)
        assertTrue(store.readBatch().commands.isEmpty())
        assertEquals(1, refresh(store, feed + episode("newer", 300))!!.acceptedTokens.size)
        memory.epoch++
        assertNull(refresh(store, feed, epoch = 1))
        val current = store.state(); store.clearForReplacement()
        assertNull(refresh(store, feed, current, epoch = 2))
    }
    @Test fun disableAndUnfollowOnlyRemoveUndrainedOffersNeverManualQueue() {
        val memory = Memory(); memory.saved = PlaybackSnapshot(null, listOf("manual"), 0)
        val store = setup(memory); baseline(store)
        refresh(store, listOf(episode("new", 200)))
        store.setMode("show", BrinkAutoQueueMode.Off, 1)
        assertTrue(store.readBatch().commands.isEmpty()); assertEquals(listOf("manual"), memory.saved.queue)
        store.setMode("show", BrinkAutoQueueMode.Last, 1); baseline(store)
        refresh(store, listOf(episode("newer", 300)))
        memory.following = emptySet(); store.reconcileFollowed(emptySet(), 1)
        assertTrue(store.readBatch().commands.isEmpty()); assertEquals(listOf("manual"), memory.saved.queue)
        assertEquals(BrinkAutoQueueMode.Last, store.state().modes["show"])
        memory.following = setOf("show")
        assertTrue(refresh(store, listOf(episode("newer", 300)))!!.baselined)
    }
    @Test fun delayedUnfollowCleanupCannotDeleteOffersAfterTheShowIsFollowedAgain() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        refresh(store, listOf(episode("new", 200)))
        val before = store.readBatch()
        assertFalse(store.reconcileFollowed(emptySet(), 1))
        assertEquals(before, store.readBatch())
    }
    @Test fun producerReservesManualQueueAndMailboxAndFullRejectionIsTerminal() {
        val memory = Memory(); memory.saved = PlaybackSnapshot(null, listOf("manual"), 0)
        val store = setup(memory); store.setLimit(1, 1); baseline(store)
        assertTrue(refresh(store, listOf(episode("new", 200)))!!.acceptedTokens.isEmpty())
        assertEquals(listOf("manual"), memory.saved.queue)
        memory.saved = PlaybackSnapshot()
        assertTrue(refresh(store, listOf(episode("new", 200)))!!.acceptedTokens.isEmpty())
        assertEquals(1, refresh(store, listOf(episode("newer", 300)))!!.acceptedTokens.size)
        assertTrue(refresh(store, listOf(episode("newest", 400)))!!.acceptedTokens.isEmpty())
    }
    @Test fun mailboxAndBatchCountRemainBoundedWithoutTrimmingExistingOffers() {
        val memory = Memory(); val store = setup(memory); store.setLimit(500, 1); baseline(store)
        val result = refresh(store, (1..200).map { episode("new-$it", 100L + it) })!!
        assertEquals(128, result.acceptedTokens.size)
        assertEquals(72, result.rejectedCount)
        assertEquals(32, store.readBatch().commands.size)
        assertTrue(memory.values.filterKeys { "/mailbox/" in it }.values.all { it.toByteArray().size <= 256 * 1024 })
        val drained = store.drainCold(1)!!
        assertEquals(128, drained.handledTokens.size); assertEquals(128, memory.saved.queue.size)
    }
    @Test fun longOpaqueIdsRespectSerializedMailboxByteBudget() {
        val memory = Memory(); val store = setup(memory); store.setLimit(500, 1); baseline(store)
        val ids = (1..128).map { "$it" + "界".repeat(1300) }
        val result = refresh(store, ids.mapIndexed { i, id -> episode(id, 200L + i) })!!
        assertTrue(result.acceptedTokens.size in 1..127)
        assertTrue(memory.values.filterKeys { "/mailbox/" in it }.values.all { it.toByteArray(Charsets.UTF_8).size <= 256 * 1024 })
    }
    @Test fun ledgerAndAcceptanceRollbackTogetherOnDiskFailureAndRetryIsSafe() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        val before = LinkedHashMap(memory.values); val revision = memory.eventRevision
        memory.failAfter = 2 // Inactive ledger + mailbox written; manifest publication fails.
        assertThrows(IllegalStateException::class.java) { refresh(store, listOf(episode("new", 200))) }
        assertEquals(before, memory.values); assertEquals(revision, memory.eventRevision)
        memory.failAfter = null
        assertEquals(1, refresh(store, listOf(episode("new", 200)))!!.acceptedTokens.size)
    }
    @Test fun nestedFailureBeforePublicationCannotChangeTheVisibleLedgerOrMailbox() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        val before = store.readBatch()
        memory.failAfter = 2
        memory.transaction { runCatching { refresh(store, listOf(episode("new", 200))) } }
        assertEquals(before, store.readBatch())
        memory.failAfter = null
        assertEquals(1, refresh(store, listOf(episode("new", 200)))!!.acceptedTokens.size)
    }
    @Test fun exactSnapshotTokensNeverAcknowledgeOffersAcceptedAfterCapture() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        refresh(store, listOf(episode("a", 200))); val captured = store.readBatch()
        refresh(store, listOf(episode("b", 300)))
        val snapshot = PlaybackSnapshot(null, listOf("a"), 0)
        assertTrue(store.commitSnapshotAndAck(snapshot, captured.generation, captured.commands.map { it.token }, 1))
        assertEquals(snapshot, memory.saved)
        assertEquals(listOf("b"), store.readBatch().commands.map { it.episodeId })
        assertTrue(store.commitSnapshotAndAck(snapshot, captured.generation, captured.commands.map { it.token }, 1))
        assertEquals(listOf("b"), store.readBatch().commands.map { it.episodeId })
    }
    @Test fun snapshotAndAckRollbackTogetherAndManualRemovalCannotResurrect() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        refresh(store, listOf(episode("a", 200))); val batch = store.readBatch()
        memory.failAfter = 1 // Playback write succeeds; mailbox write fails.
        assertThrows(IllegalStateException::class.java) { store.commitSnapshotAndAck(PlaybackSnapshot(null, listOf("a")), batch.generation, batch.commands.map { it.token }, 1) }
        assertTrue(memory.saved.queue.isEmpty()); assertEquals(batch, store.readBatch())
        memory.failAfter = null
        assertTrue(store.commitSnapshotAndAck(PlaybackSnapshot(), batch.generation, batch.commands.map { it.token }, 1))
        assertTrue(store(memory).drainCold(1)!!.snapshot.queue.isEmpty())
    }
    @Test fun coldDrainPreservesLargeExistingQueueCurrentAndPositionWithoutTruncation() {
        val memory = Memory(); val manual = List(151) { "manual-$it" }
        memory.saved = PlaybackSnapshot("current", manual, 98_765)
        val store = setup(memory); store.setLimit(500, 1); baseline(store)
        refresh(store, listOf(episode("a", 200), episode("b", 300)))
        val result = store.drainCold(1)!!
        assertEquals("current", result.snapshot.currentId); assertEquals(98_765L, result.snapshot.positionMs)
        assertEquals(listOf("a", "b") + manual, result.snapshot.queue)
        assertEquals(memory.saved, result.snapshot); assertTrue(store.readBatch().commands.isEmpty())
    }
    @Test fun coldNextGroupsRetainAcceptanceOrderAcrossThreeBatchesAndStayDetached() {
        val memory = Memory(); memory.saved = PlaybackSnapshot(null, listOf("manual"), 0)
        val store = setup(memory); baseline(store)
        val ids = (1..65).map { "new-$it" }
        refresh(store, ids.mapIndexed { i, id -> episode(id, 200L + i) })
        val result = store.drainCold(1)!!
        assertNull(result.snapshot.currentId); assertEquals(0L, result.snapshot.positionMs)
        assertEquals(ids + "manual", result.snapshot.queue)
        assertEquals(65, result.handledTokens.size)
    }
    @Test fun coldDrainRechecksCompletedArchivedUnavailableAndUnfollowed() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        refresh(store, listOf(episode("a", 200), episode("b", 201), episode("c", 202), episode("d", 203)))
        memory.finished = setOf("a"); memory.archived = setOf("b"); memory.unavailable = setOf("c")
        val result = store.drainCold(1)!!
        assertEquals(listOf("d"), result.snapshot.queue); assertEquals(4, result.handledTokens.size)
        refresh(store, listOf(episode("e", 300))); memory.following = emptySet()
        assertEquals(listOf("d"), store.drainCold(1)!!.snapshot.queue)
        assertTrue(store.readBatch().commands.isEmpty())
    }
    @Test fun portableRulesExcludeDeviceLedgerAndResetBaselineOnReplacement() {
        val memory = Memory(); val store = setup(memory); store.setLimit(42, 1); baseline(store)
        refresh(store, listOf(episode("new", 200)))
        val before = store.state()
        val portable = BrinkAutoQueueStore.encodeRules(BrinkAutoQueueStore.Rules(before.settings, before.modes))
        assertEquals(setOf("version", "limit", "modes"), portable.keys().asSequence().toSet())
        store.restoreRules(BrinkAutoQueueStore.decodeRules(portable))
        val after = store.state(); assertNotEquals(before.generation, after.generation)
        assertEquals(before.settings, after.settings); assertEquals(before.modes, after.modes)
        assertTrue(store.readBatch().commands.isEmpty())
        assertTrue(refresh(store, listOf(episode("new", 200)))!!.baselined)
    }
    @Test fun staleAckAndMalformedRulesCannotModifySavedQueueOrEnableAllShows() {
        val memory = Memory(); val store = setup(memory); baseline(store)
        val before = store.state(); store.clearForReplacement()
        assertFalse(store.commitSnapshotAndAck(PlaybackSnapshot(null, listOf("wrong")), before.generation, emptyList(), 1))
        assertFalse(store.commitSnapshotAndAck(PlaybackSnapshot(null, listOf("wrong")), store.state().generation, emptyList(), 0))
        assertTrue(memory.saved.queue.isEmpty())
        val rules = BrinkAutoQueueStore.encodeRules(BrinkAutoQueueStore.Rules())
        assertThrows(IllegalArgumentException::class.java) { BrinkAutoQueueStore.decodeRules(JSONObject(rules.toString()).put("limit", 1.5)) }
        assertThrows(IllegalArgumentException::class.java) { BrinkAutoQueueStore.decodeRules(JSONObject(rules.toString()).put("modes", JSONObject().put("show", "Unexpected"))) }
    }
    @Test fun perShowLimitCapsSameDayBurstAndRoundTripsPortableRules() {
        val memory = Memory(); val store = setup(memory)
        assertTrue(store.setShowLimit("show", 1, 1))
        refresh(memory, store, listOf(episode("old", 100)))
        val burst = listOf(episode("old", 100), episode("r1", 200), episode("r2", 200), episode("r3", 300), episode("r4", 400))
        val first = refresh(memory, store, burst)!!
        assertEquals(1, first.acceptedTokens.size)
        assertEquals(listOf("r4"), store.readBatch().commands.map { it.episodeId })
        val drained = store.drainCold(1)!!
        assertEquals(listOf("r4"), drained.snapshot.queue)
        // With 1 episode already in Up Next for this show, another new release must not be added.
        assertTrue(refresh(memory, store, burst + episode("r5", 500))!!.acceptedTokens.isEmpty())
        val rules = BrinkAutoQueueStore.Rules(store.state().settings, store.state().modes, store.state().showLimits)
        val encoded = BrinkAutoQueueStore.encodeRules(rules)
        assertEquals(rules, BrinkAutoQueueStore.decodeRules(encoded))
        assertTrue(store.setShowLimit("show", null, 1))
        assertNull(store.state().showLimits["show"])
    }
}
