package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkQueueHistoryStoreTest {
    private class MemoryRecords : BrinkQueueHistoryStore.Records {
        val values = linkedMapOf<String, String>()
        var epoch = 1L
        var restoring = false
        var failAfterWrites: Int? = null
        var reads = 0
        private var depth = 0
        override fun read(key: String): String? { reads++; return values[key] }
        override fun write(key: String, value: String) {
            failAfterWrites?.let { if (it == 0) error("Disk full") else failAfterWrites = it - 1 }
            values[key] = value
        }
        override fun remove(key: String) { values.remove(key) }
        override fun validEpoch(epoch: Long) = !restoring && epoch == this.epoch
        override fun <T> transaction(action: () -> T): T {
            if (depth > 0) return action() // BrinkStorage intentionally has no nested savepoint.
            val before = LinkedHashMap(values)
            depth++
            return try { action() } catch (failure: Throwable) { values.clear(); values.putAll(before); throw failure }
            finally { depth-- }
        }
    }
    private var token = 0
    private fun repository(records: MemoryRecords) = BrinkQueueHistoryStore.Repository(records, { 1234L }, { "token-${++token}" })
    private fun saved(result: BrinkQueueHistoryCapture) = (result as BrinkQueueHistoryCapture.Saved).header

    @Test fun persistedRecordsReloadAndLargeSnapshotRestoresExactly() {
        val records = MemoryRecords(); val first = repository(records)
        val ids = (0..150).map { "episode-$it" }
        val header = saved(first.capture("Before replacing playlist", ids, 1))
        val reopened = repository(records)
        val page = reopened.list()
        assertEquals(header, page.entries.single())
        assertEquals(ids, reopened.load(header.id, page.generation)!!.pendingIds)
        assertEquals(ids.takeLast(51), reopened.loadPage(header.id, page.generation, 100)!!.ids)
    }
    @Test fun newestDuplicateIsSkippedButAnOlderQueueCanBeCapturedAgain() {
        val records = MemoryRecords(); val repo = repository(records)
        saved(repo.capture("Remove", listOf("a", "b"), 1))
        assertEquals(BrinkQueueHistoryCapture.Duplicate, repo.capture("Other label", listOf("a", "b"), 1))
        saved(repo.capture("Remove", listOf("a"), 1))
        saved(repo.capture("Restore", listOf("a", "b"), 1))
        assertEquals(3, repo.list(limit = 16).entries.size)
    }
    @Test fun boundedRingEvictsOldestAndReclaimsItsPages() {
        val records = MemoryRecords(); val repo = repository(records)
        val oldest = saved(repo.capture("First", (0..150).map { "old-$it" }, 1))
        repeat(16) { saved(repo.capture("Edit $it", listOf("episode-$it"), 1)) }
        val page = repo.list(limit = 16)
        assertEquals(16, page.entries.size)
        assertNull(repo.load(oldest.id, page.generation))
        assertEquals(19, records.values.size) // Two retained old pages + 16 live pages + index; fixed-bank bounded.
    }
    @Test fun diskFailureRollsBackPagesAndHeaderAndDoesNotThrowIntoQueueEdit() {
        val records = MemoryRecords(); val repo = repository(records)
        val old = saved(repo.capture("Before remove", listOf("a", "b"), 1))
        val before = LinkedHashMap(records.values)
        records.failAfterWrites = 1 // Fail after an ID page but before publishing its index.
        assertEquals(BrinkQueueHistoryCapture.Failed, repo.capture("Failed capture", listOf("b"), 1))
        assertEquals(before, records.values)
        val page = repo.list()
        assertEquals(listOf("a", "b"), repo.load(old.id, page.generation)!!.pendingIds)
    }
    @Test fun optionalFailureInsideOuterTransactionCannotOverwriteLiveSlotPages() {
        val records = MemoryRecords(); val repo = repository(records)
        val original = saved(repo.capture("First", List(151) { "old-$it" }, 1))
        repeat(15) { repo.capture("Other $it", listOf("other-$it"), 1) }
        val generation = repo.list().generation
        records.failAfterWrites = 1
        records.transaction {
            assertEquals(BrinkQueueHistoryCapture.Failed, repo.capture("Failed overwrite", listOf("new"), 1))
            records.values["playback"] = "Original queue edit still commits"
        }
        assertEquals(List(151) { "old-$it" }, repo.load(original.id, generation)!!.pendingIds)
        assertEquals("Original queue edit still commits", records.values["playback"])
    }

    @Test fun oversizeInputDoesNotChangePreviouslySavedHistory() {
        val records = MemoryRecords(); val repo = repository(records)
        saved(repo.capture("Good", listOf("a"), 1)); val before = LinkedHashMap(records.values)
        assertEquals(BrinkQueueHistoryCapture.TooLarge, repo.capture("Too many", List(10_001) { "$it" }, 1))
        assertEquals(before, records.values)
    }
    @Test fun epochAndGenerationFencesRejectOldCommandsAndSelections() {
        val records = MemoryRecords(); val repo = repository(records)
        val old = saved(repo.capture("First", listOf("a"), 1)); val generation = repo.list().generation
        records.epoch++
        assertEquals(BrinkQueueHistoryCapture.Stale, repo.capture("Old epoch", listOf("b"), 1))
        assertFalse(repo.isCurrent(generation, 1))
        records.restoring = true
        assertEquals(BrinkQueueHistoryCapture.Stale, repo.capture("During restore", listOf("b"), 2))
        repo.clearForReplacement()
        records.restoring = false
        assertNull(repo.load(old.id, generation))
        assertEquals(BrinkQueueHistoryCapture.Stale, repo.capture("Old generation", listOf("b"), 2, generation))
        assertTrue(repo.list().entries.isEmpty())
    }
    @Test fun headerAndIdPagesArePagedWithoutLoadingPrecedingPayloads() {
        val records = MemoryRecords(); val repo = repository(records)
        repeat(10) { repo.capture("Edit $it", listOf("$it"), 1) }
        val first = repo.list(limit = 3)
        assertEquals(3, first.entries.size); assertEquals(3, first.nextOffset)
        assertEquals(3, repo.list(offset = 3, limit = 3).entries.size)
        val large = saved(repo.capture("Large", List(1000) { "large-$it" }, 1))
        records.reads = 0
        val detail = repo.loadPage(large.id, repo.list().generation, 900, 50)!!
        assertEquals(List(50) { "large-${900 + it}" }, detail.ids)
        assertEquals(3, records.reads) // List index, detail index, one direct payload page.
    }
    @Test fun emptySnapshotIsPreservedAndClearingDoesNotAlterOtherLibraryRecords() {
        val records = MemoryRecords(); records.values["playback"] = "Current session"
        val repo = repository(records); val saved = saved(repo.capture("Empty queue", emptyList(), 1))
        val page = repo.list()
        assertEquals(emptyList<String>(), repo.load(saved.id, page.generation)!!.pendingIds)
        assertTrue(repo.clear(1, page.generation))
        assertEquals("Current session", records.values["playback"])
        assertFalse(repo.clear(1, page.generation))
    }
}
