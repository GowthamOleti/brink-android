package club.cred.brink

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkSmartPlaylistMembershipStoreTest {
    @Test fun legacyPlaylistIsReadableThenMembershipFreezesUntilAccessReturns() {
        val app = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        app.deleteDatabase("brink-library.db")
        try {
            val smart = BrinkSmartPlaylist("smart-first", "Existing smart playlist")
            val collections = BrinkCollectionsStore(app)
            collections.save(BrinkCollections(smartPlaylists = listOf(smart)))
            var entitled = false
            val snapshots = BrinkSmartPlaylistMembershipStore(app) { entitled }
            val epoch = BrinkStorage.restoreEpoch()
            assertNull(snapshots.read(smart.id))
            assertEquals(emptyList<String>(), snapshots.record(smart, listOf("new"), epoch, legacyRead = false))
            assertEquals(listOf("first", "second"), snapshots.record(smart, listOf("first", "second", "first"), epoch, legacyRead = true))
            assertEquals(listOf("first", "second"), snapshots.record(smart, listOf("fresh"), epoch, legacyRead = true))
            entitled = true
            assertEquals(listOf("fresh", "first"), snapshots.record(smart, listOf("fresh", "first"), epoch, legacyRead = false))
            entitled = false
            assertEquals(listOf("fresh", "first"), snapshots.record(smart, listOf("later"), epoch, legacyRead = false))
            assertEquals(listOf(smart), collections.snapshot().smartPlaylists)
            collections.save(BrinkCollections())
            assertNull(snapshots.read(smart.id))
            assertEquals(emptyList<String>(), snapshots.record(smart, listOf("late"), epoch, legacyRead = true))
        } finally {
            BrinkStorage.closeForTests()
        }
    }
}
