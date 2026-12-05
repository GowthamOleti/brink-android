package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class BrinkCatalogCodecTest {
    private fun episode(id: String = "episode", notes: String = "<p>Notes 😀 हिन्दी తెలుగు</p>") =
        Episode(id, "show", "Episode", "Show", "Plain description", "https://example.com/audio.mp3", 3600, "Nov 8", R.drawable.brink_podcast_placeholder,
            artworkUrl = "https://example.com/episode.jpg", feedUrl = "https://example.com/feed", guid = "opaque:guid|😀", publishedAt = 123456,
            transcriptUrls = listOf("https://example.com/transcript.vtt"),
            chapters = listOf(Chapter(1000, "Topic", "https://example.com/article", "https://example.com/chapter.jpg")),
            link = "https://example.com/episode", chaptersUrl = "https://example.com/chapters.json", notesHtml = notes)
    private fun show(episodes: List<Episode>) = Show("show", "Show", "Publisher", "Technology", "Description", R.drawable.brink_podcast_placeholder,
        episodes, "https://example.com/feed", "https://example.com/show.jpg")

    @Test fun separateHeaderAndEpisodeRoundtripEveryFieldWithoutRewritingStableIds() {
        val original = show(listOf(episode())).copy(genres = listOf("Technology", "Business"))
        val header = BrinkCatalogCodec.header(original)
        assertFalse(header.has("episodes"))
        val record = BrinkCatalogCodec.episode(original.episodes.single())
        val decoded = BrinkCatalogCodec.show(header, listOf(BrinkCatalogCodec.episode(record)))
        assertEquals(original, decoded)
        assertEquals("opaque:guid|😀", decoded.episodes.single().guid)
        assertTrue(BrinkCatalogCodec.show(header.apply { remove("genres") }, emptyList()).genres.isEmpty())
    }
    @Test fun aLargeCatalogSerializesAsBoundedIndependentRecordsNotOneHugeJsonArray() {
        val notes = "a".repeat(24_000)
        val original = show(List(900) { episode("episode-$it", notes) })
        val emptyHeader = BrinkCatalogCodec.header(original.copy(episodes = emptyList())).toString()
        assertEquals(emptyHeader, BrinkCatalogCodec.header(original).toString())
        var totalEncoded = 0L
        var largestRecord = 0
        original.episodes.forEach { item ->
            val fragment = BrinkCatalogCodec.episode(item).toString()
            totalEncoded += fragment.length
            largestRecord = maxOf(largestRecord, fragment.length)
            assertEquals(item, BrinkCatalogCodec.episode(JSONObject(fragment)))
        }
        assertTrue("Fixture must reproduce a >20 MB aggregate", totalEncoded > 20_000_000)
        assertTrue("Each serialized frame must remain one episode", largestRecord < 30_000)
    }
    @Test fun oldOptionalChapterArtworkAndNotesFieldsRemainOptional() {
        val original = show(listOf(episode()))
        val legacy = BrinkCatalogCodec.legacyShow(original)
        val item = legacy.getJSONArray("episodes").getJSONObject(0)
        item.remove("notesHtml")
        item.getJSONArray("chapters").getJSONObject(0).remove("artworkUrl")
        val decoded = BrinkCatalogCodec.legacyShow(legacy).episodes.single()
        assertEquals("", decoded.notesHtml); assertEquals("", decoded.chapters.single().artworkUrl)
        assertEquals(original.episodes.single().id, decoded.id)
        assertEquals(original.episodes.single().chapters.single().url, decoded.chapters.single().url)
    }
    @Test fun legacyTextIsNotSilentlyTruncatedDuringStructuredMigration() {
        val oversizedLegacy = "x".repeat(200_010)
        val item = episode(notes = oversizedLegacy)
        assertEquals(oversizedLegacy, BrinkCatalogCodec.episode(BrinkCatalogCodec.episode(item)).notesHtml)
    }
    @Test fun onlyNewPublisherTextIsCappedWithoutSplittingSupplementaryUnicode() {
        assertEquals("a", BrinkRepository.boundedPublisherText("a😀b", 2))
        assertEquals("a😀", BrinkRepository.boundedPublisherText("a😀b", 3))
        assertEquals("abcd", BrinkRepository.boundedPublisherText("abcdef", 4))
        val unchanged = "Already bounded"
        assertSame(unchanged, BrinkRepository.boundedPublisherText(unchanged, 20_000))
    }
    @Test fun missingRequiredEpisodeIdentityStillFailsInsteadOfSynthesizingNewHistoryIds() {
        val invalid = BrinkCatalogCodec.episode(episode()).apply { remove("showId") }
        assertTrue(runCatching { BrinkCatalogCodec.episode(invalid) }.isFailure)
    }
    @Test fun browsePreviewsOmitRichPayloadsWithoutChangingTheFullRecord() {
        val original = episode(notes = "<p>" + "rich notes ".repeat(20_000) + "</p>").copy(description = "body ".repeat(1000))
        val raw = BrinkCatalogCodec.episode(original).put("unknownFutureRichBody", "x".repeat(100_000))
        val preview = BrinkCatalogCodec.preview(raw)
        assertTrue(preview.getString("description").length <= 500)
        assertEquals("", preview.getString("notesHtml")); assertEquals(0, preview.getJSONArray("chapters").length())
        assertFalse(preview.has("unknownFutureRichBody"))
        val browse = BrinkCatalogCodec.episode(preview, detailsLoaded = false)
        assertFalse(browse.detailsLoaded); assertEquals(original.id, browse.id); assertEquals(original.audio, browse.audio)
        assertEquals(original.transcriptUrls, browse.transcriptUrls)
        assertEquals(original, BrinkCatalogCodec.episode(raw))
        val ui = BrinkCatalogCodec.uiEpisode(original)
        assertFalse(ui.detailsLoaded); assertSame(ui, BrinkCatalogCodec.uiEpisode(ui))
        assertEquals("", ui.notesHtml); assertTrue(ui.chapters.isEmpty())
    }

    @Test fun oldForeignPublisherFallbackIsRepairedOnReadWithoutChangingIdentityOrRemoteArtwork() {
        val original = show(listOf(episode()))
        val header = BrinkCatalogCodec.header(original).put("artwork", R.drawable.vergecast)
        val row = BrinkCatalogCodec.episode(original.episodes.single()).put("artwork", R.drawable.vergecast)
        val repaired = BrinkCatalogCodec.show(header, listOf(BrinkCatalogCodec.episode(row)))
        assertEquals(original, repaired)
    }
    @Test fun seededArtworkComesFromOwnerNotBuildSpecificResourceIntegers() {
        for (id in listOf("vergecast", "masters", "dailybreak", "global-news", "local-files")) {
            val header = BrinkCatalogCodec.header(show(emptyList())).put("id", id).put("artwork", -123)
            assertEquals(BrinkArtworkFallback.forShow(id), BrinkCatalogCodec.show(header, emptyList()).artwork)
        }
        assertEquals(R.drawable.brink_podcast_placeholder, BrinkArtworkFallback.forShow("global-news"))
    }

    @Test fun savedHeadersDecodeNamedAndNumericEntitiesInTheirDescription() {
        // A header saved before the parser decoded every entity, as a search preview reads it.
        val header = BrinkCatalogCodec.header(show(emptyList()).copy(
            description = "Lenny&nbsp;interviews world-class product leaders &#8212; it&rsquo;s &#x2018;the&#x2019; show &amp; more"))
        assertEquals("Lenny interviews world-class product leaders — it’s ‘the’ show & more",
            BrinkCatalogCodec.show(header, emptyList()).description)
        assertEquals("Plain & simple", BrinkCatalogCodec.headerDescription("Plain & simple"))
        assertEquals("Unknown &bogus; stays", BrinkCatalogCodec.headerDescription("Unknown &bogus; stays"))
        assertEquals("Two words", BrinkCatalogCodec.headerDescription("Two&nbsp; words"))
    }
}
