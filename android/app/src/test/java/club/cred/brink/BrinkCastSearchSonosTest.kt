package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkCastSearchSonosTest {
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

    @Test fun directoryEpisodesHideLibraryCopiesAndFollowTheCategory() {
        val rows = BrinkRemoteEpisodes.parse(JSONObject().put("results", JSONArray().put(row()).put(row(guid = "g2", audio = "https://cdn.example.com/2.mp3"))).toString())
        val local = listOf(Episode("x", "s", "t", "Show", "", "https://cdn.example.com/2.mp3", 1, "", 0))
        assertEquals(listOf("g1"), BrinkRemoteEpisodes.visible(rows, local, "All").map { it.guid })
        assertEquals(1, BrinkRemoteEpisodes.visible(rows, local, "technology").size)
        assertTrue(BrinkRemoteEpisodes.visible(rows, local, "News").isEmpty())
    }

    @Test fun sonosOnlyTalksToPrivateLanSpeakers() {
        val ok = "HTTP/1.1 200 OK\r\nLOCATION: http://192.168.1.20:1400/xml/device_description.xml\r\nST: urn:schemas-upnp-org:device:ZonePlayer:1\r\n\r\n"
        assertEquals("192.168.1.20", BrinkSonos.locationHost(ok))
        assertNull(BrinkSonos.locationHost(ok.replace("192.168.1.20", "8.8.8.8")))
        assertNull(BrinkSonos.locationHost(ok.replace(":1400", ":80")))
        assertNull(BrinkSonos.locationHost(ok.replace("http://", "https://")))
        assertNull(BrinkSonos.locationHost(ok.replace("192.168.1.20", "sonos.local")))
        assertNull(BrinkSonos.locationHost("HTTP/1.1 200 OK\r\n\r\n"))
        listOf("10.0.0.5", "172.16.3.4", "172.31.255.1", "192.168.0.1", "169.254.1.1").forEach { assertTrue(it, BrinkSonos.privateHost(it)) }
        listOf("172.32.0.1", "11.0.0.1", "192.169.0.1", "1.2.3", "10.0.0.256", "10.0.0.1.2", "localhost").forEach { assertFalse(it, BrinkSonos.privateHost(it)) }
        assertEquals("Kitchen & Bar", BrinkSonos.roomName("<root><device><roomName>Kitchen &amp; Bar</roomName></device></root>"))
        assertEquals("Fallback", BrinkSonos.roomName("<friendlyName>Fallback</friendlyName>"))
    }

    @Test fun sonosClockAndSoapPayloadsAreEscaped() {
        assertEquals("1:02:03", BrinkSonos.clock(3_723_400)); assertEquals("0:00:00", BrinkSonos.clock(-5))
        assertEquals(3_723_000L, BrinkSonos.parseClock("1:02:03")); assertEquals(5_000L, BrinkSonos.parseClock("0:00:05.250"))
        assertNull(BrinkSonos.parseClock("NOT_IMPLEMENTED")); assertNull(BrinkSonos.parseClock("0:61:00"))
        val didl = BrinkSonos.didl(episode())
        assertTrue(didl.contains("<dc:title>A &amp; B &lt;live&gt;</dc:title>"))
        assertTrue(didl.contains("Show &quot;One&quot;"))
        assertTrue(didl.contains("https://cdn.example.com/a.mp3?x=1") && didl.contains("http-get:*:audio/mpeg:*"))
        val envelope = BrinkSonos.envelope("SetAVTransportURI", listOf("CurrentURIMetaData" to didl))
        assertTrue(envelope.contains("<CurrentURIMetaData>&lt;DIDL-Lite") && !envelope.contains("<CurrentURIMetaData><DIDL"))
        assertTrue(envelope.contains("<InstanceID>0</InstanceID>"))
        assertTrue(runCatching { BrinkSonos.play(BrinkSonosSpeaker("x", "192.168.1.2"), episode(audio = "file:///a.mp3"), 0) }.isFailure)
    }

    @Test fun sonosResponsesDechunkAndMapErrors() {
        assertEquals("<ok/>", BrinkSonos.response("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\n<ok/>".toByteArray()))
        assertEquals("<a>hello</a>", BrinkSonos.response("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\n<a>he\r\n7\r\nllo</a>\r\n0\r\n\r\n".toByteArray()))
        val grouped = runCatching { BrinkSonos.response("HTTP/1.1 500 Error\r\n\r\n<errorCode>800</errorCode>".toByteArray()) }.exceptionOrNull()
        assertEquals(BrinkNotice.text(R.string.brink_ui2_sonos_group_leader), grouped?.brinkNotice())
        assertTrue(runCatching { BrinkSonos.response("garbage".toByteArray()) }.isFailure)
    }
}
