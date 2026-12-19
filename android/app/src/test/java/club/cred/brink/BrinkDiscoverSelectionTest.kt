package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkDiscoverSelectionTest {
    @Test fun designReplacesTechnologyAndTheActivePillCanBeCleared() {
        val technology = brinkToggleDiscoverGenre(null, 1318)
        assertEquals(1318, technology)
        val design = brinkToggleDiscoverGenre(technology, 1402)
        assertEquals(1402, design)
        assertNull(brinkToggleDiscoverGenre(design, 1402))
        assertNull(brinkToggleDiscoverGenre(design, null))
    }

    @Test fun categoryKeepsChartOrderAndDeduplicatesShowsAndFeeds() {
        fun row(rank: Int, id: String, feed: String) = BrinkRankedShow(rank,
            Show(id, id, "", "", "", 0, emptyList(), feedUrl = feed))
        val first = row(1, "one", "https://example.com/one")
        val second = row(2, "two", "https://example.com/two")
        val third = row(4, "three", "https://example.com/three")
        val alias = second.copy(show = second.show.copy(id = "alias"))
        assertEquals(listOf(first, second, third),
            brinkDistinctDiscoverRows(listOf(first, second, first.copy(rank = 2), alias, third)))
    }
}
