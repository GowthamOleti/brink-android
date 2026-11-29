package club.cred.brink

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.net.HttpURLConnection
import java.net.URL

/** Shows refresh several at a time; another show's commit must not fail a refresh that is reading its feed. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkParallelRefreshTest {
    private lateinit var context: Context
    @Before fun prepare() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-feed-validators").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
        context.filesDir.resolve("catalog-v2.json").delete()
    }
    @After fun finish() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db") }

    private fun episode(show: String, id: String) = Episode(id, show, "Episode $id", "Show", "", "https://example.org/$id.mp3", 60, "", 0,
        feedUrl = "https://example.org/$show", guid = "guid-$id")
    private fun show(id: String, vararg episodes: String) = Show(id, "Show $id", "Publisher", "", "", 0,
        episodes.map { episode(id, it) }, "https://example.org/$id")
    private val feed = """<rss><channel><title>Updated show</title>
        <item><title>New title</title><guid>guid-saved</guid><enclosure url="https://example.org/saved.mp3"/></item>
        <item><title>Fresh</title><guid>guid-fresh</guid><enclosure url="https://example.org/fresh.mp3"/></item>
        </channel></rss>"""

    @Test fun anotherShowCommittingWhileTheFeedIsReadDoesNotFailTheRefresh() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show("show", "saved"), show("other", "o1")))
        val before = BrinkStorage.playbackRevision().library
        val refreshed = BrinkRepository(context).refreshCatalogShow("show") { url ->
            Connection(url, feed) { BrinkCatalogStore.upsertShow(context, show("other", "o1", "o2")) }
        }
        assertNotNull(refreshed)
        assertTrue("the other show committed mid-refresh", BrinkStorage.playbackRevision().library > before + 1)
        assertEquals(2, BrinkCatalogStore.show(context, "show")!!.episodes.size)
        assertEquals("New title", BrinkCatalogStore.preview(context, "saved")?.title)
        assertTrue(BrinkCatalogStore.containsEpisode(context, "o2"))
    }

    @Test fun thisShowChangingWhileItsFeedIsReadStillStopsTheRefresh() {
        BrinkCatalogStore.save(context, listOf(show("show", "saved"), show("other", "o1")))
        assertThrows(IllegalStateException::class.java) {
            runBlocking {
                BrinkRepository(context).refreshCatalogShow("show") { url ->
                    Connection(url, feed) { BrinkCatalogStore.upsertShow(context, show("show", "saved", "edited"), retainOlder = false) }
                }
            }
        }
        assertEquals("Episode saved", BrinkCatalogStore.preview(context, "saved")?.title)
    }

    @Test fun everyShowInALargeLibraryKeepsItsValidatorAcrossARefreshOfAllOfThem() = runBlocking {
        val ids = List(300) { "s$it" }
        BrinkCatalogStore.save(context, ids.map { show(it, "$it-1") })
        val repository = BrinkRepository(context)
        fun feedFor(id: String) = """<rss><channel><title>Show $id</title><item><title>One</title><guid>guid-$id-1</guid>
            <enclosure url="https://example.org/$id-1.mp3"/></item></channel></rss>"""
        for (id in ids) repository.refreshCatalogShow(id) { url -> Conditional(url, 200, feedFor(id), "\"etag-$id\"") }
        val second = ArrayList<Conditional>()
        for (id in ids) repository.refreshCatalogShow(id) { url -> Conditional(url, 304, "", "\"etag-$id\"").also(second::add) }
        assertEquals("every show asked conditionally", ids.map { "\"etag-$it\"" }, second.map { it.getRequestProperty("If-None-Match") })
    }

    private class Conditional(target: String, private val status: Int, body: String, private val etag: String) : HttpURLConnection(URL(target)) {
        private val bytes = body.toByteArray(Charsets.UTF_8)
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream() = ByteArrayInputStream(bytes)
        override fun getHeaderField(name: String?): String? = when (name?.lowercase()) {
            "etag" -> etag
            "content-type" -> "application/rss+xml; charset=UTF-8"
            "content-length" -> bytes.size.toString()
            else -> null
        }
    }

    /** Serves [body]; [whileReading] runs as the response is opened, like another show committing on its own thread. */
    private class Connection(target: String, body: String, private val whileReading: () -> Unit) : HttpURLConnection(URL(target)) {
        private val bytes = body.toByteArray(Charsets.UTF_8)
        private var ran = false
        override fun connect() = Unit
        override fun disconnect() = Unit
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getInputStream(): ByteArrayInputStream {
            if (!ran) { ran = true; whileReading() }
            return ByteArrayInputStream(bytes)
        }
        override fun getHeaderField(name: String?): String? = when (name?.lowercase()) {
            "etag" -> "\"feed\""
            "content-type" -> "application/rss+xml; charset=UTF-8"
            "content-length" -> bytes.size.toString()
            else -> null
        }
    }
}
