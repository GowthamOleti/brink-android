package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkFeedUrlPolicyTest {
    @Test fun pastedFeedAddressesBecomeFeedUrls() {
        assertEquals("https://feeds.simplecast.com/54nAGcIl", BrinkFeedUrlPolicy.normalize("  https://feeds.simplecast.com/54nAGcIl \n"))
        assertEquals("http://example.com/feed.xml", BrinkFeedUrlPolicy.normalize("HTTP://example.com/feed.xml"))
        assertEquals("https://feeds.example.com/show", BrinkFeedUrlPolicy.normalize("feeds.example.com/show"))
        assertEquals("https://example.com/rss", BrinkFeedUrlPolicy.normalize("feed://example.com/rss"))
        assertEquals("https://example.com/rss", BrinkFeedUrlPolicy.normalize("feed:https://example.com/rss"))
        assertEquals("https://example.com/rss", BrinkFeedUrlPolicy.normalize("pcast://example.com/rss"))
        assertEquals("https://example.com/rss", BrinkFeedUrlPolicy.normalize("itpc://example.com/rss"))
        assertEquals("https://example.com/rss", BrinkFeedUrlPolicy.normalize("podcast://example.com/rss"))
    }

    @Test fun textWithoutAFeedHostIsRejected() {
        listOf("", "   ", "https://", "hello world", "the daily", "localhost/feed", "ftp://example.com/feed", "mailto:a@b.com")
            .forEach { assertNull(it, BrinkFeedUrlPolicy.normalize(it)) }
    }
}
