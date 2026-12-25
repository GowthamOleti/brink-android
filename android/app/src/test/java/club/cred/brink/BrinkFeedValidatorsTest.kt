package club.cred.brink

import android.app.Application
import android.content.Context
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** A library refresh of an unchanged feed must revalidate instead of downloading the feed again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkFeedValidatorsTest {
    private lateinit var context: Context
    private val feed = "https://example.org/feed"
    private val modified = "Fri, 27 Nov 2026 02:02:10 GMT"
    private fun show(genres: List<String> = emptyList()) = Show("show", "Show", "Publisher", "", "", 0,
        listOf(Episode("saved", "show", "Saved", "Show", "", "https://example.org/saved.mp3", 60, "", 0,
            feedUrl = feed, guid = "guid-saved")), feed, genres = genres)
    private fun xml(title: String = "Show", category: String = "") = """<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel>
        <title>$title</title>${if (category.isEmpty()) "" else """<itunes:category text="$category"/>"""}
        <item><title>Saved</title><guid>guid-saved</guid><enclosure url="https://example.org/saved.mp3"/></item>
        </channel></rss>"""
    private val fullValidators get() = BrinkStorage.preferences(context, "brink-full-feed-validators")
    private val fullKey = BrinkFeedParser.stableId("show|$feed")

    @Before fun prepare() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        context.getSharedPreferences("brink-feed-validators", Context.MODE_PRIVATE).edit().clear().commit()
        context.filesDir.resolve("catalog-v2.json").delete()
    }
    @After fun finish() { BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db") }

    @Test fun normalizingAFeedPreservesEncodedPathAndQueryDelimiters() {
        val repository = BrinkRepository(context)
        assertEquals("https://example.org/folder%2Fpart?token=one%26two%3Dthree",
            repository.normalizedFeedUrl("http://example.org:80/folder%2Fpart?token=one%26two%3Dthree#fragment"))
    }

    @Test fun apacheCompressedTagIsSentWithItsUncompressedTag() {
        assertEquals("\"18fb6-65f9d6fdec62e-gzip\", \"18fb6-65f9d6fdec62e\"", BrinkFeedValidators.ifNoneMatch("\"18fb6-65f9d6fdec62e-gzip\""))
        assertEquals("W/\"abc-gzip\", W/\"abc\"", BrinkFeedValidators.ifNoneMatch("W/\"abc-gzip\""))
        assertEquals("W/\"e1c79547c6ade26c\"", BrinkFeedValidators.ifNoneMatch(" W/\"e1c79547c6ade26c\" "))
        assertEquals("\"-gzip\"", BrinkFeedValidators.ifNoneMatch("\"-gzip\""))
        assertNull(BrinkFeedValidators.ifNoneMatch(""))
        assertNull(BrinkFeedValidators.ifNoneMatch(null))
    }

    @Test fun repeatedTagUsesWeakComparison() {
        assertTrue(BrinkFeedValidators.sameEntity("W/\"34a5ce-Xowq\"", "W/\"34a5ce-Xowq\""))
        assertTrue(BrinkFeedValidators.sameEntity("\"34a5ce-Xowq\"", "W/\"34a5ce-Xowq\""))
        assertFalse(BrinkFeedValidators.sameEntity("W/\"34a5ce-Xowq\"", "W/\"34a5cf-Yoqa\""))
        assertFalse(BrinkFeedValidators.sameEntity("", ""))
        assertFalse(BrinkFeedValidators.sameEntity("W/\"34a5ce-Xowq\"", null))
        assertFalse(BrinkFeedValidators.sameEntity("unquoted", "unquoted"))
    }

    @Test fun syncedQueueRowRecoversPublisherSummaryUnderSavedId() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show()))
        val body = xml().replace("</item>", """<description><![CDATA[<p></p>]]></description>
            <itunes:summary>Saved &amp; restored</itunes:summary></item>""")
        BrinkRepository(context).refreshCatalogShow("show") { Connection(it, 200, body) }
        val preview = requireNotNull(BrinkCatalogStore.preview(context, "saved"))
        assertEquals("Saved & restored", preview.description)
        assertEquals("", preview.notesHtml)
    }

    @Test fun notesOnlyQueueRowsGetBoundedPlainTextOffline() {
        val row = show().episodes.single().copy(notesHtml = "<p>Notes &amp; more " + "x".repeat(700) + "</p>")
        BrinkCatalogStore.save(context, listOf(show().copy(episodes = listOf(row))))
        val preview = requireNotNull(BrinkCatalogStore.preview(context, "saved"))
        assertTrue(preview.description.startsWith("Notes & more"))
        assertEquals(500, preview.description.length)
        assertEquals("", preview.notesHtml)
        assertEquals(preview.description, BrinkCatalogCodec.uiEpisode(row).description)
    }

    @Test fun sparseFeedRefreshKeepsFullSavedDescription() = runBlocking {
        val text = "Saved description ".repeat(60)
        val row = show().episodes.single().copy(description = text, notesHtml = "<p>$text</p>")
        BrinkCatalogStore.save(context, listOf(show().copy(episodes = listOf(row))))
        BrinkRepository(context).refreshCatalogShow("show") { Connection(it, 200, xml()) }
        assertEquals(text, BrinkCatalogStore.episode(context, "saved")?.description)
        assertEquals(row.notesHtml, BrinkCatalogStore.episode(context, "saved")?.notesHtml)
        assertEquals(text.take(500), BrinkCatalogStore.preview(context, "saved")?.description)
    }

    /** Mirrors BrinkViewModel.refreshLibrary, which calls refreshCatalogShow once per followed show. */
    @Test fun secondLibraryRefreshOfAnUnchangedFeedSendsValidatorsAndAccepts304() = runBlocking {
        for (category in listOf("", "Technology")) {
            prepare()
            BrinkCatalogStore.save(context, listOf(show()))
            val repository = BrinkRepository(context)
            val cdn = "https://cdn.example.org/feed.xml"
            val calls = ArrayList<Connection>()
            fun respond(status: Int, body: String = "") = { target: String ->
                (if (target == feed) Connection(target, 301, headers = mapOf("location" to cdn))
                else Connection(target, status, body, mapOf("etag" to "\"v1\"", "last-modified" to modified))).also(calls::add)
            }
            assertNotNull(repository.refreshCatalogShow("show", openConnection = respond(200, xml(category = category))))
            assertTrue(calls.all { it.getRequestProperty("If-None-Match") == null })
            assertEquals(category.isEmpty(), BrinkCatalogStore.header(context, "show").optJSONArray("genres") == null)
            val revision = BrinkStorage.playbackRevision().library

            repeat(2) {
                calls.clear()
                assertNull(repository.refreshCatalogShow("show", openConnection = respond(304)))
                assertEquals(listOf(feed, cdn), calls.map { it.url.toString() })
                calls.forEach { connection ->
                    assertEquals("\"v1\"", connection.getRequestProperty("If-None-Match"))
                    assertEquals(modified, connection.getRequestProperty("If-Modified-Since"))
                    assertTrue(connection.disconnected)
                }
                assertFalse(calls.last().bodyRead)
            }
            assertEquals(revision, BrinkStorage.playbackRevision().library)
            val saved = JSONObject(requireNotNull(fullValidators.getString(fullKey, null)))
            assertEquals(BrinkCatalogStore.showEpisodeVersion(context, "show"), saved.getString("idVersion"))
        }
    }

    /** Validators saved before genre parsing are dropped exactly once, so the backfill still happens. */
    @Test fun validatorFromBeforeGenreParsingIsDroppedOnceThenReused() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show()))
        assertTrue(fullValidators.edit().putString(fullKey, JSONObject().put("etag", "\"v1\"").put("modified", modified)
            .put("catalog", "old").put("at", 1L).toString()).commit())
        val repository = BrinkRepository(context)
        val headers = mapOf("etag" to "\"v1\"", "last-modified" to modified)
        val backfill = Connection(feed, 200, xml(category = "Technology"), headers)
        assertNotNull(repository.refreshCatalogShow("show") { backfill })
        assertNull(backfill.getRequestProperty("If-None-Match"))
        assertTrue(backfill.bodyRead)
        assertEquals(listOf("Technology"), BrinkCatalogCodec.show(BrinkCatalogStore.header(context, "show"), emptyList()).genres)

        val second = Connection(feed, 304, headers = headers)
        assertNull(repository.refreshCatalogShow("show") { second })
        assertEquals("\"v1\"", second.getRequestProperty("If-None-Match"))
    }

    /** Captivate runs Apache with mod_deflate: the stored "-gzip" tag alone always got a full 200. */
    @Test fun apacheGzipTagRevalidatesThroughTheLibraryRefresh() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show(listOf("Technology"))))
        val repository = BrinkRepository(context)
        val headers = mapOf("etag" to "\"18fb6-65f9d6fdec62e-gzip\"", "last-modified" to modified)
        assertNotNull(repository.refreshCatalogShow("show") { Connection(it, 200, xml(), headers) })
        val second = Connection(feed, 304, headers = headers)
        assertNull(repository.refreshCatalogShow("show") { second })
        assertEquals("\"18fb6-65f9d6fdec62e-gzip\", \"18fb6-65f9d6fdec62e\"", second.getRequestProperty("If-None-Match"))
        assertEquals(modified, second.getRequestProperty("If-Modified-Since"))
    }

    /** NPR ignores If-None-Match and resends its stable tag; the body is skipped, and a new tag is still read. */
    @Test fun serverThatRepeatsTheSentTagOnA200IsNotReadAgain() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show(listOf("Technology"))))
        val repository = BrinkRepository(context)
        val tag = mapOf("etag" to "W/\"34a5ce-XowqMOUl9XDOhCWnrN8dMJFD/b8\"")
        assertNotNull(repository.refreshCatalogShow("show") { Connection(it, 200, xml(), tag) })
        val revision = BrinkStorage.playbackRevision().library

        val repeated = Connection(feed, 200, xml(title = "Changed but same tag"), tag)
        assertNull(repository.refreshCatalogShow("show") { repeated })
        assertEquals(tag.getValue("etag"), repeated.getRequestProperty("If-None-Match"))
        assertFalse(repeated.bodyRead)
        assertTrue(repeated.disconnected)
        assertEquals(revision, BrinkStorage.playbackRevision().library)
        assertEquals("Show", BrinkCatalogStore.header(context, "show").getString("title"))

        val changed = Connection(feed, 200, xml(title = "New title"), mapOf("etag" to "W/\"34a5cf-new\""))
        assertNotNull(repository.refreshCatalogShow("show") { changed })
        assertTrue(changed.bodyRead)
        assertEquals("New title", BrinkCatalogStore.header(context, "show").getString("title"))
    }

    /** A repeated tag is trusted only while the saved validator is: a catalog ID change still refetches in full. */
    @Test fun repeatedTagAfterCatalogChangeIsStillParsed() = runBlocking {
        BrinkCatalogStore.save(context, listOf(show(listOf("Technology"))))
        val repository = BrinkRepository(context)
        val tag = mapOf("etag" to "\"v1\"")
        assertNotNull(repository.refreshCatalogShow("show") { Connection(it, 200, xml(), tag) })
        BrinkCatalogStore.upsertShow(context, show(listOf("Technology")).copy(episodes = listOf(
            Episode("other", "show", "Other", "Show", "", "https://example.org/other.mp3", 60, "", 0, feedUrl = feed, guid = "guid-other"))),
            retainOlder = false)
        val after = Connection(feed, 200, xml(title = "Republished"), tag)
        assertNotNull(repository.refreshCatalogShow("show") { after })
        assertNull(after.getRequestProperty("If-None-Match"))
        assertTrue(after.bodyRead)
        assertEquals("Republished", BrinkCatalogStore.header(context, "show").getString("title"))
    }

    private class Connection(target: String, private val status: Int, body: String = "",
        private val headers: Map<String, String> = emptyMap()) : HttpURLConnection(URL(target)) {
        private val bytes = body.toByteArray(Charsets.UTF_8)
        var disconnected = false
        var bodyRead = false
        override fun connect() = Unit
        override fun disconnect() { disconnected = true }
        override fun usingProxy() = false
        override fun getResponseCode() = status
        override fun getInputStream(): InputStream { bodyRead = true; return ByteArrayInputStream(bytes) }
        override fun getHeaderField(name: String?): String? = when (val key = name?.lowercase()) {
            "content-type" -> "application/rss+xml; charset=UTF-8"
            "content-length" -> bytes.size.toString()
            else -> headers[key]
        }
    }
}
