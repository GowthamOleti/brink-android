package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class BrinkYouTubeFeedUrlTest {
    private val channel = "UCEcrRXW3oEYfUctetZTAWLw"
    private val channelFeed = "https://www.youtube.com/feeds/videos.xml?channel_id=$channel"

    @Test fun channelAndPlaylistLinksBecomeFeedsWithoutALookup() {
        assertEquals(BrinkYouTubeFeedUrl.Target.Feed(channelFeed), BrinkYouTubeFeedUrl.target("https://www.youtube.com/channel/$channel/videos"))
        assertEquals(BrinkYouTubeFeedUrl.Target.Feed("https://www.youtube.com/feeds/videos.xml?playlist_id=PL39u5ZEfYDEO5PaNRWyqloGY6zzJ1fjBa"),
            BrinkYouTubeFeedUrl.target("https://youtube.com/playlist?list=PL39u5ZEfYDEO5PaNRWyqloGY6zzJ1fjBa&si=x"))
        // A channel's uploads playlist is the channel itself.
        assertEquals(BrinkYouTubeFeedUrl.Target.Feed(channelFeed),
            BrinkYouTubeFeedUrl.target("https://www.youtube.com/playlist?list=UU" + channel.drop(2)))
        assertEquals(BrinkYouTubeFeedUrl.Target.Feed(channelFeed), BrinkYouTubeFeedUrl.target(channelFeed))
    }

    @Test fun handlesAndVideosGoToTheBackendStrippedOfTracking() {
        assertEquals(BrinkYouTubeFeedUrl.Target.ChannelLookup("https://www.youtube.com/@mkbhd"),
            BrinkYouTubeFeedUrl.target("https://m.youtube.com/@mkbhd?si=abc#top"))
        assertEquals(BrinkYouTubeFeedUrl.Target.ChannelLookup("https://www.youtube.com/watch?v=AbC_def-123"),
            BrinkYouTubeFeedUrl.target("https://www.youtube.com/watch?v=AbC_def-123&t=42&feature=share"))
        // A video shared from a Mix: the Mix is per viewer, the video's channel resolves.
        assertEquals(BrinkYouTubeFeedUrl.Target.ChannelLookup("https://www.youtube.com/watch?v=AbC_def-123"),
            BrinkYouTubeFeedUrl.target("https://www.youtube.com/watch?v=AbC_def-123&list=RDAbC_def-123"))
    }

    @Test fun pagesThatNameNoChannelAreNotLookedUp() {
        listOf("https://www.youtube.com/", "https://www.youtube.com/results?search_query=x", "https://www.youtube.com/@ab",
            "https://youtu.be/", "https://www.youtube.com/feed/subscriptions", "https://youtube.com.evil.test/@mkbhd")
            .forEach { assertNull(it, BrinkYouTubeFeedUrl.target(it)) }
    }

    @Test fun watchUrlsAreRecognisedInEveryShape() {
        listOf("https://www.youtube.com/watch?v=AbC_def-123", "https://youtu.be/AbC_def-123?si=x", "https://www.youtube.com/shorts/AbC_def-123",
            "https://www.youtube.com/live/AbC_def-123", "https://www.youtube.com/embed/AbC_def-123")
            .forEach { assertEquals(it, "AbC_def-123", BrinkYouTubeFeedUrl.videoId(it)) }
        assertNull(BrinkYouTubeFeedUrl.videoId("https://cdn.example.com/episode.mp3"))
        assertFalse(BrinkYouTubeFeedUrl.isWatchUrl(channelFeed))
        assertTrue(BrinkYouTubeFeedUrl.isFeedUrl(channelFeed))
        assertEquals(channel, BrinkYouTubeFeedUrl.sourceId(channelFeed))
    }

    @Test fun theLinkInAShareOrSentenceIsFound() {
        assertEquals("https://youtube.com/@mkbhd", BrinkYouTubeFeedUrl.linkFromSearchInput("check out youtube.com/@mkbhd."))
        assertEquals("https://youtu.be/AbC_def-123", BrinkYouTubeFeedUrl.linkFromSearchInput("Great episode\nhttps://youtu.be/AbC_def-123"))
        assertEquals("https://www.youtube.com/@x_y", BrinkYouTubeFeedUrl.linkFromSearchInput("<https://www.youtube.com/@x_y>"))
        assertNull(BrinkYouTubeFeedUrl.linkFromSearchInput("youtube podcasts"))
    }

    @Test fun searchReadsLinksButNotShowNames() {
        assertTrue(BrinkSearchLinkQuery.isExplicit("https://feeds.example.com/show"))
        assertTrue(BrinkSearchLinkQuery.isExplicit("feeds.example.com/show"))
        assertTrue(BrinkSearchLinkQuery.isLinkLike("radiolab.org"))
        assertFalse(BrinkSearchLinkQuery.isExplicit("radiolab.org"))
        assertFalse(BrinkSearchLinkQuery.isLinkLike("this american life"))
        assertFalse(BrinkSearchLinkQuery.isLinkLike("mr. robot"))
        assertEquals(BrinkSearchLink("https://youtube.com/@mkbhd", youtube = true, explicit = true), brinkSearchLink("youtube.com/@mkbhd"))
        assertEquals(BrinkSearchLink("https://example.com/rss", youtube = false, explicit = true), brinkSearchLink("itms-pcast://example.com/rss"))
        assertNull(brinkSearchLink("the daily"))
    }

    @Test fun uploadsBecomeAFeedTheParserReadsAsVideoEpisodes() {
        val json = JSONObject("""{
            "schema_version":1,"response_kind":"youtube_uploads","generated_at":"2026-11-21T23:00:00Z",
            "channel":{"id":"$channel","title":"Waveform & Friends: Live > Q&A","thumbnail_url":"https://yt3.example/c.jpg"},
            "videos":[{"id":"AbC_def-123","title":"Q&A: \"Phones\" \u0001","published_at":"2026-11-20T10:00:00Z",
                "duration_seconds":3725,"description":"Links < here"},{"id":"bad","title":"Skipped"}]
        }""")
        val uploads = BrinkYouTubeCatalog.uploadsResult(json, channel, Instant.parse("2026-11-22T00:00:00Z"))
        val original = Show("feed-x", "Podcast", "", "Podcast", "", 0, emptyList(), channelFeed)
        val show = BrinkFeedParser.parse(BrinkYouTubeCatalog.rss(uploads), original)
        assertEquals("Waveform & Friends: Live > Q&A", show.title)
        assertEquals("https://yt3.example/c.jpg", show.artworkUrl)
        val episode = show.episodes.single()
        assertEquals("Q&A: \"Phones\"", episode.title.trim())
        assertEquals("https://www.youtube.com/watch?v=AbC_def-123", episode.audio)
        assertEquals(3725L, episode.durationSeconds)
        assertEquals(Instant.parse("2026-11-20T10:00:00Z").toEpochMilli(), episode.publishedAt)
        assertTrue(BrinkYouTubeFeedUrl.isWatch(episode))
        assertFalse(BrinkPublisherVideo.canDownload(episode))
    }

    @Test fun backendFailuresMapToWhatTheCardSays() {
        assertEquals(BrinkYouTubeCatalog.LookupFailure.NotFound, BrinkYouTubeCatalog.failure(404, ""))
        assertEquals(BrinkYouTubeCatalog.LookupFailure.RateLimited, BrinkYouTubeCatalog.failure(429, ""))
        assertEquals(BrinkYouTubeCatalog.LookupFailure.DailyLimit, BrinkYouTubeCatalog.failure(503, """{"reason":"quota_exhausted"}"""))
        assertEquals(BrinkYouTubeCatalog.LookupFailure.InProgress, BrinkYouTubeCatalog.failure(503, """{"reason":"resolution_in_progress"}"""))
        assertEquals(BrinkYouTubeCatalog.LookupFailure.Unavailable, BrinkYouTubeCatalog.failure(500, "oops"))
    }

    @Test fun progressCountsOnlyRealPlaybackAndSavesOnPauseAndEnd() {
        var now = 0L
        val saves = mutableListOf<Triple<Long, Long, Boolean>>()
        val tracker = BrinkYouTubeProgressTracker(10_000, clock = { now }) { position, elapsed, completed -> saves += Triple(position, elapsed, completed) }
        tracker.report(10.0, 100.0, 1)
        now += 1_000; tracker.report(11.0, 100.0, null)
        now += 1_000; tracker.report(60.0, 100.0, null) // a seek forward is not listening time
        now += 1_000; tracker.report(61.0, 100.0, 2)
        assertEquals(Triple(61_000L, 2_000L + 1_000L, false), saves.single())
        tracker.report(61.0, 100.0, 1)
        now += 1_000; tracker.report(62.0, 100.0, 0)
        assertEquals(Triple(100_000L, 1_000L, true), saves.last())
        tracker.flush()
        assertEquals(2, saves.size)
    }
}
