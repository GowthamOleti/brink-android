package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

class BrinkYouTubeCatalogTest {
    private val now = Instant.parse("2026-11-22T00:00:00Z")

    @Test fun linksAcceptPublicYoutubeSourcesAndStripUnrelatedParameters() {
        assertEquals("https://www.youtube.com/watch?v=AbC_def-123",
            BrinkYouTubeCatalog.source("https://youtu.be/AbC_def-123?si=tracking")?.url)
        val playlist = "PL39u5ZEfYDEO5PaNRWyqloGY6zzJ1fjBa"
        assertEquals(playlist, BrinkYouTubeCatalog.source("https://www.youtube.com/playlist?list=$playlist")?.id)
        assertNull(BrinkYouTubeCatalog.source("https://youtube.com.evil.test/watch?v=AbC_def-123"))
        assertNull(BrinkYouTubeCatalog.source("https://u:p@youtube.com/watch?v=AbC_def-123"))
        assertNull(BrinkYouTubeCatalog.source("https://youtube.com/watch?v=AbC_def-123&v=ZbC_def-123"))
    }

    @Test fun uploadsRequireTheRequestedSourceAndFreshMetadataAndDeduplicateVideoIds() {
        val source = "UCEcrRXW3oEYfUctetZTAWLw"
        val json = JSONObject("""{
            "schema_version":1,"response_kind":"youtube_uploads","generated_at":"2026-11-21T23:00:00Z",
            "channel":{"id":"$source"},"videos":[
                {"id":"AbC_def-123","title":"A verified video","duration_seconds":70},
                {"id":"AbC_def-123","title":"Duplicate"},{"id":"invalid","title":"Malformed"}
            ]
        }""")
        assertEquals(listOf(BrinkYouTubeCatalog.Video("AbC_def-123", "A verified video", 70_000)),
            BrinkYouTubeCatalog.uploadsPayload(json, source, now))
        assertThrows(IllegalArgumentException::class.java) { BrinkYouTubeCatalog.uploadsPayload(json, "UCddiUEpeqJcYeBxX1IVBKvQ", now) }
        assertThrows(IllegalArgumentException::class.java) { BrinkYouTubeCatalog.uploadsPayload(json, source, now.plusSeconds(30 * 86_400L)) }
    }

    @Test fun companionRequiresAgreementOfPublisherIdentityAndRejectsGuessedMatches() {
        val episode = Episode("episode", "show", "Title", "Show", "", "https://media.example.com/e.mp3",
            10, "", 0, feedUrl = "https://feeds.example.com/show", guid = "publisher-e")
        val page = JSONObject("""{
            "schema_version":2,"response_kind":"episodes","coverage":"verified_mappings_only","revision":"r1",
            "generated_at":"2026-11-21T23:00:00Z","show_id":"show","feed_url":"https://feeds.example.com/show",
            "shows":[{"show_id":"show","feed_url":"https://feeds.example.com/show","enabled":true}],
            "videos":[{"show_id":"show","feed_url":"https://feeds.example.com/show","enabled":true,
                "episode_kind":"full","embed_status":"unknown","time_alignment":{"kind":"unknown"},
                "episode_guid":"publisher-e","audio_url":"https://media.example.com/e.mp3","youtube_video_id":"AbC_def-123"}]
        }""")
        assertEquals("AbC_def-123", BrinkYouTubeCatalog.companionPayload(page, episode, "show", now)?.id)
        assertNull(BrinkYouTubeCatalog.companionPayload(page, episode.copy(guid = "other"), "show", now))
        assertNull(BrinkYouTubeCatalog.companionPayload(page, episode.copy(audio = "https://media.example.com/wrong.mp3"), "show", now))
    }

    @Test fun directoryUsesPodcastNamesAndPrefersTheDedicatedVergecastPlaylist() {
        val match = BrinkYouTubeDirectory.matching("YouTube Vergecast").single()
        assertTrue(match.webUrl.startsWith("https://www.youtube.com/playlist?list="))
        assertTrue(BrinkYouTubeDirectory.matching("an unknown title").isEmpty())
    }
}
