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
                BrinkBookmarkSort.Timestamp -> bookmarks.indices.sortedWith(compareBy<Int> { bookmarks[it].positionMs }.thenBy { it })
                BrinkBookmarkSort.Episode -> bookmarks.indices.sortedWith(compareBy<Int> { bookmarks[it].episodeId }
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

    @Test fun searchFindsExcerptsAndTitlesAndSavedTextFilterIsIndependent() {
        val bookmarks = listOf(Bookmark("a", 1, note = "Personal note"), Bookmark("b", 2, excerpt = "A memorable passage"), Bookmark("c", 3),
            Bookmark("d", 4, title = "Café économique"))
        fun find(text: String, filter: BrinkSavedTextFilter = BrinkSavedTextFilter.All) = BrinkBookmarkQueries.index(bookmarks,
            BrinkBookmarkQuery(text = text, savedText = filter, sort = BrinkBookmarkSort.Oldest),
            readPreview = { episode(it, title = if (it == "c") "Astronomy" else "Episode") })
            .map { bookmarks[it].episodeId }
        assertEquals(listOf("b"), find("  MEMORABLE "))
        assertEquals(listOf("c"), find("astronomy"))
        assertEquals(listOf("a"), find("note", BrinkSavedTextFilter.WithText))
        assertEquals(listOf("b"), find("memorable", BrinkSavedTextFilter.WithText))
        assertEquals(listOf("c", "d"), find("", BrinkSavedTextFilter.WithoutText))
        // Every word, anywhere, accents ignored: "cafe" in the title and "episode" in the episode title.
        assertEquals(listOf("d"), find("cafe episode"))
        assertTrue(find("cafe astronomy").isEmpty())
    }

    @Test fun episodeSortGroupsShowsThenNewestEpisodeFirst() {
        val bookmarks = listOf(Bookmark("old", 5_000), Bookmark("new", 9_000), Bookmark("other", 1), Bookmark("new", 1_000))
        val rows = mapOf("old" to episode("old", "b").copy(publishedAt = 10), "new" to episode("new", "b").copy(publishedAt = 20),
            "other" to episode("other", "a"))
        val order = BrinkBookmarkQueries.index(bookmarks, BrinkBookmarkQuery(sort = BrinkBookmarkSort.Episode), readPreview = rows::get)
        assertEquals(listOf(2, 3, 1, 0), order.toList())
    }

    @Test fun folderFilteringCombinesWithNotesAndSearchBeforeLoadingPreviews() {
        val bookmarks = listOf(Bookmark("a", 1, "Personal note"), Bookmark("b", 2, "Note"), Bookmark("c", 3))
        var reads = 0
        val index = BrinkBookmarkQueries.index(bookmarks,
            BrinkBookmarkQuery(text = "note", savedText = BrinkSavedTextFilter.WithText, folderId = "ideas"),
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
        val query = BrinkBookmarkQuery(sort = BrinkBookmarkSort.Episode)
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
