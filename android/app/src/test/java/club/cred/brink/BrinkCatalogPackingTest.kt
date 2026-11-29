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
import java.io.File
import kotlin.random.Random

/** Episode bodies and previews are stored deflated; older text rows keep working. Real SQLite. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkCatalogPackingTest {
    private lateinit var context: Context
    @Before fun setUp() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        File(context.filesDir, "catalog-v2.json").delete()
    }
    @After fun tearDown() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db") }

    private fun episode(id: String, notes: String) = Episode(id, "show", "Episode $id 😀", "Show", "Plain description of $id. ".repeat(30),
        "https://cdn.example.com/audio/$id.mp3", 60, "Today", R.drawable.vergecast, notesHtml = notes,
        artworkUrl = "https://images.example.com/artwork/show/3000x3000/cover.jpg?version=1234567890", publishedAt = 1)
    private fun show(vararg episodes: Episode) = Show("show", "Show", "Publisher", "Technology", "About", R.drawable.vergecast,
        episodes.toList(), "https://example.com/feed")
    private fun types(): Map<String, String> = context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db ->
        db.rawQuery("SELECT name, typeof(value) FROM records WHERE name LIKE 'catalog-v3/episode/%' OR name LIKE 'catalog-v3/preview/%'", null).use { row ->
            buildMap { while (row.moveToNext()) put(row.getString(0), row.getString(1)) }
        }
    }

    @Test fun bodiesAndPreviewsAreStoredPackedAndReadBackExactly() {
        val notes = "<p>" + "Show notes with ünïcödé, emoji 🎙️ and a quote \" ".repeat(4000) + "</p>"
        BrinkCatalogStore.save(context, listOf(show(episode("a", notes), episode("b", "<p>short</p>"))))
        assertTrue("every body and preview is a blob", types().values.all { it == "blob" })
        BrinkStorage.closeForTests(); BrinkCatalogStore.clearMemory()
        val body = BrinkCatalogStore.episode(context, "a")!!
        assertEquals(notes, body.notesHtml)
        assertEquals("Episode a 😀", body.title)
        assertEquals(episode("a", notes).description, body.description)
        val preview = BrinkCatalogStore.show(context, "show")!!.episodes.first { it.id == "b" }
        assertEquals("Episode b 😀", preview.title)
        assertEquals(listOf("a", "b"), BrinkCatalogStore.show(context, "show")!!.episodes.map { it.id }.sorted())
    }

    @Test fun anUnchangedRewriteIsSkippedAndAChangedOneIsWritten() {
        BrinkCatalogStore.save(context, listOf(show(episode("a", "<p>notes</p>".repeat(50)))))
        val name = types().keys.first { it.startsWith("catalog-v3/episode/") }
        val stored = BrinkStorage.read(context, name)!!
        assertFalse(BrinkStorage.writeCatalogRecord(context, name, stored))
        assertTrue(BrinkStorage.writeCatalogRecord(context, name, stored.replace("notes", "edited")))
        assertTrue(BrinkStorage.read(context, name)!!.contains("edited"))
    }

    @Test fun textRowsFromBeforePackingStillReadAndArePackedWhenRewritten() {
        BrinkCatalogStore.save(context, listOf(show(episode("a", "<p>notes</p>".repeat(50)))))
        val name = types().keys.first { it.startsWith("catalog-v3/episode/") }
        val text = BrinkStorage.read(context, name)!!
        context.openOrCreateDatabase("brink-library.db", Context.MODE_PRIVATE, null).use { db ->
            db.execSQL("UPDATE records SET value = ? WHERE name = ?", arrayOf(text, name))
        }
        assertEquals("text", types()[name])
        BrinkCatalogStore.clearMemory()
        assertEquals(text, BrinkStorage.read(context, name))
        assertEquals("<p>notes</p>".repeat(50), BrinkCatalogStore.episode(context, "a")!!.notesHtml)
        assertTrue("a text row never equals its packed form", BrinkStorage.writeCatalogRecord(context, name, text))
        assertEquals("blob", types()[name])
        assertEquals(text, BrinkStorage.read(context, name))
    }

    @Test fun incompressibleAndOversizedRowsStayText() {
        val random = Random(7)
        val noise = buildString { repeat(1_200_000) { append(('!' + random.nextInt(90))) } }
        BrinkCatalogStore.save(context, listOf(show(episode("noise", noise))))
        val name = types().keys.first { it.startsWith("catalog-v3/episode/") }
        assertEquals("text", types()[name])
        assertEquals(noise, BrinkCatalogStore.episode(context, "noise")!!.notesHtml)
    }
}
