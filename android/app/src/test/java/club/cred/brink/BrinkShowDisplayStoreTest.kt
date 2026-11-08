package club.cred.brink

import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.Assert.*
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkShowDisplayStoreTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        BrinkStorage.restoring = false
        BrinkCatalogStore.save(context, listOf("one", "two", "local-files").map { Show(it, it, "", "", "", 0, emptyList()) })
    }
    @After fun close() { BrinkStorage.restoring = false; BrinkStorage.closeForTests() }
    private fun epoch() = BrinkStorage.restoreEpoch()
    @Test fun legacyOldestSurvivesUnlessExplicitlyApplyingDefaultsToExistingShows() {
        assertEquals(BrinkShowEpisodeSort.Oldest, BrinkShowDisplayStore.effective(context, "one", BrinkShowSortOrder.Oldest).settings.sort)
        val defaults = BrinkShowDisplaySettings(BrinkShowEpisodeSort.TitleAscending, BrinkShowEpisodeGrouping.Season)
        BrinkShowDisplayStore.setDefaults(context, defaults, false, epoch())
        assertEquals(BrinkShowEpisodeSort.Oldest, BrinkShowDisplayStore.effective(context, "one", BrinkShowSortOrder.Oldest).settings.sort)
        BrinkShowDisplayStore.setDefaults(context, defaults, true, epoch())
        assertEquals(defaults, BrinkShowDisplayStore.effective(context, "one", BrinkShowSortOrder.Oldest).settings)
    }
    @Test fun globalChangesPreserveExplicitOverridesUntilApplyToExisting() {
        val custom = BrinkShowDisplaySettings(BrinkShowEpisodeSort.Shortest, BrinkShowEpisodeGrouping.Downloaded)
        BrinkShowDisplayStore.setOverride(context, "one", custom, epoch())
        val defaults = BrinkShowDisplaySettings(BrinkShowEpisodeSort.Longest)
        BrinkShowDisplayStore.setDefaults(context, defaults, false, epoch())
        assertEquals(custom, BrinkShowDisplayStore.effective(context, "one").settings)
        assertEquals(defaults, BrinkShowDisplayStore.effective(context, "two").settings)
        BrinkShowDisplayStore.setDefaults(context, defaults, true, epoch())
        assertEquals(defaults, BrinkShowDisplayStore.effective(context, "one").settings)
        assertTrue(BrinkShowDisplayStore.effective(context, "one").inherits)
    }
    @Test fun explicitInheritanceOverridesLegacyOldestAndRoundtrips() {
        BrinkShowDisplayStore.setOverride(context, "one", null, epoch())
        assertTrue(BrinkShowDisplayStore.effective(context, "one", BrinkShowSortOrder.Oldest).inherits)
        assertEquals(BrinkShowEpisodeSort.Newest, BrinkShowDisplayStore.effective(context, "one", BrinkShowSortOrder.Oldest).settings.sort)
        val portable = BrinkShowDisplayStore.export(context)
        assertTrue(portable.getJSONObject("shows").isNull("one"))
        BrinkShowDisplayStore.restore(context, portable)
        assertTrue(BrinkShowDisplayStore.effective(context, "one", BrinkShowSortOrder.Oldest).inherits)
    }
    @Test fun portableRoundtripIncludesOnlyCurrentOverridesAndExcludesLocalFiles() {
        val first = BrinkShowDisplaySettings(BrinkShowEpisodeSort.TitleDescending)
        BrinkShowDisplayStore.setOverride(context, "one", first, epoch())
        BrinkShowDisplayStore.setDefaults(context, BrinkShowDisplaySettings(), true, epoch())
        val current = BrinkShowDisplaySettings(grouping = BrinkShowEpisodeGrouping.Liked)
        BrinkShowDisplayStore.setOverride(context, "two", current, epoch())
        BrinkShowDisplayStore.setOverride(context, "local-files", first, epoch())
        val json = BrinkShowDisplayStore.export(context)
        assertEquals(setOf("two"), json.getJSONObject("shows").keys().asSequence().toSet())
        BrinkShowDisplayStore.restore(context, json)
        assertEquals(current, BrinkShowDisplayStore.effective(context, "two").settings)
        assertEquals(BrinkShowDisplaySettings(), BrinkShowDisplayStore.effective(context, "one").settings)
    }
    @Test fun malformedAndForeignSettingsRejectWithoutReplacingDefaults() {
        val defaults = BrinkShowDisplaySettings(BrinkShowEpisodeSort.Longest)
        BrinkShowDisplayStore.setDefaults(context, defaults, false, epoch())
        val bad = BrinkShowDisplayStore.emptyPortable().put("shows", JSONObject().put("foreign", JSONObject().put("sort", "Newest")))
        assertTrue(runCatching { BrinkShowDisplayStore.restore(context, bad) }.isFailure)
        assertEquals(defaults, BrinkShowDisplayStore.defaults(context).settings)
        assertTrue(runCatching { BrinkShowDisplayStore.decode(BrinkShowDisplayStore.emptyPortable().put("ignoreLegacy", "true")) }.isFailure)
        for (version in listOf<Any>("1", 1.5, true)) {
            assertTrue(runCatching { BrinkShowDisplayStore.decode(BrinkShowDisplayStore.emptyPortable().put("version", version)) }.isFailure)
        }
    }
    @Test fun staleEpochCannotChangeNewLibraryDisplaySettings() {
        val old = epoch()
        BrinkStorage.restoring = true; BrinkStorage.restoring = false
        assertTrue(runCatching { BrinkShowDisplayStore.setDefaults(context, BrinkShowDisplaySettings(BrinkShowEpisodeSort.Oldest), false, old) }.isFailure)
        assertEquals(BrinkShowDisplaySettings(), BrinkShowDisplayStore.defaults(context).settings)
    }
}
