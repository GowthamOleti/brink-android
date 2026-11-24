package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import club.cred.brink.BrinkSyncUpdate.Field.*

class BrinkLocalSyncReplicaTest {
    private class Storage : BrinkSyncPersistence {
        private val entries = mutableMapOf<Pair<String, String>, BrinkSyncSnapshot>()
        var broken = false
        override fun load(scope: String, replicaId: String) = entries[scope to replicaId] ?: BrinkSyncSnapshot()
        override fun save(scope: String, replicaId: String, previous: BrinkSyncSnapshot, snapshot: BrinkSyncSnapshot) {
            check(!broken)
            entries[scope to replicaId] = snapshot
        }
    }

    @Test fun staleAcknowledgementCannotDropAnEditMadeDuringUpload() {
        val storage = Storage()
        val sender = BrinkLocalSyncReplica("profile", "phone", storage)
        val recipient = BrinkLocalSyncReplica("profile", "tablet", storage)
        sender.put("show/episode", ProgressMs, 10_000)
        val sent = sender.outbound()
        sender.put("show/episode", ProgressMs, 4_000) // An intentional rewind may be newer.
        assertTrue(recipient.receive("profile", sent))
        sender.acknowledge(sent)
        val reopened = BrinkLocalSyncReplica("profile", "phone", storage)
        assertEquals(4_000L, reopened.outbound().single().value)
        assertTrue(recipient.receive("profile", reopened.outbound()))
        assertTrue(recipient.receive("profile", sent))
        assertEquals(4_000L, recipient.get("show/episode", ProgressMs))
    }

    @Test fun tombstoneRejectsReplayAndOtherAccountIsolated() {
        val storage = Storage()
        val a = BrinkLocalSyncReplica("profile", "a", storage)
        val b = BrinkLocalSyncReplica("profile", "b", storage)
        a.put("episode", Liked, 1)
        val original = a.outbound()
        b.receive("profile", original)
        b.put("episode", Liked, null)
        assertFalse(a.receive("different profile", b.outbound()))
        assertEquals(1L, a.get("episode", Liked))
        assertTrue(a.receive("profile", b.outbound()))
        assertTrue(a.receive("profile", original))
        assertNull(a.get("episode", Liked))
        assertTrue(a.outbound().isEmpty())
    }

    @Test fun simultaneousEditsConvergeAndFailedWriteIsNeverAcknowledgedLocally() {
        val storage = Storage()
        val a = BrinkLocalSyncReplica("profile", "a", storage)
        val b = BrinkLocalSyncReplica("profile", "b", storage)
        a.put("episode", Completed, 0)
        b.put("episode", Completed, 1)
        val aUpdate = a.outbound()
        val bUpdate = b.outbound()
        a.receive("profile", bUpdate)
        b.receive("profile", aUpdate)
        assertEquals(b.get("episode", Completed), a.get("episode", Completed))
        storage.broken = true
        assertThrows(IllegalStateException::class.java) { a.put("episode", Completed, 0) }
        assertEquals(1L, a.get("episode", Completed))
        assertTrue(a.outbound().isEmpty())
    }
}
