package club.cred.brink

import android.app.Application
import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

class BrinkKeptPlayedPolicyTest {
    @Test fun finishingMovesAnEpisodeToTheEndAndKeepsTheNewestFifty() {
        assertEquals(listOf("a", "c", "b"), BrinkKeptPlayedPolicy.add(listOf("a", "b", "c"), listOf("b")))
        assertEquals(listOf("b", "a"), BrinkKeptPlayedPolicy.add(listOf("a", "b"), listOf("", "b", "a", "a")).let { BrinkKeptPlayedPolicy.add(it, listOf("a")) })
        val many = List(60) { "e$it" }
        val kept = BrinkKeptPlayedPolicy.add(emptyList(), many)
        assertEquals(BrinkKeptPlayedPolicy.MAX, kept.size)
        assertEquals("e10", kept.first()); assertEquals("e59", kept.last())
        assertEquals(kept, BrinkKeptPlayedPolicy.add(kept, emptyList()))
    }

    @Test fun earlierHidesRowsThatAreWaitingPlayingOrUnplayed() {
        val kept = listOf("a", "b", "c", "d")
        assertEquals(listOf("a"), BrinkKeptPlayedPolicy.visible(kept, pending = setOf("b"), currentId = "c", completed = setOf("a", "b", "c")))
        assertEquals(listOf("b", "d"), BrinkKeptPlayedPolicy.remove(kept, listOf("a", "c", "x")))
    }

    @Test fun restoreReplacesWithoutDuplicatesOrUnknownEpisodes() {
        assertEquals(listOf("a", "b"), BrinkKeptPlayedPolicy.restore(listOf("a", "a", "gone", "b", "a"), known = { it != "gone" }))
        assertEquals(listOf("x", "y"), BrinkKeptPlayedPolicy.decode(BrinkKeptPlayedPolicy.encode(listOf("x", "y"))))
        assertTrue(BrinkKeptPlayedPolicy.decode("not json").isEmpty())
        assertThrows(IllegalArgumentException::class.java) { BrinkKeptPlayedPolicy.validate(JSONArray().put(3)) }
    }

    @Test fun toolbarKeepsEveryActionOnceAndAtMostThreeOnTheBar() {
        val standard = BrinkUpNextToolbarLayout.Standard
        assertEquals(BrinkUpNextToolbarAction.entries.toSet(), (standard.shown + standard.more).toSet())
        assertEquals(listOf(BrinkUpNextToolbarAction.Download, BrinkUpNextToolbarAction.MoveToTop,
            BrinkUpNextToolbarAction.AddToPlaylist), standard.shown)
        val previous = BrinkUpNextToolbarLayout.decode("MoveToTop,Download", "")
        assertEquals(listOf(BrinkUpNextToolbarAction.MoveToTop, BrinkUpNextToolbarAction.Download), previous.shown)
        assertTrue(BrinkUpNextToolbarAction.AddToPlaylist in previous.more)
        val full = previous.moveToBar(BrinkUpNextToolbarAction.Like)
        assertEquals(3, full.shown.size)
        assertEquals(full, full.moveToBar(BrinkUpNextToolbarAction.Remove))
        val moved = full.moveToMore(BrinkUpNextToolbarAction.MoveToTop)
        assertEquals(BrinkUpNextToolbarAction.MoveToTop, moved.more.first())
        assertEquals(listOf(BrinkUpNextToolbarAction.Like, BrinkUpNextToolbarAction.Download), moved.moveShown(BrinkUpNextToolbarAction.Like, -1).shown)
        val messy = BrinkUpNextToolbarLayout.decode("Like,Like,Bogus,Archive,Remove,Download", "")
        assertEquals(listOf(BrinkUpNextToolbarAction.Like, BrinkUpNextToolbarAction.Archive, BrinkUpNextToolbarAction.Remove), messy.shown)
        assertEquals(BrinkUpNextToolbarAction.Download, messy.more.first())
        assertEquals(BrinkUpNextToolbarAction.entries.size, messy.shown.size + messy.more.size)
        assertEquals(standard, BrinkUpNextToolbarLayout.decode(null as String?, null))
    }

    @Test fun playbackSettingsBackupsCarryTheNewChoices() {
        val chosen = BrinkPlaybackSettings(keepPlayedInUpNext = true,
            upNextToolbar = BrinkUpNextToolbarLayout.Standard.moveToMore(BrinkUpNextToolbarAction.Download))
        assertEquals(chosen, BrinkPlaybackSettingsBackupCodec.decode(BrinkPlaybackSettingsBackupCodec.encode(chosen)))
        val older = BrinkPlaybackSettingsBackupCodec.decode(JSONObject().put("speed", 1.0))
        assertFalse(older.keepPlayedInUpNext)
        assertEquals(BrinkUpNextToolbarLayout.Standard, older.upNextToolbar)
    }

