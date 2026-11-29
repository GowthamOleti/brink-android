package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class BrinkBookmarkQueryTest {
    private fun episode(id: String, showId: String = "show", title: String = "Episode $id") = Episode(
        id, showId, title, "Show $showId", "", "https://example.com/$id.mp3", 3600, "", 0,
        feedUrl = "https://example.com/$showId/feed", detailsLoaded = false)

    @Test fun everySortIndexesTheWholeListWithoutDuplicatesOrLostTimestampTies() {
        val bookmarks = (0 until 205).map { Bookmark("${it % 7}", (it % 4) * 1000L) }
        for (sort in BrinkBookmarkSort.entries) {
            val query = BrinkBookmarkQuery(sort = sort)
            val found = BrinkBookmarkQueries.index(bookmarks, query, readPreview = { episode(it) }).toList()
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
        val scoped = BrinkBookmarkQueries.index(bookmarks, BrinkBookmarkQuery(showId = "show"), readPreview = rows::get)
        assertArrayEquals(intArrayOf(0), scoped)
        val global = BrinkBookmarkQueries.index(bookmarks, BrinkBookmarkQuery(), readPreview = rows::get)
        assertArrayEquals(intArrayOf(2, 1, 0), global) // The missing preview is still a saved bookmark.

    }

    @Test fun searchFindsExcerptsAndTitlesAndNotesOnlyRemainsIndependent() {
        val bookmarks = listOf(Bookmark("a", 1, note = "Personal note"), Bookmark("b", 2, excerpt = "A memorable passage"), Bookmark("c", 3))
        fun find(text: String, notes: Boolean = false) = BrinkBookmarkQueries.index(bookmarks,
            BrinkBookmarkQuery(text = text, notesOnly = notes), readPreview = { episode(it, title = if (it == "c") "Astronomy" else "Episode") })
            .map { bookmarks[it].episodeId }
        assertEquals(listOf("b"), find("  MEMORABLE "))
        assertEquals(listOf("c"), find("astronomy"))
        assertEquals(listOf("a"), find("note", true))
        assertTrue(find("memorable", true).isEmpty())
    }

    @Test fun folderFilteringCombinesWithNotesAndSearchBeforeLoadingPreviews() {
        val bookmarks = listOf(Bookmark("a", 1, "Personal note"), Bookmark("b", 2, "Note"), Bookmark("c", 3))
        var reads = 0
        val index = BrinkBookmarkQueries.index(bookmarks,
            BrinkBookmarkQuery(text = "note", notesOnly = true, folderId = "ideas"),
            readPreview = { reads++; episode(it) },
            folderFor = { if (it.episodeId != "b") "ideas" else "other" })
        assertArrayEquals(intArrayOf(0), index)
        assertEquals(1, reads)
    }

    @Test fun repeatedEpisodesUseBoundedPreviewCacheAndDoNotReadRichBodies() {
        val bookmarks = (0..2000).map { Bookmark("episode", it * 1000L) }
        var reads = 0
        val chronological = BrinkBookmarkQueries.index(bookmarks, BrinkBookmarkQuery(), readPreview = { reads++; episode(it) })
        assertEquals(0, reads)
        assertEquals(2001, chronological.size)
        val query = BrinkBookmarkQuery(sort = BrinkBookmarkSort.Timestamp)
        val timestamp = BrinkBookmarkQueries.index(bookmarks, query, readPreview = { reads++; episode(it) })
        assertEquals(1, reads)
        assertEquals(2001, timestamp.size)
        assertTrue(runCatching { BrinkBookmarkQueries.index(bookmarks, query, readPreview = { episode(it).copy(detailsLoaded = true) }) }.isFailure)
        assertTrue(runCatching { BrinkBookmarkQueries.index(bookmarks, query, readPreview = { episode("wrong") }) }.isFailure)

    }

    @Test fun cancellationOrReplacementAbortsBeforePublishingTheIndex() {
        var checks = 0
        val failure = runCatching {
            BrinkBookmarkQueries.index((0..1000).map { Bookmark("$it", 0) }, BrinkBookmarkQuery(),
                readPreview = { episode(it) }, checkActive = { if (++checks == 33) throw CancellationException("Library replaced") })
        }.exceptionOrNull()
        assertTrue(failure is CancellationException)
        assertEquals(33, checks)
    }
}
