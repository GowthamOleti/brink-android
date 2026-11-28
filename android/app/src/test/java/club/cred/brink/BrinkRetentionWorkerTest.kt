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
class BrinkRetentionWorkerTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-retention", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }
    private fun show(id: String, count: Int) = Show(id, id, "Publisher", "", "", 0,
        (0 until count).map { index -> Episode("$id-$index", id, "Episode", id, "", "https://example.invalid/$index", 60, "", 0,
            publishedAt = index.toLong()) })
    private fun seed(vararg shows: Show) {
        BrinkCatalogStore.save(context, shows.toList())
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", shows.map { it.id }.toSet()).commit()
    }
    @Test fun neverDefaultDoesNotObserveOrArchiveCatalogue() {
        seed(show("show", 300))
        assertFalse(BrinkRetentionMaintenance.runOnce(context))
        assertNull(BrinkArchiveStore(context).entry("show-0"))
        assertTrue(BrinkArchiveStore(context).snapshot().isEmpty())
    }
    @Test fun recentCompletionBeyondGlobalWindowIsPrioritizedWithoutClearingListeningData() {
        seed(show("show", 300))
        val progress = BrinkProgress(context)
        progress.record("show-250", 59_000, 10_000, true)
        BrinkArchiveStore(context).saveSettings(BrinkRetentionSettings(played = BrinkArchivePlayed.AfterPlaying))
        BrinkRetentionMaintenance.runOnce(context)
        assertTrue(BrinkArchiveStore(context).isArchived("show-250"))
        assertTrue("show-250" in progress.snapshot().completed)
        assertEquals(10_000L, progress.snapshot().totalMs)
    }
    @Test fun hugeFirstShowDoesNotStarveSecondShowAndEachPassHonorsArchiveBudget() {
        seed(show("a", 300), show("b", 100))
        val store = BrinkArchiveStore(context)
        store.saveShowSettings("a", BrinkRetentionOverrides(episodeLimit = 1))
        store.saveShowSettings("b", BrinkRetentionOverrides(episodeLimit = 1))
        repeat(10) {
            val before = store.snapshot().size
            BrinkRetentionMaintenance.runOnce(context)
            assertTrue(store.snapshot().size - before <= 32)
        }
        assertTrue(store.snapshot().any { it.startsWith("b-") })
        assertFalse(store.isArchived("b-99"))
        assertFalse(store.isArchived("a-299"))
    }
    @Test fun explicitUnarchiveOfCompletedEpisodeSurvivesUntilAnotherCompletion() {
        seed(show("show", 1))
        val store = BrinkArchiveStore(context)
        val progress = BrinkProgress(context)
        store.saveSettings(BrinkRetentionSettings(played = BrinkArchivePlayed.AfterPlaying))
        progress.record("show-0", 59_000, 1000, true)
        BrinkRetentionMaintenance.runOnce(context)
        assertTrue(store.isArchived("show-0"))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        store.unarchive(listOf("show-0"))
        BrinkRetentionMaintenance.runOnce(context)
        assertFalse(store.isArchived("show-0"))
        assertTrue("show-0" in progress.snapshot().completed)
        progress.markCompleted("show-0", false)
        BrinkRetentionMaintenance.runOnce(context)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        progress.record("show-0", 59_000, 1000, true)
        BrinkRetentionMaintenance.runOnce(context)
        assertTrue(store.isArchived("show-0"))
    }
    @Test fun manuallyUnarchivedAndRestoredCompletedEpisodesAreNotMistakenForNewCompletions() {
        seed(show("show", 1))
        val store = BrinkArchiveStore(context)
        val progress = BrinkProgress(context)
        store.saveSettings(BrinkRetentionSettings(played = BrinkArchivePlayed.AfterPlaying))
        progress.markCompleted("show-0", true)
        store.archive(listOf("show-0")) // No observer has established completedAt yet.
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        store.unarchive(listOf("show-0"))
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        BrinkRetentionMaintenance.runOnce(context)
        assertFalse(store.isArchived("show-0"))
        val portable = store.export()
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        store.restore(portable)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
        BrinkRetentionMaintenance.runOnce(context)
        assertFalse(store.isArchived("show-0"))
        assertTrue("show-0" in progress.snapshot().completed)
    }
    @Test fun liveQueueBookmarksAndLikedRemainUnarchivedAfterPlaying() {
        seed(show("show", 10))
        val store = BrinkArchiveStore(context)
        store.saveSettings(BrinkRetentionSettings(played = BrinkArchivePlayed.AfterPlaying))
        BrinkProgress(context).markAllCompleted((0 until 10).map { "show-$it" }.asSequence())
        BrinkPlaybackStore(context).save(PlaybackSnapshot("show-0", listOf("show-1")))
        BrinkBookmarksStore(context).add(Bookmark("show-2", 1000))
        BrinkStorage.preferences(context, "brink-native").edit().putStringSet("liked", setOf("show-3")).commit()
        BrinkRetentionMaintenance.runOnce(context)
        assertEquals((4 until 10).map { "show-$it" }.toSet(), store.snapshot())
    }
    @Test fun anUnfinishedCatalogueSweepIsNotUrgentAndEndsWhenTheCursorWraps() {
        seed(show("show", 300))
        BrinkArchiveStore(context).saveSettings(BrinkRetentionSettings(inactive = BrinkArchiveInactive.Week1))
        // 48 previews per pass: six passes leave more of the catalogue, the seventh reaches its end.
        val passes = List(7) { BrinkRetentionMaintenance.runPass(context) }
        assertEquals(List(6) { true } + false, passes.map { it.sweeping })
        assertTrue(passes.none { it.urgent })
        assertTrue(BrinkArchiveStore(context).snapshot().isEmpty())
    }
}