    @Test fun applyToAllClearsOnlyPlaybackOverrides() {
        val custom = BrinkShowPreferences(customPlayback = true, speed = 1.5f, skipSilence = true, trimMode = BrinkTrimMode.Medium,
            customSkipIntervals = true, skipBackSeconds = 10, priority = true, autoDownload = true, skipIntroSeconds = 20)
        val cleared = BrinkPlaybackOverrides.cleared(custom)
        assertFalse(BrinkPlaybackOverrides.differs(cleared))
        assertTrue(cleared.priority && cleared.autoDownload && cleared.skipIntroSeconds == 20)
        assertEquals(1, BrinkPlaybackOverrides.count(mapOf("a" to custom, "b" to BrinkShowPreferences(priority = true))))
        val factory = BrinkPlaybackOverrides.factory(BrinkPlaybackSettings(speed = 2f, skipBackSeconds = 10, keepPlayedInUpNext = true))
        assertEquals(1f, factory.speed); assertEquals(30, factory.skipBackSeconds); assertTrue(factory.keepPlayedInUpNext)
    }
}

/** The stored list: written only with the setting on, carried in backups, and replaced (not doubled) on restore. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkKeptPlayedStoreTest {
    private lateinit var context: Context
    private fun episode(id: String) = Episode(id, "show", "Episode $id", "Show", "About $id", "https://example.org/$id.mp3", 60, "", 0,
        feedUrl = "https://example.org/feed", guid = "guid-$id")
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        File(context.filesDir, "catalog-v2.json").delete()
    }
    @After fun tearDown() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db") }

    private fun setting(on: Boolean) = BrinkPlaybackSettingsStore(context).let { it.save(it.snapshot().copy(keepPlayedInUpNext = on)) }

    @Test fun recordsOnlyWithTheSettingOn() = runBlocking(Dispatchers.IO) {
        BrinkKeptPlayed.record(context, listOf("a"))
        assertTrue(BrinkKeptPlayed.ids(context).isEmpty())
        setting(true)
        BrinkKeptPlayed.record(context, listOf("a")); BrinkKeptPlayed.record(context, listOf("b", "a"))
        assertEquals(listOf("b", "a"), BrinkKeptPlayed.ids(context))
        BrinkKeptPlayed.remove(context, listOf("b"))
        assertEquals(listOf("a"), BrinkKeptPlayed.ids(context))
        BrinkKeptPlayed.clear(context)
        assertTrue(BrinkKeptPlayed.ids(context).isEmpty())
    }

    @Test fun backupRoundTripRestoresOnceAndSyncWithoutTheFieldKeepsTheList() = runBlocking(Dispatchers.IO) {
        BrinkCatalogStore.save(context, listOf(Show("show", "Show", "Publisher", "", "", 0,
            listOf(episode("a"), episode("b"), episode("c")), "https://example.org/feed")))
        check(BrinkStorage.preferences(context, "brink-native").edit().putStringSet("followed", setOf("show")).commit())
        setting(true)
        BrinkKeptPlayed.record(context, listOf("a", "b"))
        val document = BrinkBackupSnapshot.persisted(context).use { it.metadata }
        assertEquals(listOf("a", "b"), document.getJSONArray(BrinkKeptPlayed.FIELD).let { rows -> List(rows.length()) { rows.getString(it) } })
        BrinkKeptPlayedPolicy.validate(document.getJSONArray(BrinkKeptPlayed.FIELD))

        // Restoring the same backup twice, or over a list that already holds its rows, never doubles a row.
        BrinkKeptPlayed.record(context, listOf("c"))
        fun known(id: String) = BrinkCatalogStore.containsEpisode(context, id, excludeLocalFiles = false)
        repeat(2) { BrinkKeptPlayed.restore(context, document.optJSONArray(BrinkKeptPlayed.FIELD), replace = true, known = ::known) }
        assertEquals(listOf("a", "b"), BrinkKeptPlayed.ids(context))

        // A sync document from a build without the field leaves this phone's list; a file restore without it empties it.
        document.remove(BrinkKeptPlayed.FIELD)
        BrinkKeptPlayed.restore(context, document.optJSONArray(BrinkKeptPlayed.FIELD), replace = false, known = ::known)
        assertEquals(listOf("a", "b"), BrinkKeptPlayed.ids(context))
        BrinkKeptPlayed.restore(context, document.optJSONArray(BrinkKeptPlayed.FIELD), replace = true, known = ::known)
        assertTrue(BrinkKeptPlayed.ids(context).isEmpty())
    }
}
