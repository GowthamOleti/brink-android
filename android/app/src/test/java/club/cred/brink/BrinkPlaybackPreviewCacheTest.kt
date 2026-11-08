package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkPlaybackPreviewCacheTest {
    private val source = BrinkPlaybackPreviewCache.Source(1, 2)
    private fun episode(id: String) = Episode(id, "show", "Older episode", "Show", "x".repeat(20_000),
        "https://example.com/$id.mp3", 123, "", 0, transcriptUrls = listOf("https://example.com/transcript"),
        chapters = listOf(Chapter(0, "One")), notesHtml = "rich notes")
    @Test fun olderActiveItemRetainsPlayerMetadataWithoutRichDetailBodies() {
        val cache = BrinkPlaybackPreviewCache()
        cache.put(episode("outside-visible-window"), source)
        val result = requireNotNull(cache.get("outside-visible-window", source))
        assertEquals("Older episode", result.title)
        assertEquals(123L, result.durationSeconds)
        assertEquals(listOf("https://example.com/transcript"), result.transcriptUrls)
        assertEquals(1024, result.description.length)
        assertTrue(result.chapters.isEmpty()); assertTrue(result.notesHtml.isEmpty()); assertFalse(result.detailsLoaded)
    }
    @Test fun restoredOrReplacedCataloguesCannotReuseOldArtworkForTheSameId() {
        val cache = BrinkPlaybackPreviewCache()
        cache.put(episode("same"), source)
        assertNull(cache.get("same", source.copy(epoch = 3)))
        cache.put(episode("same"), source)
        assertNull(cache.get("same", source.copy(libraryRevision = 4)))
    }
    @Test fun cacheBoundsRetainedPreviewsAndRefreshesExistingIdentity() {
        val cache = BrinkPlaybackPreviewCache(2)
        cache.put(episode("a"), source); cache.put(episode("b"), source)
        cache.put(episode("a").copy(title = "Updated"), source); cache.put(episode("c"), source)
        assertNull(cache.get("b", source))
        assertEquals("Updated", cache.get("a", source)?.title)
        assertNotNull(cache.get("c", source))
    }
}
