package club.cred.brink.wear

import org.junit.Assert.*
import org.junit.Test

class BrinkWatchCatalogTest {
    private val podcast = WatchPodcast("https://example.com/shows/feed.xml", "Directory title")

    @Test fun feedPagesKeepOnlyTheRequestedPlayableEntries() {
        val items = (1..65).joinToString("") { index ->
            """<item><title>Episode $index</title><guid>episode-$index</guid>
                <itunes:duration>1:02</itunes:duration><description>${"notes ".repeat(1024)}</description>
                <enclosure url="audio/$index.mp3" type="audio/mpeg"/></item>"""
        }
        val feed = """<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>Podcast</title>
            $items</channel></rss>"""
        val first = BrinkWatchCatalog.parseFeed(feed.byteInputStream(), podcast, 0)
        val second = BrinkWatchCatalog.parseFeed(feed.byteInputStream(), podcast, 30)
        val last = BrinkWatchCatalog.parseFeed(feed.byteInputStream(), podcast, 60)
        assertEquals("Podcast", first.podcast.title)
        assertEquals(30, first.episodes.size)
        assertTrue(first.more)
        assertEquals("Episode 31", second.episodes.first().title)
        assertEquals("https://example.com/shows/audio/31.mp3", second.episodes.first().audio)
        assertEquals(62_000L, second.episodes.first().durationMs)
        assertEquals(5, last.episodes.size)
        assertFalse(last.more)
    }

    @Test fun atomEnclosuresWorkAndNonWebSourcesAreExcluded() {
        val feed = """<feed xmlns="http://www.w3.org/2005/Atom"><title>Test</title>
            <entry><title>Local</title><link rel="enclosure" href="file:///private/audio.mp3"/></entry>
            <entry><title>Stream</title><link rel="enclosure" href="https://example.com/live.m3u8" type="application/x-mpegURL"/></entry>
            </feed>"""
        val episode = BrinkWatchCatalog.parseFeed(feed.byteInputStream(), podcast, 0).episodes.single()
        assertEquals("Stream", episode.title)
        assertFalse(episode.canDownload)
        assertNull(watchHttps("https://name:secret@example.com/"))
    }

    @Test fun externalEntityDeclarationsAreRejectedBeforeParsing() {
        val input = """<!DOCTYPE rss [<!ENTITY leak SYSTEM "file:///private/feed">]><rss><channel><title>&leak;</title></channel></rss>"""
        assertThrows(Exception::class.java) { BrinkWatchCatalog.parseFeed(input.byteInputStream(), podcast, 0) }
    }
}
