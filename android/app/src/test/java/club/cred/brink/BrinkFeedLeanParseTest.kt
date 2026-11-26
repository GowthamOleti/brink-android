package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.io.StringReader

/** Metadata-only workers drop the bodies of entries they will never store. */
class BrinkFeedLeanParseTest {
    private val show = Show("fixture", "Old", "", "", "", 0, emptyList(), "https://example.com/feed")
    private val rss = """<rss><channel><title>Show</title>
        <item><title>Saved</title><guid>saved-guid</guid><pubDate>Wed, 21 Oct 2026 10:00:00 +0000</pubDate>
          <description>Long saved body</description><enclosure url="https://example.com/saved.mp3"/></item>
        <item><title>New</title><guid>new-guid</guid><pubDate>Thu, 22 Oct 2026 10:00:00 +0000</pubDate>
          <description>Fresh body</description><enclosure url="https://example.com/new.mp3"/></item>
        </channel></rss>"""

    @Test fun droppedEntriesKeepIdentityDateAndTitleButNoBody() {
        val full = BrinkFeedParser.parse(rss, show)
        val savedId = full.episodes.first { it.title == "Saved" }.id
        val lean = BrinkFeedParser.parse(StringReader(rss), show, null) { it.id != savedId }
        val saved = lean.episodes.first { it.id == savedId }
        assertEquals("", saved.description)
        assertEquals("", saved.notesHtml)
        assertEquals("Saved", saved.title)
        assertEquals(full.episodes.first { it.id == savedId }.publishedAt, saved.publishedAt)
        assertEquals(full.episodes.first { it.id == savedId }.audio, saved.audio)
        // Unsaved entries keep their notes, because the worker stores them.
        assertEquals(full.episodes.first { it.title == "New" }.description, lean.episodes.first { it.title == "New" }.description)
        assertEquals(full.episodes.map { it.id }, lean.episodes.map { it.id })
    }

    @Test fun defaultParseStillRetainsEveryBody() {
        assertTrue(BrinkFeedParser.parse(rss, show).episodes.all { it.description.isNotBlank() })
    }
}
