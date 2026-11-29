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
import java.io.File

/** One followed or refreshed show is written without a pass over the rest of the catalogue. Real SQLite. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkCatalogSingleShowTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        File(context.filesDir, "catalog-v2.json").delete()
        BrinkCatalogStore.singleShowUpdates = true
    }
    @After fun tearDown() {
        BrinkCatalogStore.singleShowUpdates = true
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }

    private fun episode(show: String, id: String, published: Long = 0) = Episode(id, show, "Episode $id", "Show $show",
        "description-".repeat(40), "https://example.com/$id.mp3", 60, "Today", R.drawable.vergecast,
        notesHtml = "<p>notes for $id</p>", publishedAt = published)
    private fun show(id: String, vararg episodes: String, title: String = "Show $id") =
        Show(id, title, "Publisher", "Technology", "About", R.drawable.vergecast,
            episodes.mapIndexed { at, episodeId -> episode(id, episodeId, published = at + 1L) }, "https://example.com/$id/feed")

    private fun <T> query(sql: String, read: (android.database.Cursor) -> T): T =
        context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db -> db.rawQuery(sql, null).use(read) }
    private fun rows(): Map<String, String> = query("SELECT name, CASE WHEN typeof(value) = 'blob' THEN hex(value) ELSE value END FROM records WHERE name LIKE 'catalog-v3/%'") { row ->
        buildMap { while (row.moveToNext()) put(row.getString(0), row.getString(1)) }
    }
    private fun slotOf(showTitle: String): String = query("SELECT value FROM records WHERE name LIKE 'catalog-v3/show/%'") { row ->
        generateSequence { if (row.moveToNext()) JSONObject(row.getString(0)) else null }
            .first { it.getJSONObject("header").getString("title") == showTitle }.getString("slot")
    }
    /** A full replacement that keeps every show deletes exactly the rows nothing reaches. */
    private fun assertNoGarbage() {
        val before = rows().keys
        BrinkStorage.transaction(context) {
            BrinkCatalogStore.replace(context) { writer -> BrinkCatalogStore.showIds(context).forEach { writer.keepShow(it) } }
        }
        assertEquals("a full sweep found rows the one-show write left behind", before, rows().keys)
    }

    @Test fun refreshingOneShowLeavesTheOtherShowsUntouchedAndLeavesNothingBehind() {
        BrinkCatalogStore.save(context, listOf(show("a", "a1", "a2"), show("b", "b1", "b2"), show("c", "c1", "c2")))
        val slotB = slotOf("Show b")
        val others = rows().filterKeys { "/$slotB/" !in it && !it.endsWith("/root") && "/index/" !in it && "/show/" !in it }
        val passes = BrinkCatalogStore.fullReplacements
        BrinkCatalogStore.upsertShow(context, show("b", "b2", "b3"))
        assertEquals("one show refreshed without a catalogue pass", passes, BrinkCatalogStore.fullReplacements)
        val after = rows()
        others.forEach { (name, value) -> assertEquals(name, value, after[name]) }
        assertEquals(listOf("b1", "b2", "b3"), BrinkCatalogStore.show(context, "b")!!.episodes.map { it.id }.sorted())
        assertEquals("<p>notes for b1</p>", BrinkCatalogStore.episode(context, "b1")!!.notesHtml)
        assertEquals("<p>notes for a2</p>", BrinkCatalogStore.episode(context, "a2")!!.notesHtml)
        assertEquals(listOf("a", "b", "c"), BrinkCatalogStore.showIds(context))
        assertNoGarbage()
    }

    @Test fun followingANewShowAppendsItAndPublishesANewGeneration() {
        BrinkCatalogStore.save(context, listOf(show("a", "a1"), show("b", "b1")))
        val root = BrinkStorage.read(context, "catalog-v3/root")
        val passes = BrinkCatalogStore.fullReplacements
        BrinkCatalogStore.upsertShow(context, show("d", "d1", "d2"))
        assertEquals(passes, BrinkCatalogStore.fullReplacements)
        assertEquals(listOf("a", "b", "d"), BrinkCatalogStore.showIds(context))
        assertNotEquals(root, BrinkStorage.read(context, "catalog-v3/root"))
        assertEquals(3, JSONObject(BrinkStorage.read(context, "catalog-v3/root")!!).getInt("showCount"))
        assertTrue(BrinkCatalogStore.containsEpisode(context, "d2"))
        assertEquals(listOf("a", "b", "d"), BrinkCatalogStore.load(context)!!.map { it.id })
        assertNoGarbage()
    }

    @Test fun aShowListLongerThanOnePageGrowsOnItsLastPage() {
        BrinkCatalogStore.save(context, List(130) { show("s$it", "e$it") })
        BrinkCatalogStore.upsertShow(context, show("new", "n1"))
        assertEquals(List(130) { "s$it" } + "new", BrinkCatalogStore.showIds(context))
        BrinkStorage.closeForTests(); BrinkCatalogStore.clearMemory()
        assertEquals(131, BrinkCatalogStore.showIds(context).size)
        assertNoGarbage()
    }

    @Test fun aHeaderOnlyRefreshKeepsEpisodesAndAnUnchangedOneWritesNothing() {
        BrinkCatalogStore.save(context, listOf(show("a", "a1", "a2"), show("b", "b1")))
        BrinkCatalogStore.upsertShow(context, show("a", title = "Renamed"))
        assertEquals("Renamed", BrinkCatalogStore.show(context, "a")!!.title)
        assertEquals(listOf("a1", "a2"), BrinkCatalogStore.show(context, "a")!!.episodes.map { it.id }.sorted())
        val same = show("a", "a1", "a2", title = "Renamed")
        BrinkCatalogStore.upsertShow(context, same)
        val root = BrinkStorage.read(context, "catalog-v3/root")
        val before = rows()
        BrinkCatalogStore.upsertShow(context, same)
        assertEquals("an identical refresh keeps the catalogue generation", root, BrinkStorage.read(context, "catalog-v3/root"))
        assertEquals(before, rows())
        assertNoGarbage()
    }

    @Test fun matchesTheFullReplacementForTheSameRefreshes() {
        fun run(single: Boolean): List<Pair<String, List<String>>> {
            BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db"); BrinkCatalogStore.clearMemory()
            BrinkCatalogStore.singleShowUpdates = single
            BrinkCatalogStore.save(context, listOf(show("a", "a1"), show("b", "b1", "b2")))
            BrinkCatalogStore.upsertShow(context, show("b", "b3"))
            BrinkCatalogStore.upsertShow(context, show("c", "c1", "c2"))
            BrinkCatalogStore.upsertShow(context, show("a", "a1", "a4", title = "A renamed"))
            BrinkCatalogStore.upsertShow(context, show("b", title = "B header"))
            val shows = BrinkCatalogStore.load(context)!!
            val result = shows.map { s -> "${s.id}:${s.title}" to s.episodes.map { e -> e.id + "=" + BrinkCatalogStore.episode(context, e.id)!!.notesHtml }.sorted() }
            return result.also { assertNoGarbage() }
        }
        val full = run(single = false)
        val single = run(single = true)
        assertEquals(full, single)
    }

    @Test fun anUnsealedShowFallsBackToTheFullPassAndStaysCorrect() {
        BrinkCatalogStore.save(context, listOf(show("a", "a1"), show("b", "b1")))
        context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { it.execSQL("DELETE FROM catalog_member_versions") }
        val passes = BrinkCatalogStore.fullReplacements
        BrinkCatalogStore.upsertShow(context, show("b", "b2"))
        assertEquals(passes + 1, BrinkCatalogStore.fullReplacements)
        assertEquals(listOf("b1", "b2"), BrinkCatalogStore.show(context, "b")!!.episodes.map { it.id }.sorted())
        assertNoGarbage()
    }

    @Test fun aRowTheShowDroppedGoesButAnIndexAnotherShowClaimsStays() {
        BrinkCatalogStore.save(context, listOf(show("a", "shared", "a1"), show("b", "shared")))
        val slotA = slotOf("Show a")
        val ownRow = rows().keys.first { it.startsWith("catalog-v3/episode/$slotA/") }
        val sharedIndex = query("SELECT name FROM catalog_members WHERE name LIKE 'catalog-v3/index/%' GROUP BY name HAVING count(*) > 1") { row ->
            check(row.moveToFirst()); row.getString(0)
        }
        // Set the slot's members aside, drop two of them as a rewrite would, then sweep only that slot.
        BrinkStorage.transaction(context) { BrinkStorage.beginCatalogSlotUpdate(context, slotA) }
        context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("DELETE FROM catalog_members WHERE slot = ? AND name IN (?, ?)", arrayOf(slotA, ownRow, sharedIndex))
        }
        BrinkStorage.transaction(context) { BrinkStorage.collectCatalogSlotGarbage(context, slotA) }
        assertFalse(BrinkStorage.hasRecord(context, ownRow))
        assertTrue("still listed by show b", BrinkStorage.hasRecord(context, sharedIndex))
    }
}
