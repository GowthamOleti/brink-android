package club.cred.brink

import android.app.Application
import android.content.Context
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkUnfinishedAutoArchiveTest {
    private lateinit var context: Context

    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-retention", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @After fun teardown() { BrinkStorage.closeForTests() }

    private fun show(id: String, count: Int) = Show(
        id, id, "Publisher", "", "", 0,
        (0 until count).map { index ->
            Episode("$id-$index", id, "Episode $index", id, "", "https://example.invalid/$id/$index", 600, "", 0,
                publishedAt = index.toLong())
        },
    )

    private fun seed(vararg shows: Show) {
        BrinkCatalogStore.save(context, shows.toList())
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", shows.map { it.id }.toSet()).commit()
    }

    @Test fun settingsAndOverridesCombinationsAndIndependentReset() {
        for (gSwitch in listOf(false, true)) {
            for (g24h in listOf(false, true)) {
                val global = BrinkRetentionSettings(unfinishedOnSwitch = gSwitch, unfinishedAfter24Hours = g24h)
                for (oSwitch in listOf(null, true, false)) {
                    for (o24h in listOf(null, true, false)) {
                        val ov = BrinkRetentionOverrides(unfinishedOnSwitch = oSwitch, unfinishedAfter24Hours = o24h)
                        assertEquals(oSwitch ?: gSwitch, global.effectiveUnfinishedOnSwitch(ov))
                        assertEquals(o24h ?: g24h, global.effectiveUnfinishedAfter24Hours(ov))
                    }
                }
            }
        }
        val both = BrinkRetentionOverrides(unfinishedOnSwitch = true, unfinishedAfter24Hours = false)
        val resetSwitch = both.copy(unfinishedOnSwitch = null)
        assertNull(resetSwitch.unfinishedOnSwitch)
        assertEquals(false, resetSwitch.unfinishedAfter24Hours)
    }

    @Test fun jsonRoundTripAndLegacyDefaultsPreserveExplicitFalse() {
        val legacySettings = BrinkArchiveStore.decodeSettings(JSONObject("""{"played":"Never","inactive":"Never","includeLiked":false}"""))
        assertFalse(legacySettings.unfinishedOnSwitch)
        assertFalse(legacySettings.unfinishedAfter24Hours)

        val settings = BrinkRetentionSettings(unfinishedOnSwitch = true, unfinishedAfter24Hours = true)
        val decodedSettings = BrinkArchiveStore.decodeSettings(BrinkArchiveStore.settingsJson(settings))
        assertEquals(settings, decodedSettings)

        val legacyOverride = BrinkArchiveStore.decodeOverrides(JSONObject("""{"episodeLimit":0}"""))
        assertNull(legacyOverride.unfinishedOnSwitch)
        assertNull(legacyOverride.unfinishedAfter24Hours)

        val explicitOverride = BrinkRetentionOverrides(unfinishedOnSwitch = false, unfinishedAfter24Hours = true)
        val decodedOverride = BrinkArchiveStore.decodeOverrides(BrinkArchiveStore.overridesJson(explicitOverride))
        assertEquals(explicitOverride, decodedOverride)

        val doc = JSONObject()
            .put("version", 1)
            .put("settings", BrinkArchiveStore.settingsJson(settings))
            .put("shows", JSONObject().put("s1", BrinkArchiveStore.overridesJson(explicitOverride)))
            .put("entries", org.json.JSONArray())
        BrinkArchiveStore.validate(doc, knownShow = { it == "s1" })
    }

    @Test fun enabledSchedulesBackgroundOnlyFor24hTimerNotSwitchRule() {
        val store = BrinkArchiveStore(context)
        assertFalse(BrinkRetentionMaintenance.enabled(context))

        store.saveSettings(BrinkRetentionSettings(unfinishedOnSwitch = true))
        assertFalse(BrinkRetentionMaintenance.enabled(context))

        store.saveSettings(BrinkRetentionSettings(unfinishedAfter24Hours = true))
        assertTrue(BrinkRetentionMaintenance.enabled(context))

        store.saveSettings(BrinkRetentionSettings())
        store.saveShowSettings("s1", BrinkRetentionOverrides(unfinishedAfter24Hours = true))
        assertTrue(BrinkRetentionMaintenance.enabled(context))
    }

    @Test fun sameShowSwitchArchivesUnfinishedAndRetiresQueueButPreservesProtected() {
        seed(show("a", 5), show("b", 1))
        val store = BrinkArchiveStore(context)
        val progress = BrinkProgress(context)
        store.saveSettings(BrinkRetentionSettings(unfinishedOnSwitch = true))

        // a-0: unfinished queued -> archive & remove from queue, keep resume
        // a-1: liked unfinished -> protected
        // a-2: manually unarchived after listen -> protected
        // a-3: current playing episode (switch target) -> never archived
        // b-0: other show unfinished -> untouched
        progress.record("a-0", 120_000, 10_000, false)
        progress.record("a-1", 120_000, 10_000, false)
        progress.record("a-2", 120_000, 10_000, false)
        progress.record("b-0", 120_000, 10_000, false)
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf("a-1")).commit()

        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        store.archive(listOf("a-2"))
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        store.unarchive(listOf("a-2"))

        BrinkPlaybackStore(context).save(PlaybackSnapshot("a-3", listOf("a-0", "b-0")))

        val now = System.currentTimeMillis()
        val archived = BrinkRetentionMaintenance.archiveUnfinishedOnSameShowSwitch(context, "a-3", now)
        assertEquals(1, archived)
        assertTrue(store.isArchived("a-0"))
        assertFalse(store.isArchived("a-1"))
        assertFalse(store.isArchived("a-2"))
        assertFalse(store.isArchived("a-3"))
        assertFalse(store.isArchived("b-0"))

        assertEquals(listOf("b-0"), BrinkPlaybackStore(context).snapshot().queue)
        assertEquals(120_000L, progress.snapshot().resumes["a-0"]?.positionMs)
    }

    @Test fun twentyFourHourTimerArchivesEligibleUnfinishedAndRespectsShowOffOverride() {
        seed(show("a", 2), show("b", 1))
        val store = BrinkArchiveStore(context)
        val progress = BrinkProgress(context)
        store.saveSettings(BrinkRetentionSettings(unfinishedAfter24Hours = true))
        store.saveShowSettings("b", BrinkRetentionOverrides(unfinishedAfter24Hours = false))

        progress.record("a-0", 60_000, 10_000, false)
        progress.record("b-0", 60_000, 10_000, false)
        BrinkPlaybackStore(context).save(PlaybackSnapshot(null, listOf("a-0", "a-1", "b-0")))

        // Verify < 24h leaves all unfinished episodes unarchived.
        val t0 = progress.snapshot().resumes.getValue("a-0").lastPlayedAt
        BrinkRetentionMaintenance.runPass(context, now = t0 + Duration.ofHours(23).toMillis())
        assertFalse(store.isArchived("a-0"))
        assertFalse(store.isArchived("b-0"))
        assertEquals(listOf("a-0", "a-1", "b-0"), BrinkPlaybackStore(context).snapshot().queue)

        // Verify >= 24h archives eligible a-0, retires it from queue, preserves resume, and respects b's Off override.
        BrinkRetentionMaintenance.runPass(context, now = t0 + Duration.ofHours(25).toMillis())
        assertTrue(store.isArchived("a-0"))
        assertFalse(store.isArchived("a-1"))
        assertFalse(store.isArchived("b-0"))
        assertEquals(listOf("a-1", "b-0"), BrinkPlaybackStore(context).snapshot().queue)
        assertEquals(60_000L, progress.snapshot().resumes["a-0"]?.positionMs)
    }
}
