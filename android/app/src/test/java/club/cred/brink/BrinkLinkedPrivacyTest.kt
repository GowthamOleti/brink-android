package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkLinkedPrivacyTest {
    @Test fun subscribersCredentialsAreNeverShared() {
        val privateFeeds = listOf("https://someone:password@example.invalid/feed",
            "https://feeds.example.invalid/show?%61ccess_token=private",
            "https://feeds.example.invalid/show?format=xml;member_id=hidden",
            "https://one.supercast.com./private-episode",
            "https://www.patreon.com/rss/a/secret",
            "https://example.substack.com/feed/podcast/private/one.rss",
            "mailto:person@example.com")
        privateFeeds.forEach { assertFalse(it, BrinkLinkedPrivacy.canShareFeed(it)) }
        assertFalse(BrinkLinkedPrivacy.canShareMedia("https://audio.example.invalid/one.mp3?subscriber=member"))
        assertFalse(BrinkLinkedPrivacy.canShareMedia("https://c.patreonusercontent.com/one.mp3"))
        assertFalse(BrinkLinkedPrivacy.canShareMedia("https://audio.example.invalid/one.mp3?privateToken=member"))
    }

    @Test fun publicFeedsAndOrdinaryMediaCdnSignaturesStillWork() {
        assertTrue(BrinkLinkedPrivacy.canShareFeed("https://public.substack.com/feed/podcast/a.rss"))
        assertTrue(BrinkLinkedPrivacy.canShareFeed("https://public.example.invalid/feeds/xx/rss?format=xml"))
        assertTrue(BrinkLinkedPrivacy.canShareFeed("https://notsupercast.com/feed"))
        assertTrue(BrinkLinkedPrivacy.canShareMedia("https://cdn.example.invalid/one.mp3?e=10&sig=public&X-Amz-Security-Token=cdn"))
    }
}
