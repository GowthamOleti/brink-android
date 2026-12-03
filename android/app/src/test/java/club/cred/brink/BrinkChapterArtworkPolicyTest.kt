package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkChapterArtworkPolicyTest {
    @Test fun relativeArtworkResolvesSafelyAgainstPublisherDocument() {
        assertEquals("https://example.com/images/one.jpg", BrinkChapterArtworkPolicy.resolveUrl("../images/one.jpg", "https://example.com/chapters/episode.json"))
        assertEquals("https://cdn.example.com/two.jpg", BrinkChapterArtworkPolicy.resolveUrl("//cdn.example.com/two.jpg", "https://example.com/feed"))
        assertNull(BrinkChapterArtworkPolicy.resolveUrl("file:///cover.jpg", "https://example.com/feed"))
        assertNull(BrinkChapterArtworkPolicy.resolveUrl("//user:pass@example.com/image.jpg", "https://example.com/feed"))
        assertNull(BrinkChapterArtworkPolicy.resolveUrl("image.jpg"))
    }
    @Test fun remoteArtworkEnrichesOnlyExactInlineMarkersAndRetainsPublisherTimingAndExistingArt() {
        val inline = listOf(Chapter(0, "Inline opening"), Chapter(60_000, "Inline topic", artworkUrl = "https://example.com/own.jpg"), Chapter(90_000, "Unmatched"))
        val remote = listOf(Chapter(0, "Different title", artworkUrl = "https://example.com/opening.jpg"),
            Chapter(60_000, "Remote topic", artworkUrl = "https://example.com/replacement.jpg"),
            Chapter(89_999, "Near marker", artworkUrl = "https://example.com/wrong.jpg"))
        assertTrue(BrinkChapterArtworkPolicy.needsRemoteArtwork(inline))
        val enriched = BrinkChapterArtworkPolicy.enrich(inline, remote)
        assertEquals(inline.map { it.startMs to it.title }, enriched.map { it.startMs to it.title })
        assertEquals("https://example.com/opening.jpg", BrinkChapterArtworkPolicy.activeArtwork(enriched, 59_999, 120_000))
        assertEquals("https://example.com/own.jpg", BrinkChapterArtworkPolicy.activeArtwork(enriched, 60_000, 120_000))
        assertNull(BrinkChapterArtworkPolicy.activeArtwork(enriched, 90_000, 120_000))
        assertEquals(inline, BrinkChapterArtworkPolicy.enrich(inline, emptyList()))
        assertFalse(BrinkChapterArtworkPolicy.needsRemoteArtwork(enriched.take(2)))
    }
    @Test fun activeChapterArtworkChangesAtItsRealBoundaryAndPreservesWebLinkSeparately() {
        val chapters = listOf(Chapter(0, "First", "https://example.com/article", "https://example.com/first.jpg"),
            Chapter(60_000, "Second", artworkUrl = "https://example.com/second.jpg"))
        assertEquals("https://example.com/first.jpg", BrinkChapterArtworkPolicy.activeArtwork(chapters, 59_999, 120_000))
        assertEquals("https://example.com/second.jpg", BrinkChapterArtworkPolicy.activeArtwork(chapters, 60_000, 120_000))
        assertEquals("https://example.com/article", chapters.first().url)
    }
    @Test fun adChaptersKeepTheArtworkOfTheContentBeforeThem() {
        val chapters = listOf(Chapter(0, "Ad", artworkUrl = "https://example.com/preroll.jpg"),
            Chapter(10_000, "Opening", artworkUrl = "https://example.com/opening.jpg"),
            Chapter(20_000, "Advertisement", artworkUrl = "https://example.com/sponsor.jpg"),
            Chapter(30_000, "Ad break", artworkUrl = "https://example.com/sponsor2.jpg"),
            Chapter(40_000, "Interview", artworkUrl = "https://example.com/interview.jpg"))
        assertNull(BrinkChapterArtworkPolicy.activeArtwork(chapters, 5_000, 60_000))
        assertEquals("https://example.com/opening.jpg", BrinkChapterArtworkPolicy.activeArtwork(chapters, 25_000, 60_000))
        assertEquals("https://example.com/opening.jpg", BrinkChapterArtworkPolicy.activeArtwork(chapters, 35_000, 60_000))
        assertEquals("https://example.com/interview.jpg", BrinkChapterArtworkPolicy.activeArtwork(chapters, 40_000, 60_000))
    }
    @Test fun missingChapterImageReturnsNoOverrideAndUnsafeUrlsAreRejected() {
        assertNull(BrinkChapterArtworkPolicy.activeArtwork(listOf(Chapter(0, "No image")), 500, 1000))
        for (url in listOf("file:///private/cover.jpg", "data:image/png;base64,aaa", "https://user:pass@example.com/a.jpg", "javascript:alert(1)")) {
            assertNull(BrinkChapterArtworkPolicy.remoteUrl(url))
        }
    }
    @Test fun mismatchedLoadedChaptersCannotSupplyAnotherEpisodesImage() {
        val episode = Episode("current", "show", "Episode", "Show", "", "https://example.com/audio", 120, "", 1,
            chapters = listOf(Chapter(0, "Own marker", artworkUrl = "https://example.com/own.jpg")))
        val state = BrinkState(current = episode, durationMs = 120_000, chaptersEpisodeId = "old",
            chapters = listOf(Chapter(0, "Old marker", artworkUrl = "https://example.com/old.jpg")))
        assertEquals("https://example.com/own.jpg", playerChapterArtworkUrl(episode, state, 10_000))
        assertNull(playerChapterArtworkUrl(episode.copy(id = "other"), state, 10_000))
    }
}
