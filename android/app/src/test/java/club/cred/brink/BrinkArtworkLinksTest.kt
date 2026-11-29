package club.cred.brink

import android.app.Application
import android.content.Context
import coil3.disk.DiskCache
import coil3.request.Options
import java.nio.file.Files
import okio.Path.Companion.toOkioPath
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Cleartext is blocked, so http covers (Cortex, Hardcore History) load over https wherever they come from. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkArtworkLinksTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @Test fun onlyHttpLinksChange() {
        assertEquals("https://files.relay.fm/cortex.png", BrinkArtworkLinks.secure("http://files.relay.fm/cortex.png"))
        assertEquals("https://www.dancarlin.com/HH.jpg", BrinkArtworkLinks.secure("HTTP://www.dancarlin.com/HH.jpg"))
        for (kept in listOf("https://example.com/a.jpg", "", "art/episode.jpg", "android.resource://club.cred.brink/1", "httpx://a")) {
            assertSame(kept, BrinkArtworkLinks.secure(kept))
        }
    }

    @Test fun feedArtworkIsSavedAsHttps() {
        val xml = """<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>Cortex</title><itunes:image href="http://files.relay.fm/show.png"/><item><title>One</title><guid>one</guid><enclosure url="https://example.com/one.mp3"/><itunes:image href="http://files.relay.fm/one.png"/></item><item><title>Two</title><guid>two</guid><enclosure url="https://example.com/two.mp3"/></item></channel></rss>"""
        val original = Show("cortex", "Cortex", "", "", "", R.drawable.brink_podcast_placeholder, emptyList(), "https://www.relay.fm/cortex/feed")
        val parsed = BrinkFeedParser.parse(xml, original)
        assertEquals("https://files.relay.fm/show.png", parsed.artworkUrl)
        assertEquals("https://files.relay.fm/one.png", parsed.episodes.first { it.guid == "one" }.artworkUrl)
        assertEquals(parsed.artworkUrl, parsed.episodes.first { it.guid == "two" }.artworkUrl)
        assertEquals("https://example.com/chapter.jpg", BrinkChapterArtworkPolicy.remoteUrl("http://example.com/chapter.jpg"))
    }

    @Test fun linksSavedByEarlierBuildsReadBackAsHttps() {
        val header = JSONObject().put("id", "hh").put("title", "Hardcore History").put("feedUrl", "https://feeds.example.com/hh")
            .put("artworkUrl", "http://www.dancarlin.com/HH.jpg")
        val row = JSONObject().put("id", "e").put("showId", "hh").put("title", "Episode").put("audio", "https://example.com/e.mp3")
            .put("artworkUrl", "http://www.dancarlin.com/e.jpg")
            .put("chapters", JSONArray().put(JSONObject().put("start", 0).put("title", "Intro").put("artworkUrl", "http://example.com/c.jpg")))
        val episode = BrinkCatalogCodec.episode(row)
        val show = BrinkCatalogCodec.show(header, listOf(episode))
        assertEquals("https://www.dancarlin.com/HH.jpg", show.artworkUrl)
        assertEquals("https://www.dancarlin.com/e.jpg", episode.artworkUrl)
        assertEquals("https://example.com/c.jpg", episode.chapters.single().artworkUrl)
        // The next write stores the https link, so the upgrade happens once per row.
        assertEquals("https://www.dancarlin.com/HH.jpg", BrinkCatalogCodec.header(show).getString("artworkUrl"))
    }

    @Test fun theAppLoaderRequestsHttpCoversOverHttps() {
        val loader = BrinkApplication().newImageLoader(context)
        assertEquals("https://www.dancarlin.com/HH.jpg", loader.components.map("http://www.dancarlin.com/HH.jpg", Options(context)).toString())
        assertEquals("https://example.com/a.jpg", loader.components.map("https://example.com/a.jpg", Options(context)).toString())
    }

    @Test fun cacheOnlyReadersFindTheCoverCoilStoredUnderHttps() {
        val folder = Files.createTempDirectory("artwork-links").toFile()
        try {
            val cache = DiskCache.Builder().directory(folder.toOkioPath()).maxSizeBytes(1024 * 1024).build()
            val bucket = BrinkArtworkSizing.bucket(256)!!
            cache.openEditor(BrinkArtworkSizing.cacheKey("https://www.dancarlin.com/HH.jpg", bucket))!!.apply {
                cache.fileSystem.write(data) { writeUtf8("cover") }
            }.commit()
            BrinkArtworkFetcher.openCached(cache, "http://www.dancarlin.com/HH.jpg", 256)!!.use {
                assertEquals("cover", cache.fileSystem.read(it.data) { readUtf8() })
            }
        } finally {
            folder.deleteRecursively()
        }
    }
}
