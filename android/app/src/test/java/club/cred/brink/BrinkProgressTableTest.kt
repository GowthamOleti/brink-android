package club.cred.brink

import android.app.Application
import android.content.Context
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

/** Progress rows must be indistinguishable from the old JSON store, across migration, downgrade and recovery. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkProgressTableTest {
    private lateinit var context: Context
    private val doc get() = BrinkStorage.preferences(context, "brink-progress")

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

    private fun entry(id: String, position: Long, at: Long) = JSONObject().put("id", id).put("position", position).put("listened", position).put("at", at)
    private fun reopen() { BrinkStorage.closeForTests() }

    @Test fun legacyDocumentMigratesIntoRowsAndKeepsAMirror() {
        assertTrue(doc.edit().putString("history", JSONArray().put(entry("a", 5_000, 2)).put(entry("b", 1_000, 1)).toString())
            .putString("resumes", JSONArray().put(entry("a", 5_000, 2)).put(entry("b", 1_000, 1)).put(entry("c", 9_000, 0)).toString())
            .putStringSet("completed", mutableSetOf("z")).putLong("total", 6_000).putLong("revision", 7).commit())
        val migrated = BrinkProgress(context).snapshot()
        assertEquals(listOf("a", "b"), migrated.history.map { it.episodeId })
        assertEquals(setOf("a", "b", "c"), migrated.resumes.keys)
        assertEquals(setOf("z"), migrated.completed)
        assertEquals(6_000, migrated.totalMs)
        assertEquals(doc.getLong("revision", -1), doc.getLong("tables", -2))
        assertTrue(doc.getLong("revision", 0) > 7)
        reopen()
        assertEquals(migrated, BrinkProgress(context).snapshot())
    }

    @Test fun checkpointsWriteRowsOnlyAndSurviveReopen() {
        val progress = BrinkProgress(context)
        progress.record("a", 1_000, 1_000)
        val mirrored = doc.getString("history", null)
        val docRevision = doc.getLong("revision", -1)
        progress.record("a", 3_000, 2_000, checkpoint = true)
        progress.record("a", 5_000, 2_000, checkpoint = true)
        // Same episode, same completed set, inside the mirror interval: the document is untouched.
        assertEquals(mirrored, doc.getString("history", null))
        assertEquals(docRevision, doc.getLong("revision", -1))
        assertEquals(5_000, progress.snapshot().resumes.getValue("a").positionMs)
        reopen()
        val reopened = BrinkProgress(context).snapshot()
        assertEquals(5_000, reopened.resumes.getValue("a").positionMs)
        assertEquals(5_000, reopened.totalMs)
        assertEquals(listOf("a"), reopened.history.map { it.episodeId })
    }

    @Test fun nonCheckpointWritesAndNewEpisodesRefreshTheMirror() {
        val progress = BrinkProgress(context)
        progress.record("a", 1_000, 1_000)
        progress.record("b", 2_000, 1_000, checkpoint = true)
        assertTrue(doc.getString("history", "")!!.contains("\"b\""))
        progress.markCompleted("a", true)
        assertTrue("a" in doc.getStringSet("completed", emptySet())!!)
        val mirror = BrinkProgressPolicy.decode(JSONObject().put("history", JSONArray(doc.getString("history", "[]")))
            .put("resumes", JSONArray(doc.getString("resumes", "[]"))).put("completed", JSONArray(doc.getStringSet("completed", emptySet())!!.toList()))
            .put("total", doc.getLong("total", 0)))
        assertEquals(progress.snapshot(), mirror)
    }

    @Test fun markingAnEpisodeUnplayedKeepsItsPlaceInHistory() {
        val progress = BrinkProgress(context)
        progress.record("a", 1_000, 1_000, completed = true)
        progress.markCompleted("a", true)
        progress.record("b", 2_000, 1_000)
        progress.markCompleted("a", false)
        val after = progress.snapshot()
        assertFalse("a" in after.completed)
        assertEquals("a status edit is not a new listen", listOf("b", "a"), after.history.map { it.episodeId })
        assertEquals(0L, after.resumes["a"]?.positionMs ?: 0L)
    }

    @Test fun anOlderBuildEditingTheDocumentIsImportedOnUpgrade() {
        val progress = BrinkProgress(context)
        progress.record("a", 1_000, 1_000)
        // A build without tables keeps unknown keys and bumps the revision as it always did.
        val revision = doc.getLong("revision", 0)
        assertTrue(doc.edit().putString("history", JSONArray().put(entry("old", 7_000, 9)).toString())
            .putString("resumes", JSONArray().put(entry("old", 7_000, 9)).toString()).putLong("revision", revision + 1).commit())
        reopen()
        val upgraded = BrinkProgress(context).snapshot()
        assertEquals(listOf("old"), upgraded.history.map { it.episodeId })
        assertEquals(setOf("old"), upgraded.resumes.keys)
    }

    @Test fun historyStaysBoundedWhileResumePointsAreKept() {
        val progress = BrinkProgress(context)
        repeat(BrinkProgressPolicy.HISTORY_LIMIT + 20) { progress.record("e$it", 1_000L + it, 10, checkpoint = true) }
        progress.record("e3", 99_000, 10, checkpoint = true)
        val snapshot = progress.snapshot()
        reopen()
        val reopened = BrinkProgress(context).snapshot()
        assertEquals(snapshot, reopened)
        assertEquals(BrinkProgressPolicy.HISTORY_LIMIT, reopened.history.size)
        assertEquals("e3", reopened.history.first().episodeId)
        assertEquals(BrinkProgressPolicy.HISTORY_LIMIT + 20, reopened.resumes.size)
        progress.clearHistory()
        reopen()
        assertTrue(BrinkProgress(context).snapshot().history.isEmpty())
        assertEquals(BrinkProgressPolicy.HISTORY_LIMIT + 20, BrinkProgress(context).snapshot().resumes.size)
    }

    @Test fun removingOneListenKeepsResumeCompletionAndTotalsAcrossRestart() {
        val progress = BrinkProgress(context)
        progress.record("accidental", 300, 300, completed = true)
        progress.record("keep", 1_000, 1_000)
        val before = progress.snapshot()
        progress.removeFromHistory("accidental")
        val revision = progress.revision()
        progress.removeFromHistory("not-there")
        assertEquals(revision, progress.revision())
        assertFalse(doc.getString("history", "").orEmpty().contains("accidental"))
        reopen()
        val updated = BrinkProgress(context)
        assertEquals(before.copy(history = before.history.filterNot { it.episodeId == "accidental" }), updated.snapshot())
        updated.record("accidental", 100, 100)
        assertEquals(listOf("accidental", "keep"), updated.snapshot().history.map { it.episodeId })
    }

    @Test fun rollbackLeavesRowsAndCacheUnchanged() {
        val progress = BrinkProgress(context)
        progress.record("a", 1_000, 1_000)
        val before = progress.snapshot()
        runCatching { BrinkStorage.transaction(context) { progress.record("a", 8_000, 1_000, checkpoint = true); error("roll back") } }
        assertEquals(before, progress.snapshot())
        reopen()
        assertEquals(before, BrinkProgress(context).snapshot())
    }

    @Test fun restoreReplacesRowsAndRecoveryPointSwapsThem() {
        val progress = BrinkProgress(context)
        progress.record("mine", 4_000, 4_000)
        val mine = progress.snapshot()
        BrinkStorage.saveRecoveryPoint(context)
        val backup = JSONObject().put("history", JSONArray().put(entry("theirs", 2_000, 5))).put("completed", JSONArray().put("done")).put("total", 2_000)
        BrinkStorage.restore(context) { progress.restore(backup) }
        assertEquals(setOf("theirs"), progress.snapshot().resumes.keys)
        assertEquals(setOf("done"), progress.snapshot().completed)
        BrinkStorage.recoverPreviousLibrary(context)
        assertEquals(mine, BrinkProgress(context).snapshot())
        reopen()
        assertEquals(mine, BrinkProgress(context).snapshot())
    }

    @Test fun removingAResumeSurvivesReloadAndKeepsListeningHistory() {
        val progress = BrinkProgress(context)
        progress.record("unfinished", 40_000, 12_000)
        progress.record("other", 20_000, 20_000)
        val before = progress.snapshot()
        progress.forgetPosition("unfinished")
        reopen()
        val after = BrinkProgress(context).snapshot()
        assertEquals(0L, BrinkProgressPolicy.position(after, "unfinished"))
        assertEquals(before.totalMs, after.totalMs)
        assertEquals(before.completed, after.completed)
        assertEquals(before.resumes["other"], after.resumes["other"])
        assertEquals(before.history.map { it.episodeId }, after.history.map { it.episodeId })
        assertEquals(before.resumes["unfinished"]?.listenedMs, after.resumes["unfinished"]?.listenedMs)
    }

    @Test fun exportMatchesTheOldDocumentShape() {
        val progress = BrinkProgress(context)
        progress.record("a", 1_000, 1_000)
        progress.markCompleted("b", true)
        val exported = progress.export()
        assertEquals(progress.snapshot(), BrinkProgressPolicy.decode(exported))
        assertEquals(setOf("a"), progress.inProgress())
        assertTrue(progress.inProgress(setOf("x")).isEmpty())
    }
}
