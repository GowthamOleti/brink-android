package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkShowListLinkTest {
    private fun show(feed: String, title: String = "Show", artwork: String? = null) = BrinkSharedShowList.Show(feed, title, artwork)
    private fun success(decoded: BrinkShowListLink.Decoded) = (decoded as BrinkShowListLink.Decoded.Success).list
    private fun failure(decoded: BrinkShowListLink.Decoded) = (decoded as BrinkShowListLink.Decoded.Failure).reason

    /**
     * Built exactly as iPhone's `BrinkShowListLink.encodedFragment` does: raw DEFLATE at zlib level 5 (Apple's
     * COMPRESSION_ZLIB) of the UTF-8 text, base64url without padding, after the version digit. The text carries a
     * Patreon feed and a trailing-slash duplicate, which a reader must drop.
     */
    private val iPhoneFragment = "1C09NzU7NS1HIySwuSc0r5sooKSkottLXT0tNTSnWS61IzC3ISdVLzs_VT9SryM3hDM7IL1dw5IQpy8xNR1OUVZAON6S8vFyvILGkKDU_DyxbVFysn1yUmliSX2SfWFqSYZuYlMwZnAoUKsFjcRLCYieFRw1TFJIT0w6vJORSfU6X0oKczOTEklQA"

    @Test fun readsALinkMadeOnIPhone() {
        val list = success(BrinkShowListLink.decode("https://trybrink.app/list#$iPhoneFragment"))
        assertEquals("Weekend listens", list.title)
        assertEquals(listOf(
            show("https://feeds.example.com/a.xml", "Show A", "https://img.example.com/a.jpg"),
            show("https://feeds.example.com/b.xml", "Show B — café"),
        ), list.shows)
    }

    @Test fun roundTripsTitleOrderAndArtwork() {
        val shows = listOf(show("https://a.example.com/feed", "Alpha", "https://cdn.example.com/a.png"),
            show("https://b.example.com/feed", "Beta"), show("http://c.example.com/rss", "Gamma"))
        val built = checkNotNull(BrinkShowListLink.make("Road trip", shows))
        assertTrue(built.url.startsWith("https://trybrink.app/list#1"))
        assertEquals(3, built.includedCount)
        val list = success(BrinkShowListLink.decode(built.url))
        assertEquals("Road trip", list.title)
        assertEquals(shows, list.shows)
        // The scheme form carries the same fragment.
        assertEquals(list.shows, success(BrinkShowListLink.decode("brink://list#" + built.url.substringAfter('#'))).shows)
    }

    @Test fun emptyTitleReadsAsNoTitleAndFieldsAreSanitized() {
        val built = checkNotNull(BrinkShowListLink.make("  ", listOf(show("https://a.example.com/feed", "Line\none\ttab​"))))
        val list = success(BrinkShowListLink.decode(built.url))
        assertNull(list.title)
        assertEquals("Line one tab", list.shows.single().title)
    }

    @Test fun privateFeedsAndNonWebFeedsAreLeftOutAndCounted() {
        val built = checkNotNull(BrinkShowListLink.make(null, listOf(
            show("https://www.patreon.com/rss/creator?auth=secret"),
            show("https://feeds.supercast.com/episodes/abc"),
            show("https://example.com/feed?token=abc"),
            show("https://signed-in.example.com/feed"),
            show("ftp://files.example.com/feed"),
            show("https://public.example.com/feed"),
        ), hasCredential = { it.contains("signed-in") }))
        assertEquals(4, built.privateExcludedCount)
        assertEquals(1, built.unsupportedExcludedCount)
        assertEquals(1, built.includedCount)
        assertFalse(built.url.contains("patreon"))
        assertEquals("https://public.example.com/feed", success(BrinkShowListLink.decode(built.url)).shows.single().feedUrl)
    }

    @Test fun nothingShareableBuildsNoLink() {
        assertNull(BrinkShowListLink.make("x", listOf(show("https://www.patreon.com/rss/a"))))
        assertNull(BrinkShowListLink.make("x", emptyList()))
    }

    @Test fun readerDropsPrivateFeedsFromSomeoneElsesLink() {
        val fragment = BrinkShowListLink.encodedFragment("", listOf(show("https://www.patreon.com/rss/a?auth=1", "Leaky"),
            show("https://public.example.com/feed", "Fine")), includesArtwork = true)
        assertEquals(listOf("Fine"), success(BrinkShowListLink.decodeFragment(fragment)).shows.map { it.title })
    }

    @Test fun longListsDropArtworkFirstThenShowsFromTheEnd() {
        val shows = (0 until 400).map { show("https://host$it.example.com/podcasts/feed-$it.xml", "Show number $it with a long title",
            "https://images$it.example.com/artwork/$it-large.jpg") }
        val built = checkNotNull(BrinkShowListLink.make("Big", shows, maxLength = 3_000))
        assertTrue(built.omitsArtwork)
        assertTrue(built.truncatedCount > 0)
        assertEquals(400, built.includedCount + built.truncatedCount)
        assertTrue(built.url.substringAfter('#').length <= 3_000)
        val list = success(BrinkShowListLink.decode(built.url))
        assertEquals(shows.take(built.includedCount).map { it.feedUrl }, list.shows.map { it.feedUrl })
        assertTrue(list.shows.all { it.artworkUrl == null })
    }

    @Test fun defaultBoundKeepsBuiltLinksUnderEightThousandCharacters() {
        val shows = (0 until 600).map { show("https://host$it.example.com/feed/${it * 7919}", "Title $it", "https://img.example.com/$it.jpg") }
        val built = checkNotNull(BrinkShowListLink.make("All", shows))
        assertTrue(built.url.substringAfter('#').length <= BrinkShowListLink.MAX_ENCODED_LENGTH)
        assertTrue(built.includedCount <= BrinkShowListLink.MAX_SHOWS)
    }

    @Test fun badLinksSayWhy() {
        assertEquals(BrinkShowListLink.DecodeFailure.Empty, failure(BrinkShowListLink.decode("https://trybrink.app/list#")))
        assertEquals(BrinkShowListLink.DecodeFailure.Empty, failure(BrinkShowListLink.decode("https://trybrink.app/list")))
        assertEquals(BrinkShowListLink.DecodeFailure.UnsupportedVersion, failure(BrinkShowListLink.decodeFragment("2abc")))
        assertEquals(BrinkShowListLink.DecodeFailure.Malformed, failure(BrinkShowListLink.decodeFragment("!abc")))
        assertEquals(BrinkShowListLink.DecodeFailure.Malformed, failure(BrinkShowListLink.decodeFragment("1ab+c")))
        assertEquals(BrinkShowListLink.DecodeFailure.Malformed, failure(BrinkShowListLink.decodeFragment("1A")))
        assertEquals(BrinkShowListLink.DecodeFailure.TooLarge, failure(BrinkShowListLink.decodeFragment("1" + "A".repeat(64_001))))
        assertEquals(BrinkShowListLink.DecodeFailure.NotAShowListLink, failure(BrinkShowListLink.decode("https://example.com/list#1abc")))
        // Title only, no shows.
        assertEquals(BrinkShowListLink.DecodeFailure.Empty, failure(BrinkShowListLink.decodeFragment(
            "1" + BrinkShowListLink.base64UrlEncoded(BrinkShowListLink.deflate("Only a title".toByteArray())))))
    }

    @Test fun decompressionBombIsRefused() {
        val bomb = "1" + BrinkShowListLink.base64UrlEncoded(BrinkShowListLink.deflate(("\n" + "x".repeat(600_000)).toByteArray()))
        assertTrue(bomb.length < BrinkShowListLink.MAX_ACCEPTED_FRAGMENT_LENGTH)
        assertEquals(BrinkShowListLink.DecodeFailure.TooLarge, failure(BrinkShowListLink.decodeFragment(bomb)))
    }

    @Test fun recognisesEveryListAddress() {
        listOf("https://trybrink.app/list#1x", "https://www.trybrink.app/list/#1x", "https://TRYBRINK.app/brink/list#1x", "brink://list#1x")
            .forEach { assertTrue(it, BrinkShowListLink.isShowListLink(it)) }
        listOf("https://trybrink.app/p/abc", "https://trybrink.app/lists#1x", "http://trybrink.app/list#1x", "brink://podcast/x")
            .forEach { assertFalse(it, BrinkShowListLink.isShowListLink(it)) }
    }
}
