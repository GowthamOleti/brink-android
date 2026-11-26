package club.cred.brink

import android.app.Application
import android.content.Context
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
class BrinkOrganizationBackupTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads", BrinkAutoQueueStore.RULES_FAMILY,
            BrinkAutoQueueStore.EVENTS_FAMILY).forEach { context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit() }
    }
    private fun io(action: () -> Unit) {
        val worker = java.util.concurrent.Executors.newSingleThreadExecutor()
        try { worker.submit(java.util.concurrent.Callable { action() }).get(30, java.util.concurrent.TimeUnit.SECONDS) }
        finally { worker.shutdownNow() }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }

    @Test fun streamingBackupRetainsDisplayAndPortableRulesButStartsANewMailboxGeneration() = io {
        val episode = Episode("e", "s", "Episode", "Show", "", "https://example.com/e.mp3", 60, "Date", 0)
        BrinkCatalogStore.save(context, listOf(Show("s", "Show", "", "", "", 0, listOf(episode), "https://example.com/feed")))
        val epoch = BrinkStorage.restoreEpoch()
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("s")).commit()
        val display = BrinkShowDisplaySettings(BrinkShowEpisodeSort.Shortest, BrinkShowEpisodeGrouping.Season)
        BrinkShowDisplayStore.setDefaults(context, display, true, epoch)
        BrinkShowDisplayStore.setOverride(context, "s", display.copy(sort = BrinkShowEpisodeSort.Oldest), epoch)
        BrinkAutoQueueStore.setMode(context, "s", BrinkAutoQueueMode.Next, epoch)
        BrinkAutoQueueStore.setLimit(context, 50, epoch)
        val oldGeneration = BrinkAutoQueueStore.state(context).generation
        BrinkBackupSnapshot.persisted(context).use { prepared ->
            val metadata = prepared.metadata
            assertEquals(50, metadata.getJSONObject("autoQueue").getInt("limit"))
            BrinkStorage.transaction(context) {
                prepared.replaceCatalog(context)
                BrinkShowDisplayStore.restore(context, metadata.getJSONObject("showDisplay"))
                BrinkAutoQueueStore.restoreRules(context, metadata.getJSONObject("autoQueue"))
            }
        }
        assertEquals(display, BrinkShowDisplayStore.defaults(context).settings)
        assertEquals(BrinkShowEpisodeSort.Oldest, BrinkShowDisplayStore.effective(context, "s").settings.sort)
        assertEquals(BrinkAutoQueueMode.Next, BrinkAutoQueueStore.mode(context, "s"))
        assertNotEquals(oldGeneration, BrinkAutoQueueStore.state(context).generation)
        assertTrue(BrinkAutoQueueStore.readBatch(context).commands.isEmpty())
    }

    @Test fun oldBackupResetsAutomaticRulesAndDisplayOverrides() = io {
        BrinkAutoQueueStore.restoreRules(context, BrinkAutoQueueStore.encodeRules(BrinkAutoQueueStore.Rules(
            BrinkAutoQueueSettings(50), mapOf("s" to BrinkAutoQueueMode.Next))))
        BrinkShowDisplayStore.setDefaults(context, BrinkShowDisplaySettings(BrinkShowEpisodeSort.Longest), true, BrinkStorage.restoreEpoch())
        BrinkShowDisplayStore.restore(context, null)
        BrinkAutoQueueStore.restoreRules(context, BrinkAutoQueueStore.encodeRules(BrinkAutoQueueStore.Rules()))
        assertEquals(BrinkShowDisplaySettings(), BrinkShowDisplayStore.defaults(context).settings)
        assertTrue(BrinkAutoQueueStore.state(context).modes.isEmpty())
        assertEquals(100, BrinkAutoQueueStore.settings(context).limit)
    }

    @Test fun portableBackupOmitsPreferencesForTheLocalFilesShow() = io {
        val saved = Show("s", "Show", "", "", "", 0, emptyList(), "https://example.com/feed")
        val local = Show("local-files", "Your files", "", "", "", 0, emptyList())
        BrinkCatalogStore.save(context, listOf(saved, local))
        val preferences = BrinkShowPreferencesStore(context)
        preferences.save(local.id, BrinkShowPreferences(priority = true))
        preferences.save(saved.id, BrinkShowPreferences(priority = true))

        BrinkBackupSnapshot.persisted(context).use { prepared ->
            assertFalse(prepared.containsShow(local.id))
            assertEquals(setOf(saved.id), BrinkShowPreferencesStore.decodeMap(prepared.metadata.getJSONObject("showPreferences")).keys)
        }
        assertTrue(preferences.get(local.id).priority)
    }
}
