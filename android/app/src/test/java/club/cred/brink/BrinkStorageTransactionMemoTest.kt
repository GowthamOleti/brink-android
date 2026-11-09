package club.cred.brink

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Per-transaction decoded documents must stay exactly as visible as the old re-read-every-getter path. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkStorageTransactionMemoTest {
    private lateinit var context: Context

    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }

    @After fun tearDown() {
        BrinkStorage.closeForTests()
        context.deleteDatabase("brink-library.db")
    }

    @Test fun transactionSeesItsOwnWritesAndRollbackRestoresCommittedValues() {
        val prefs = BrinkStorage.preferences(context, "memo-test")
        assertTrue(prefs.edit().putString("a", "1").putInt("n", 1).commit())
        runCatching {
            BrinkStorage.transaction(context) {
                assertEquals("1", prefs.getString("a", null))
                assertTrue(prefs.edit().putString("a", "2").remove("n").commit())
                assertEquals("2", prefs.getString("a", null))
                assertFalse(prefs.contains("n"))
                error("roll back")
            }
        }
        assertEquals("1", prefs.getString("a", null))
        assertEquals(1, prefs.getInt("n", 0))
        BrinkStorage.transaction(context) { assertEquals("1", prefs.getString("a", null)); assertEquals(1, prefs.getInt("n", 0)) }
    }

    @Test fun committedValuesAreDurableAcrossReopen() {
        val prefs = BrinkStorage.preferences(context, "memo-test")
        BrinkStorage.transaction(context) {
            assertTrue(prefs.edit().putString("a", "x").putStringSet("s", mutableSetOf("1", "2")).commit())
            assertTrue(prefs.edit().putLong("l", 5).commit())
        }
        assertEquals(setOf("1", "2"), prefs.getStringSet("s", null))
        BrinkStorage.closeForTests()
        val reopened = BrinkStorage.preferences(context, "memo-test")
        assertEquals("x", reopened.getString("a", null))
        assertEquals(setOf("1", "2"), reopened.getStringSet("s", null))
        assertEquals(5L, reopened.getLong("l", 0))
    }

    @Test fun onlyChangedKeysNotifyAndUnchangedCommitsDoNotWrite() {
        val prefs = BrinkStorage.preferences(context, "brink-progress")
        assertTrue(prefs.edit().putString("history", "[]").putLong("revision", 1).putInt("typed", 1).commit())
        shadowOf(Looper.getMainLooper()).idle()
        val seen = mutableListOf<String?>()
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> seen.add(key) }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        val before = BrinkStorage.playbackRevision().progress
        assertTrue(prefs.edit().putString("history", "[]").putLong("revision", 1).commit())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before, BrinkStorage.playbackRevision().progress)
        assertTrue(seen.isEmpty())
        // Same number, different stored type, is still a change.
        assertTrue(prefs.edit().putLong("revision", 2).putLong("typed", 1).commit())
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(before + 1, BrinkStorage.playbackRevision().progress)
        assertEquals(setOf("revision", "typed"), seen.toSet())
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    @Test fun progressSnapshotCacheNeverServesStaleContent() {
        val progress = BrinkProgress(context)
        progress.record("a", 1_000, 1_000)
        val first = progress.snapshot()
        assertSame(first, progress.snapshot())
        assertSame(first, BrinkProgress(context).snapshot())
        progress.record("a", 3_000, 2_000)
        val second = BrinkProgress(context).snapshot()
        assertEquals(3_000, second.resumes.getValue("a").positionMs)
        assertEquals(3_000, second.totalMs)
        progress.markCompleted("a", true)
        assertTrue("a" in progress.snapshot().completed)
        BrinkStorage.closeForTests()
        val reopened = BrinkProgress(context).snapshot()
        assertEquals(3_000, reopened.resumes.getValue("a").positionMs)
        assertTrue("a" in reopened.completed)
    }

    @Test fun deferralOnlyHoldsAPositionMoveOfTheLeadingPlayingEntry() {
        val a = ListeningEntry("a", 1_000, 1_000, 10)
        val b = ListeningEntry("b", 5_000, 5_000, 5)
        val shown = ListeningSnapshot(listOf(a, b), setOf("c"), 6_000)
        val moved = shown.copy(history = listOf(a.copy(positionMs = 3_000, lastPlayedAt = 12), b), totalMs = 8_000,
            resumes = mapOf("a" to a.copy(positionMs = 3_000, lastPlayedAt = 12), "b" to b))
        fun defer(next: ListeningSnapshot, playing: String = "a", base: ListeningSnapshot = shown) =
            BrinkProgressDeferral.onlyPlayingEntryMoved(base.history, base.resumes, base.completed, next, playing)
        assertTrue(defer(moved))
        assertFalse(defer(moved.copy(completed = setOf("c", "a"))))
        assertFalse(defer(moved.copy(resumes = moved.resumes + ("b" to b.copy(positionMs = 1)))))
        assertFalse(defer(moved.copy(resumes = moved.resumes + ("d" to b.copy(episodeId = "d")))))
        assertFalse(defer(moved, playing = "b"))
        // A newly started or newly resumed episode must reach history/in-progress lists immediately.
        val fresh = ListeningSnapshot(listOf(b), emptySet(), 5_000)
        assertFalse(defer(BrinkProgressPolicy.record(fresh, "a", 1_000, 1_000, false, 20), base = fresh))
        val behind = ListeningSnapshot(listOf(b, a), emptySet(), 6_000)
        assertFalse(defer(BrinkProgressPolicy.record(behind, "a", 2_000, 1_000, false, 20), base = behind))
    }
}
