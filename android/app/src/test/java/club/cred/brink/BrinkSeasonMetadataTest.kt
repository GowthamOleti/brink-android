package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class BrinkSeasonMetadataTest {
    private val show = Show("fixture", "Show", "Publisher", "", "", 0, emptyList(), "https://example.com/feed")
    private fun rss(season: String, namespace: String = "http://www.itunes.com/dtds/podcast-1.0.dtd") =
        """<rss xmlns:i="$namespace" xmlns:other="urn:unrelated"><channel><title>Show</title><i:season>99</i:season><item><title>Episode</title><guid>same-guid</guid><enclosure url="https://example.com/episode.mp3"/>$season</item></channel></rss>"""
    private fun parsed(xml: String) = BrinkFeedParser.parse(xml, show).episodes.single()

    @Test fun directItunesSeasonParsesWithAliasedPrefixAndKeepsStableIdentity() {
        val season = parsed(rss("<i:season> 12 </i:season>"))
        val without = parsed(rss(""))
        assertEquals(12, season.seasonNumber)
        assertEquals(without.id, season.id)
        assertEquals(without.audio, season.audio)
        assertEquals(without.guid, season.guid)
        assertEquals(without.showId, season.showId)
        assertNull(without.seasonNumber)
    }

    @Test fun atomAndHttpsItunesNamespaceAreAccepted() {
        val atom = """<feed xmlns="http://www.w3.org/2005/Atom" xmlns:itunes="https://www.itunes.com/dtds/podcast-1.0.dtd"><title>Show</title><entry><id>atom-guid</id><title>Episode</title><link rel="enclosure" href="https://example.com/episode.mp3"/><itunes:season>3</itunes:season></entry></feed>"""
        assertEquals(3, parsed(atom).seasonNumber)
    }

    @Test fun channelNestedUnqualifiedAndWrongNamespaceSeasonsAreIgnored() {
        assertNull(parsed(rss("<i:season>4</i:season>", "urn:not-itunes")).seasonNumber)
        assertNull(parsed(rss("<season>4</season><other:season>5</other:season>")).seasonNumber)
        assertNull(parsed(rss("<other:wrapper><i:season>6</i:season></other:wrapper>")).seasonNumber)
        assertNull(parsed(rss("")).seasonNumber)
    }

    @Test fun malformedAndOverBudgetPublisherSeasonsStayUnknown() {
        for (value in listOf("", "0", "-1", "+1", "1.5", "Season 2", "2147483648", "1" + " ".repeat(64) + "x")) {
            assertNull(value, parsed(rss("<i:season>$value</i:season>")).seasonNumber)
        }
        assertEquals(Int.MAX_VALUE, parsed(rss("<i:season>2147483647</i:season>")).seasonNumber)
    }

    @Test fun fullAndPreviewCodecsKeepSeasonWithoutLoadingRichBodies() {
        val original = parsed(rss("<i:season>7</i:season>")).copy(notesHtml = "<p>Private rich notes</p>")
        val encoded = BrinkCatalogCodec.episode(original)
        val header = BrinkCatalogCodec.header(show)
        assertEquals(7, encoded.getInt("seasonNumber"))
        assertEquals(7, BrinkCatalogCodec.episode(encoded, header).seasonNumber)
        val preview = BrinkCatalogCodec.episode(BrinkCatalogCodec.preview(encoded), header, detailsLoaded = false)
        assertEquals(7, preview.seasonNumber)
        assertFalse(preview.detailsLoaded)
        assertEquals("", preview.notesHtml)
        assertEquals(original.id, preview.id)
    }

    @Test fun legacyRowsAndNullMetadataDoNotNeedAMigration() {
        val row = BrinkCatalogCodec.episode(parsed(rss("")))
        val header = BrinkCatalogCodec.header(show)
        assertFalse(row.has("seasonNumber"))
        assertNull(BrinkCatalogCodec.episode(row, header).seasonNumber)
        row.put("seasonNumber", JSONObject.NULL)
        assertNull(BrinkCatalogCodec.episode(row, header, detailsLoaded = false).seasonNumber)
        for (invalid in listOf<Any>(0, -3, 1.5, "3", 2147483648L)) {
            row.put("seasonNumber", invalid)
            assertNull(BrinkCatalogCodec.episode(row, header).seasonNumber)
        }
    }

    @Test fun portableBackupRoundTripPreservesSeasonAndStrictlyRejectsInvalidTypes() {
        val episode = parsed(rss("<i:season>5</i:season>"))
        val fullShow = show.copy(episodes = listOf(episode))
        val backup = JSONObject().put("format", "brink-android").put("version", 1)
            .put("catalog", JSONArray().put(BrinkCatalogCodec.legacyShow(fullShow)))
            .put("progress", JSONObject().put("history", JSONArray()).put("completed", JSONArray()).put("total", 0))
        listOf("liked", "followed", "queue", "bookmarks", "playlists").forEach { backup.put(it, JSONArray()) }
        val audioDirectory = File(System.getProperty("java.io.tmpdir"), "brink-season-fixture")
        BrinkBackup.validateDocument(backup, audioDirectory)
        val restored = BrinkCatalogCodec.legacyShow(JSONObject(backup.toString()).getJSONArray("catalog").getJSONObject(0))
        assertEquals(episode.id, restored.episodes.single().id)
        assertEquals(5, restored.episodes.single().seasonNumber)
        val encoded = backup.getJSONArray("catalog").getJSONObject(0).getJSONArray("episodes").getJSONObject(0)
        for (invalid in listOf<Any>(0, -1, 2.5, "2", true, 2147483648L)) {
            encoded.put("seasonNumber", invalid)
            assertTrue(invalid.toString(), runCatching { BrinkBackup.validateDocument(backup, audioDirectory) }.isFailure)
        }
        encoded.put("seasonNumber", JSONObject.NULL)
        BrinkBackup.validateDocument(backup, audioDirectory)
        encoded.remove("seasonNumber")
        BrinkBackup.validateDocument(backup, audioDirectory)
    }
}
