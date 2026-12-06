package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkFeedIdentityTest {
    private fun show(id: String, feed: String, artwork: String = "", description: String = "", title: String = "Lenny's Podcast") =
        Show(id, title, "Lenny Rachitsky", "Business", description, R.drawable.brink_podcast_placeholder, emptyList(), feed, artwork)

    @Test fun oneFeedSpelledDifferentlyHasOneIdentity() {
        val feed = "https://api.substack.com/feed/podcast/10845.rss"
        for (variant in listOf("http://api.substack.com/feed/podcast/10845.rss", "https://API.Substack.com/feed/podcast/10845.rss",
            "https://api.substack.com:443/feed/podcast/10845.rss", "https://api.substack.com/feed/podcast/10845.rss/",
            "  https://api.substack.com/feed/podcast/10845.rss#latest ")) assertTrue(variant, BrinkFeedIdentity.same(feed, variant))
        // Paths and queries are the publisher's: a different path or query is a different feed.
        assertFalse(BrinkFeedIdentity.same(feed, "https://api.substack.com/feed/podcast/10846.rss"))
        assertFalse(BrinkFeedIdentity.same("https://example.com/feed?show=a", "https://example.com/feed?show=b"))
        assertFalse(BrinkFeedIdentity.same("https://example.com/Feed", "https://example.com/feed"))
        assertNull(BrinkFeedIdentity.key("file:///sdcard/feed.xml"))
        assertNull(BrinkFeedIdentity.key("not a url"))
    }

    @Test fun findPrefersTheFollowedCopy() {
        val unfollowed = show("itunes-1", "http://example.com/feed/")
        val followed = show("feed-a", "https://example.com/feed")
        assertSame(followed, BrinkFeedIdentity.find(listOf(unfollowed, followed), "https://EXAMPLE.com/feed", setOf("feed-a")))
        assertSame(unfollowed, BrinkFeedIdentity.find(listOf(unfollowed, followed), "https://example.com/feed"))
        assertNull(BrinkFeedIdentity.find(listOf(unfollowed), "https://example.com/other"))
        assertEquals(mapOf("example.com/feed" to "feed-a"), BrinkFeedIdentity.ids(listOf(unfollowed, followed), setOf("feed-a")))
    }

    @Test fun aSearchRowForASavedFeedOpensTheSavedShow() {
        val saved = show("feed-a", "https://example.com/feed")
        val directory = show("itunes-9", "http://example.com/feed/")
        assertSame(saved, BrinkShowLoadingPolicy.resolveSelection("itunes-9", listOf(saved), listOf(directory), emptyList()))
    }

    @Test fun duplicateFollowsKeepTheSmallestIdAndLeaveSingleFollowsAlone() {
        val bare = show("feed-z", "https://api.substack.com/feed/podcast/10845.rss")
        val first = show("itunes-2", "http://api.substack.com/feed/podcast/10845.rss", artwork = "https://img/a.jpg", description = "About")
        val second = show("itunes-1", "https://api.substack.com/feed/podcast/10845.rss/", artwork = "https://img/a.jpg", description = "About")
        val other = show("feed-o", "https://example.com/other")
        val unfollowed = show("feed-u", "https://api.substack.com/feed/podcast/10845.rss")
        val shows = listOf(bare, first, second, other, unfollowed)
        val followed = setOf("feed-z", "itunes-2", "itunes-1", "feed-o")
        // Without per-copy settings the smallest ID wins, even over copies with artwork: headers come from each
        // phone's own refresh, and choosing by them let two phones drop each other's keeper.
        assertEquals(listOf(BrinkFeedIdentity.DuplicateFollow("feed-z", listOf("itunes-1", "itunes-2"))),
            BrinkFeedIdentity.duplicateFollows(shows, followed) { false })
        // One phone refreshing a copy's header doesn't change its choice.
        val refreshed = listOf(bare.copy(artworkUrl = "https://img/b.jpg"), first.copy(artworkUrl = ""), second, other, unfollowed)
        assertEquals(BrinkFeedIdentity.duplicateFollows(shows, followed) { false },
            BrinkFeedIdentity.duplicateFollows(refreshed, followed) { false })
        assertEquals(BrinkFeedIdentity.duplicateFollows(shows.reversed(), followed) { false },
            BrinkFeedIdentity.duplicateFollows(shows, followed) { false })
        // A copy with its own settings (a folder, a speed) is the one kept, even without artwork.
        assertEquals(listOf(BrinkFeedIdentity.DuplicateFollow("feed-z", listOf("itunes-1", "itunes-2"))),
            BrinkFeedIdentity.duplicateFollows(shows, followed) { it == "feed-z" })
        // Settings on two copies can't be merged without losing one: leave that feed alone.
        assertTrue(BrinkFeedIdentity.duplicateFollows(shows, followed) { it != "itunes-2" }.isEmpty())
        assertTrue(BrinkFeedIdentity.duplicateFollows(listOf(bare, other), setOf("feed-z", "feed-o")) { false }.isEmpty())
    }
}
