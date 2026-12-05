package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkCastSearchTest {
    private fun episode(title: String = "A & B <live>", audio: String = "https://cdn.example.com/a.mp3?x=1") =
        Episode("e1", "s1", title, "Show \"One\"", "", audio, 60, "", 0, artworkUrl = "https://img.example.com/a.jpg")

    @Test fun castMimeTypesAndOnlyHttpsIsCastable() {
        assertEquals("audio/mpeg", BrinkCast.mimeType("https://x.com/ep.mp3?token=1", null))
        assertEquals("audio/mp4", BrinkCast.mimeType("https://x.com/ep.M4A", null))
        assertEquals("video/mp4", BrinkCast.mimeType("https://x.com/ep.mp4#t", null))
        assertEquals("audio/ogg", BrinkCast.mimeType("https://x.com/ep.opus", null))
        assertEquals("audio/mpeg", BrinkCast.mimeType("https://x.com/stream", null))
        assertEquals("audio/aac", BrinkCast.mimeType("https://x.com/ep.mp3", "audio/aac"))
        assertTrue(BrinkCast.castable("https://x.com/a.mp3"))
        assertFalse(BrinkCast.castable("http://x.com/a.mp3"))
        assertFalse(BrinkCast.castable("file:///sdcard/a.mp3"))
        assertFalse(BrinkCast.castable(null))
    }

    private fun row(kind: String = "podcast-episode", feed: String = "https://feed.example.com/rss", guid: String = "g1",
        audio: String = "https://cdn.example.com/1.mp3", title: String = "Episode one") = JSONObject()
        .put("kind", kind).put("wrapperType", "podcastEpisode").put("feedUrl", feed).put("episodeGuid", guid).put("episodeUrl", audio)
        .put("trackName", title).put("collectionName", "Show").put("releaseDate", "2026-10-01T10:00:00Z").put("trackTimeMillis", 1_800_000)
        .put("artworkUrl600", "https://img.example.com/600.jpg").put("genres", JSONArray().put(JSONObject().put("name", "Technology")))

    @Test fun directoryEpisodesParseStrictlyAndDedupe() {
        val json = JSONObject().put("results", JSONArray()
            .put(row()).put(row()) // duplicate
            .put(row(feed = "http://insecure.example.com/rss", guid = "g2"))
            .put(row(guid = "", audio = "", title = "No identity"))
            .put(row(kind = "podcast", guid = "g3"))
            .put(row(guid = "g4", title = "  "))
            .put(row(guid = "g5", audio = "http://cdn.example.com/5.mp3", title = "Guid only"))).toString()
        val rows = BrinkRemoteEpisodes.parse(json)
        assertEquals(listOf("Episode one", "Guid only"), rows.map { it.title })
        val first = rows.first()
        assertEquals(1_800_000L, first.durationMs); assertEquals(listOf("Technology"), first.genres)
        assertEquals(java.time.Instant.parse("2026-10-01T10:00:00Z").toEpochMilli(), first.publishedAt)
        assertEquals("", rows[1].audio) // insecure audio dropped, guid still matches the feed later
        assertEquals(BrinkShareLinks.Request("https://feed.example.com/rss", "g1", "https://cdn.example.com/1.mp3", 0), first.request)
        assertTrue(BrinkRemoteEpisodes.parse("{}").isEmpty())
        assertTrue(BrinkRemoteEpisodes.url("a b&c", "us").contains("term=a+b%26c") && BrinkRemoteEpisodes.url("x", "us").contains("entity=podcastEpisode"))
    }

    @Test fun directoryEpisodesKeepOnlyAShortPlainSummary() {
        val long = "Word ".repeat(400)
        val rows = BrinkRemoteEpisodes.parse(JSONObject().put("results", JSONArray()
            .put(row().put("description", "  Line one\n\n line   two ")).put(row(guid = "g2").put("shortDescription", long))).toString())
        assertEquals("Line one line two", rows[0].summary)
        assertTrue(rows[1].summary.length in 590..BrinkRemoteEpisodes.SUMMARY_LIMIT && !rows[1].summary.endsWith(" "))
        assertEquals("", BrinkRemoteEpisodes.parse(JSONObject().put("results", JSONArray().put(row())).toString()).single().summary)
    }

    @Test fun directoryEpisodeIdMatchesTheIdTheFeedParserStores() {
        val xml = """<rss><channel><title>Hard Fork</title><item><title>One</title><guid>g1</guid><enclosure url="https://cdn.example.com/1.mp3"/></item><item><title>Two</title><enclosure url="https://cdn.example.com/2.mp3"/></item></channel></rss>"""
        val feed = "https://feed.example.com/rss"
        val parsed = BrinkFeedParser.parse(xml, Show("feed-x", "Podcast", "", "Podcast", "", R.drawable.brink_podcast_placeholder, emptyList(), feed))
        assertEquals(parsed.episodes.first { it.guid == "g1" }.id, BrinkRemoteEpisodes.expectedId(feed, "g1", "https://cdn.example.com/1.mp3"))
        // Without a guid the audio URL names the episode.
        assertEquals(parsed.episodes.first { it.guid.isEmpty() }.id, BrinkRemoteEpisodes.expectedId(feed, "", "https://cdn.example.com/2.mp3"))
        assertNull(BrinkRemoteEpisodes.expectedId(feed, "", ""))
    }

    @Test fun directoryEpisodesHideLibraryCopiesAndFollowTheCategory() {
        val rows = BrinkRemoteEpisodes.parse(JSONObject().put("results", JSONArray().put(row()).put(row(guid = "g2", audio = "https://cdn.example.com/2.mp3"))).toString())
        val local = listOf(Episode("x", "s", "t", "Show", "", "https://cdn.example.com/2.mp3", 1, "", 0))
        assertEquals(listOf("g1"), BrinkRemoteEpisodes.visible(rows, local, "All").map { it.guid })
        assertEquals(1, BrinkRemoteEpisodes.visible(rows, local, "technology").size)
        assertTrue(BrinkRemoteEpisodes.visible(rows, local, "News").isEmpty())
    }
}
