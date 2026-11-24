package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class BrinkBookmarkQueryTest {
    private fun episode(id: String, showId: String = "show", title: String = "Episode $id") = Episode(
        id, showId, title, "Show $showId", "", "https://example.com/$id.mp3", 3600, "", 0,
        feedUrl = "https://example.com/$showId/feed", detailsLoaded = false)

    @Test fun everySortPagesWithoutDuplicatesOrLostTimestampTies() {
        val bookmarks = (0 until 205).map { Bookmark("${it % 7}", (it % 4) * 1000L) }
        for (sort in BrinkBookmarkSort.entries) {
            val query = BrinkBookmarkQuery(sort = sort)
            var after: BrinkBookmarkKey? = null
            val found = mutableListOf<Int>()
            do {
                val page = BrinkBookmarkQueries.page(bookmarks, query, after, readPreview = { episode(it) })
                assertEquals(205, page.total)
                assertTrue(page.entries.size <= BrinkBookmarkQueries.PAGE_SIZE)
                found += page.entries.map { it.sourceIndex }
                after = page.next
            } while (after != null)
            val expected = when (sort) {
                BrinkBookmarkSort.Newest -> bookmarks.indices.reversed().toList()
                BrinkBookmarkSort.Oldest -> bookmarks.indices.toList()
                BrinkBookmarkSort.Timestamp -> bookmarks.indices.sortedWith(compareBy<Int> { "Episode ${it % 7}" }
                    .thenBy { bookmarks[it].positionMs }.thenBy { it })
            }
            assertEquals(sort.name, expected, found)
        }
    }

    @Test fun showScopeUsesDurablePreviewsAndIncludesArchivedOrCompletedMoments() {
        // The screen's 40-episode window is deliberately not an input: bookmarked older IDs resolve directly.
        val bookmarks = listOf(Bookmark("older", 3000), Bookmark("other", 2000), Bookmark("missing", 1000))
        val rows = mapOf("older" to episode("older"), "other" to episode("other", "different"))
        val page = BrinkBookmarkQueries.page(bookmarks, BrinkBookmarkQuery(showId = "show"), readPreview = rows::get)
        assertEquals(listOf("older"), page.entries.map { it.bookmark.episodeId })
        assertEquals(1, page.total)
        assertNull(page.next)
        val global = BrinkBookmarkQueries.page(bookmarks, BrinkBookmarkQuery(), readPreview = rows::get)
        assertEquals(3, global.total)
        assertEquals("missing", global.entries.first().bookmark.episodeId)
        assertNull(global.entries.first().episode)
    }

    @Test fun searchFindsExcerptsAndTitlesAndNotesOnlyRemainsIndependent() {
        val bookmarks = listOf(Bookmark("a", 1, note = "Personal note"), Bookmark("b", 2, excerpt = "A memorable passage"), Bookmark("c", 3))
        fun find(text: String, notes: Boolean = false) = BrinkBookmarkQueries.page(bookmarks,
            BrinkBookmarkQuery(text = text, notesOnly = notes), readPreview = { episode(it, title = if (it == "c") "Astronomy" else "Episode") })
            .entries.map { it.bookmark.episodeId }
        assertEquals(listOf("b"), find("  MEMORABLE "))
        assertEquals(listOf("c"), find("astronomy"))
        assertEquals(listOf("a"), find("note", true))
        assertTrue(find("memorable", true).isEmpty())
    }

    @Test fun repeatedEpisodesUseBoundedPreviewCacheAndDoNotReadRichBodies() {
        val bookmarks = (0..2000).map { Bookmark("episode", it * 1000L) }
        var reads = 0
        val page = BrinkBookmarkQueries.page(bookmarks, BrinkBookmarkQuery(), readPreview = { reads++; episode(it) })
        assertEquals(1, reads)
        assertEquals(2001, page.total)
        assertEquals(40, page.entries.size)
        assertTrue(runCatching { BrinkBookmarkQueries.page(bookmarks, BrinkBookmarkQuery(), readPreview = { episode(it).copy(detailsLoaded = true) }) }.isFailure)
        assertTrue(runCatching { BrinkBookmarkQueries.page(bookmarks, BrinkBookmarkQuery(), readPreview = { episode("wrong") }) }.isFailure)
    }

    @Test fun cancellationOrReplacementAbortsBeforePublishingAnyPage() {
        var checks = 0
        val failure = runCatching {
            BrinkBookmarkQueries.page((0..1000).map { Bookmark("$it", 0) }, BrinkBookmarkQuery(),
                readPreview = { episode(it) }, checkActive = { if (++checks == 33) throw CancellationException("Library replaced") })
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(33, checks)
    }
}
