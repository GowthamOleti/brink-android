package club.cred.brink

import android.app.Application
import club.cred.brink.BrinkSyncUpdate.Field.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkSyncSqliteStoreTest {
    private inline fun withStore(context: android.content.Context, work: (BrinkSyncSqliteStore) -> Unit) {
        val db = BrinkSyncSqliteStore(context)
        try { work(db) } finally { db.close() }
    }

    @Test fun closeAndReopenPreservesPendingTombstoneAndSeparatesProfiles() {
        val context = RuntimeEnvironment.getApplication()
        withStore(context) { db ->
            val a = BrinkLocalSyncReplica("profile-a", "phone", db)
            val b = BrinkLocalSyncReplica("profile-b", "phone", db)
            a.put("episode", Liked, 1)
            val first = a.outbound()
            a.put("episode", Liked, null)
            a.acknowledge(first)
            b.put("episode", Liked, 1)
        }
        withStore(context) { db ->
            val a = BrinkLocalSyncReplica("profile-a", "phone", db)
            val b = BrinkLocalSyncReplica("profile-b", "phone", db)
            assertNull(a.get("episode", Liked))
            assertNull(a.outbound().single().value)
            assertEquals(1L, b.get("episode", Liked))
            a.acknowledge(a.outbound())
        }
        withStore(context) { db ->
            assertTrue(BrinkLocalSyncReplica("profile-a", "phone", db).outbound().isEmpty())
            assertEquals(1, BrinkLocalSyncReplica("profile-b", "phone", db).outbound().size)
        }
    }

    @Test fun aStaleHandleCannotUndoACommittedAcknowledgementOrOverwriteNewEdits() {
        val context = RuntimeEnvironment.getApplication()
        withStore(context) { db ->
            val writer = BrinkLocalSyncReplica("partition", "watch", db)
            writer.put("e", ProgressMs, 10L)
            val stale = BrinkLocalSyncReplica("partition", "watch", db)
            writer.acknowledge(writer.outbound())
            assertThrows(IllegalStateException::class.java) { stale.put("e", ProgressMs, 20L) }
            val reopened = BrinkLocalSyncReplica("partition", "watch", db)
            assertEquals(10L, reopened.get("e",ProgressMs))
            assertTrue(reopened.outbound().isEmpty())
        }
    }
}
