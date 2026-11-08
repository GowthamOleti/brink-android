package club.cred.brink

import android.app.Application
import android.content.Context
import org.json.JSONObject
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
class BrinkArchiveStoreTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-retention", "brink-progress", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }
    @Test fun archiveMembershipIsIndependentAndMetadataDoesNotRefreshMembershipRevision() {
        val store = BrinkArchiveStore(context)
        assertEquals(BrinkRetentionSettings(), store.settings())
        assertEquals(0L, store.revision())
        store.observe("episode", 100, true, 0)
        store.touchDownload("episode", 200)
        assertEquals(0L, store.revision())
        assertEquals(1, store.archive(listOf("episode", "episode"), 300))
        assertEquals(1L, store.revision())
        assertEquals(setOf("episode"), store.snapshot())
        assertTrue(BrinkProgress(context).snapshot().completed.isEmpty())
        assertEquals(0, store.archive(listOf("episode"), 400))
        assertEquals(1L, store.revision())
    }
    @Test fun unarchiveProtectsAgainstLimitAndClearsOldDeletionAcrossReopen() {
        val store = BrinkArchiveStore(context)
        store.archiveForMaintenance(listOf("episode"), 100)
        assertTrue(store.entry("episode")!!.pendingDelete)
        store.unarchive(listOf("episode"), 200)
        val reloaded = BrinkArchiveStore(context).entry("episode")!!
        assertFalse(reloaded.archived); assertFalse(reloaded.pendingDelete); assertTrue(reloaded.excludeLimit)
        store.archive(listOf("episode"), 300)
        assertFalse(store.entry("episode")!!.excludeLimit)
    }
    @Test fun portableExportOmitsObservedCatalogueAndDeletionOwnershipAndRestoresFreshBaseline() {
        val store = BrinkArchiveStore(context)
        repeat(300) { store.observe("observed-$it", 1, true, 1) }
        store.archiveForMaintenance(listOf("archived"), 1)
        store.archive(listOf("excluded"), 1); store.unarchive(listOf("excluded"), 2)
        val json = store.export()
        assertEquals(2, json.getJSONArray("entries").length())
        assertFalse(json.toString().contains("pendingDelete")); assertFalse(json.toString().contains("completed"))
        val revision = store.revision()
        store.restore(json)
        assertTrue(store.revision() > revision)
        assertEquals(setOf("archived"), store.snapshot())
        assertFalse(store.entry("archived")!!.pendingDelete)
        assertEquals(0L, store.entry("archived")!!.completed)
        assertTrue(store.entry("archived")!!.seen > 1)
        assertNull(store.entry("observed-0"))
        store.restore(JSONObject()); assertEquals(BrinkRetentionSettings(), store.settings()); assertTrue(store.snapshot().isEmpty())
    }
    @Test fun boundedPendingCursorReachesProtectedHeadAndEverythingBeyondThirtyTwo() {
        val store = BrinkArchiveStore(context)
        val ids = (0 until 100).map { "episode-$it" }
        store.archiveForMaintenance(ids, 100)
        val seen = mutableSetOf<String>(); var cursor = 0
        repeat(8) {
            val page = store.pendingPage(cursor, 16)
            assertTrue(page.first.size <= 16); seen.addAll(page.first); cursor = page.second
        }
        assertEquals(ids.toSet(), seen)
    }
}
