package club.cred.brink

import android.app.Application
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkNamedQueuesTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val epoch get() = BrinkStorage.restoreEpoch()
    @Before fun reset() { BrinkStorage.closeForTests(); app.deleteDatabase("brink-library.db") }
    @After fun close() { BrinkStorage.closeForTests() }

    @Test fun commuteParksRegularQueueAndOnlyReplacesItsOwnPicks() {
        val store = BrinkPlaybackStore(app)
        val original = PlaybackSnapshot("listening", listOf("b", "a"), 45000)
        store.save(original)
        val mixId = BrinkNamedQueues.COMMUTE
        fun start(ids: List<String>) {
            val before = store.snapshot()
            val index = BrinkNamedQueues.index(app)
            BrinkNamedQueues.validateMix(ids, before.currentId, before.queue)
            val swap = BrinkNamedQueues.Swap(index.revision, epoch, mixId, ids.first(), before.queue, ids.drop(1), newMix = true)
            BrinkNamedQueues.arm(swap)
            try {
                store.save(PlaybackSnapshot(ids.first(), ids.drop(1)))
            } finally { BrinkNamedQueues.disarm(swap) }
            val after = BrinkNamedQueues.index(app)
            assertEquals(mixId, after.active)
            assertEquals(2, after.entries.size)
            assertEquals(original.queue, BrinkNamedQueues.read(app, after.revision, "main"))
            assertEquals(original.queue, BrinkNamedQueues.parkedBeforeMix(app))
            assertEquals(ids.drop(1), store.snapshot().queue)
            assertTrue(BrinkNamedQueues.mixActive(app))
            assertNull(BrinkAutoQueueStore.drainCold(app, epoch))
        }
        start(listOf("first", "third", "second"))
        BrinkStorage.closeForTests()
        assertEquals(original.queue, BrinkNamedQueues.parkedBeforeMix(app))
        start(listOf("solo"))
        val index = BrinkNamedQueues.index(app)
        val restore = BrinkNamedQueues.Swap(index.revision, epoch, "main", "solo", emptyList(), original.queue)
        BrinkNamedQueues.arm(restore)
        try { store.save(PlaybackSnapshot("solo", original.queue)) }
        finally { BrinkNamedQueues.disarm(restore) }
        assertEquals(original.queue, store.snapshot().queue)
        assertFalse(BrinkNamedQueues.mixActive(app))
        assertTrue(BrinkNamedQueues.parkedBeforeMix(app).isEmpty())
    }

    @Test fun commuteLeavesSameNamedUserQueueAloneAndRejectsStalePicks() {
        val user = BrinkQueueIndex().edit(null, "Commute mix")
        val withMix = user.withCommute("Commute mix")
        assertEquals(user.entries, withMix.entries.take(2))
        assertEquals("Commute mix (2)", withMix.entries.last().name)
        assertEquals(withMix, withMix.withCommute("Commute mix"))
        assertThrows(IllegalStateException::class.java) { BrinkNamedQueues.validateMix(listOf("a"), "playing", listOf("a")) }
        assertThrows(IllegalStateException::class.java) { BrinkNamedQueues.validateMix(listOf("playing"), "playing", emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { BrinkNamedQueues.validateMix(listOf("a", "a"), null, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { BrinkNamedQueues.validateMix(emptyList(), null, emptyList()) }
    }

    @Test fun switchingParksOnlyPendingIdsAndRoundTripsAfterReopening() {
        val store = BrinkPlaybackStore(app)
        val original = PlaybackSnapshot("playing", listOf("b", "a"), 22_400)
        store.save(original)
        BrinkNamedQueues.edit(app, epoch, "initial", null, " Running ")
        fun switch(id: String) {
            val index = BrinkNamedQueues.index(app)
            val before = store.snapshot()
            val target = BrinkNamedQueues.read(app, index.revision, id)
            val swap = BrinkNamedQueues.Swap(index.revision, epoch, id, before.currentId, before.queue, target)
            BrinkNamedQueues.arm(swap)
            try { store.save(before.copy(queue = target)) } finally { BrinkNamedQueues.disarm(swap) }
            assertEquals(id, BrinkNamedQueues.index(app).active)
        }
        val running = BrinkNamedQueues.index(app).entries.last()
        assertEquals("Running", running.name)
        switch(running.id)
        assertEquals(original.copy(queue = emptyList()), store.snapshot())
        store.save(original.copy(queue = listOf("z")))
        BrinkStorage.closeForTests()
        switch("main")
        assertEquals(original, store.snapshot())
        switch(running.id)
        assertEquals(listOf("z"), store.snapshot().queue)
    }

    @Test fun wrongCheckpointAndFailedDatabaseTransactionCannotCommitSwitch() {
        BrinkNamedQueues.edit(app, epoch, "initial", null, "Focus")
        val index = BrinkNamedQueues.index(app)
        val swap = BrinkNamedQueues.Swap(index.revision, epoch, index.entries.last().id, null, listOf("a"), emptyList())
        BrinkNamedQueues.arm(swap)
        try {
            val store = BrinkPlaybackStore(app)
            store.save(PlaybackSnapshot(queue = listOf("a")))
            assertEquals(index, BrinkNamedQueues.index(app))
            assertThrows(IllegalStateException::class.java) {
                BrinkStorage.transaction(app) { store.detachedQueue(emptyList()); error("rollback") }
            }
            assertEquals(index, BrinkNamedQueues.index(app))
            assertEquals(listOf("a"), store.snapshot().queue)
            store.detachedQueue(emptyList())
            assertEquals(swap.id, BrinkNamedQueues.index(app).active)
        } finally { BrinkNamedQueues.disarm(swap) }
    }

    @Test fun twoEmptyQueuesCanSwitchAndStaleRenamesAreRejected() {
        val store = BrinkPlaybackStore(app)
        store.save(PlaybackSnapshot())
        val created = BrinkNamedQueues.edit(app, epoch, "initial", null, "Travel")
        val id = created.entries.last().id
        val swap = BrinkNamedQueues.Swap(created.revision, epoch, id, null, emptyList(), emptyList())
        BrinkNamedQueues.arm(swap)
        try { store.detachedQueue(emptyList()) } finally { BrinkNamedQueues.disarm(swap) }
        assertEquals(id, BrinkNamedQueues.index(app).active)
        assertThrows(IllegalStateException::class.java) { BrinkNamedQueues.edit(app, epoch, created.revision, id, "Old") }
    }

    @Test fun namesAreUniqueAndActiveQueueCannotBeDeleted() {
        val index = BrinkQueueIndex().edit(null, "Sleep")
        assertThrows(IllegalArgumentException::class.java) { index.edit(null, " sleep ") }
        assertThrows(IllegalArgumentException::class.java) { index.edit("main", null) }
        val renamed = index.edit(index.entries.last().id, "Books")
        assertEquals("Books", renamed.entries.last().name)
        assertEquals(1, renamed.edit(renamed.entries.last().id, null).entries.size)
    }
}
