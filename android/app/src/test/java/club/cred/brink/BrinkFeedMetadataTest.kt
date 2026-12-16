package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkFeedMetadataTest {
    private fun show() = Show("fixture", "Old title", "", "", "", 0, emptyList(), "https://example.com/feed")

    private val rss = """<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel>
        <title>Show</title><language>en-us</language><itunes:explicit>yes</itunes:explicit>
        <podcast:person role="host" img="http://example.com/ada.jpg" href="https://example.com/ada">Ada Lovelace</podcast:person>
        <podcast:person>Charles Babbage</podcast:person>
        <podcast:person role="host">  Ada   Lovelace </podcast:person>
        <podcast:funding url="https://example.com/support">Support the show</podcast:funding>
        <podcast:funding url="javascript:alert(1)">Bad</podcast:funding>
        <item><title>Trailer</title><enclosure url="https://example.com/t.mp3"/><itunes:episodeType>trailer</itunes:episodeType><pubDate>Wed, 21 Oct 2026 10:00:00 +0000</pubDate></item>
        <item><title>Two</title><enclosure url="https://example.com/2.mp3"/><itunes:season>2</itunes:season><itunes:episode>14</itunes:episode>
          <itunes:episodeType>Full</itunes:episodeType><podcast:person role="guest" href="ftp://nope">Grace Hopper</podcast:person>
          <podcast:location geo="geo:1,2">Brooklyn, NY</podcast:location></item>
        <item><title>Bad number</title><enclosure url="https://example.com/3.mp3"/><itunes:episode>-3</itunes:episode></item>
    </channel></rss>"""

    @Test fun parsesPersonsFundingRatingLanguageAndNumbering() {
        val result = BrinkFeedParser.parse(rss, show())
        assertEquals("en-us", result.language)
        assertEquals(true, result.explicit)
        assertEquals(listOf(BrinkPerson("Ada Lovelace", "host", "https://example.com/ada.jpg", "https://example.com/ada"),
            BrinkPerson("Charles Babbage")), result.persons)
        assertEquals(listOf(BrinkFunding("https://example.com/support", "Support the show")), result.funding)
        val byTitle = result.episodes.associateBy { it.title }
        assertEquals(BrinkFeedMetadata.TRAILER, byTitle.getValue("Trailer").episodeType)
        val two = byTitle.getValue("Two")
        assertEquals(2, two.seasonNumber)
        assertEquals(14, two.episodeNumber)
        assertEquals("", two.episodeType)
        assertEquals(listOf(BrinkPerson("Grace Hopper", "guest")), two.persons)
        assertEquals("Brooklyn, NY", two.location)
        assertNull(byTitle.getValue("Bad number").episodeNumber)
        assertEquals("Trailer", BrinkShowTrailer.preferred(result.episodes)?.title)
    }

    @Test fun personsAndFundingAreBounded() {
        val people = (1..20).joinToString("") { "<podcast:person>Person $it</podcast:person>" }
        val funding = (1..9).joinToString("") { "<podcast:funding url=\"https://e.com/$it\">F$it</podcast:funding>" }
        val xml = """<rss xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel><title>S</title>$people$funding</channel></rss>"""
        val result = BrinkFeedParser.parse(xml, show())
        assertEquals(BrinkFeedMetadata.MAX_PERSONS, result.persons.size)
        assertEquals(BrinkFeedMetadata.MAX_FUNDING, result.funding.size)
    }

    @Test fun codecRoundTripsAndPreviewsKeepOnlyNumbering() {
        val parsed = BrinkFeedParser.parse(rss, show())
        val header = BrinkCatalogCodec.show(BrinkCatalogCodec.header(parsed), emptyList())
        assertEquals(parsed.persons, header.persons)
        assertEquals(parsed.funding, header.funding)
        assertEquals(parsed.explicit, header.explicit)
        assertEquals(parsed.language, header.language)
        val two = parsed.episodes.single { it.title == "Two" }
        val raw = BrinkCatalogCodec.episode(two)
        val full = BrinkCatalogCodec.episode(raw)
        assertEquals(two.persons, full.persons)
        assertEquals(two.location, full.location)
        assertEquals(14, full.episodeNumber)
        val preview = BrinkCatalogCodec.preview(raw)
        assertFalse(preview.has("persons"))
        assertFalse(preview.has("location"))
        val light = BrinkCatalogCodec.episode(preview, detailsLoaded = false)
        assertEquals(14, light.episodeNumber)
        assertTrue(light.persons.isEmpty())
        assertEquals(14, BrinkEpisodeBrowseKey.decode(preview).episodeNumber)
        assertTrue(BrinkCatalogCodec.uiEpisode(full).persons.isEmpty())
    }

    @Test fun oldRecordsAndOddValuesDecodeWithDefaults() {
        val old = JSONObject().put("id", "s").put("title", "Old").put("explicit", "maybe").put("persons", "not an array")
        val header = BrinkCatalogCodec.show(old, emptyList())
        assertNull(header.explicit)
        assertTrue(header.persons.isEmpty())
        val episode = JSONObject().put("id", "e").put("showId", "s").put("title", "t").put("audio", "https://e.com/a.mp3")
            .put("episodeNumber", 2.5).put("episodeType", "weird")
        val decoded = BrinkCatalogCodec.episode(episode)
        assertNull(decoded.episodeNumber)
        assertEquals("", decoded.episodeType)
    }

    @Test fun labelsAndExplicitValues() {
        assertEquals("S2 E14", brinkSeasonEpisodeLabel(2, 14))
        assertEquals("S2", brinkSeasonEpisodeLabel(2, null))
        assertEquals("E3", brinkSeasonEpisodeLabel(null, 3))
        assertNull(brinkSeasonEpisodeLabel(null, null))
        assertEquals(false, BrinkFeedMetadata.explicit("clean"))
        assertNull(BrinkFeedMetadata.explicit(""))
    }

    private fun episode(id: String, season: Int?, number: Int?, date: Long) = Episode(id, "show", id, "Show", "", "https://e.com/$id.mp3",
        1, "", 0, publishedAt = date, detailsLoaded = false, seasonNumber = season, episodeNumber = number)

    @Test fun serialSortOrdersSeasonThenEpisodeThenDateAndSeasonFilterNarrows() {
        val rows = listOf(episode("s2e1", 2, 1, 50), episode("s1e2", 1, 2, 10), episode("s1e1b", 1, 1, 30),
            episode("s1e1a", 1, 1, 20), episode("none", null, null, 99), episode("s1x", 1, null, 5))
        val request = BrinkShowEpisodeQuery("Episodes", BrinkShowDisplaySettings(BrinkShowEpisodeSort.Serial), "t")
        val context = BrinkShowEpisodeQueryContext()
        val loader = { offset: Int, limit: Int ->
            val page = rows.drop(offset).take(limit)
            BrinkEpisodePreviewPage(page, offset + page.size, rows.size, 1)
        }
        val expected = listOf("s1e1a", "s1e1b", "s1e2", "s1x", "s2e1", "none")
        assertEquals(expected, BrinkShowEpisodeQueries.page(request, context = context, readPreviewPage = loader).episodes.map { it.id })
        val keys = rows.map { BrinkEpisodeBrowseKey(it.id, it.title, it.publishedAt, it.durationSeconds, it.seasonNumber, it.audio, it.guid, it.episodeNumber) }
        val compact = BrinkShowEpisodeQueries.browseIndex(request, keys.asSequence(), context, 1) {}
        assertEquals(expected, (0 until compact.count).map(compact::idAt))
        val seasonOne = request.copy(season = 1)
        assertEquals(listOf("s1e1a", "s1e1b", "s1e2", "s1x"),
            BrinkShowEpisodeQueries.page(seasonOne, context = context, readPreviewPage = loader).episodes.map { it.id })
        assertEquals(4, BrinkShowEpisodeQueries.browseIndex(seasonOne, keys.asSequence(), context, 1) {}.count)
        assertNotEquals(request.signature, seasonOne.signature)
    }

    @Test fun allEpisodesFilterKeepsPlayedAndArchived() {
        assertTrue(BrinkShowEpisodeFilter.includes("All episodes", "a", setOf("a"), setOf("a"), emptySet()))
        assertFalse(BrinkShowEpisodeFilter.includes("Episodes", "a", setOf("a"), emptySet(), emptySet()))
    }
}
