package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkDiscoverSelectionTest {
    @Test fun curiosityTopicsPrioritizeInterestsAndFillFiveDistinctSlots() {
        val defaults = BrinkPodcastCharts.discoveryTopics(emptyList())
        assertEquals(listOf("Science", "Comedy", "History", "Music", "Design"), defaults.map { it.name })
        val picked = listOf(1489, 1533, 1489).mapNotNull(BrinkPodcastCharts::category)
        assertEquals(listOf(1489, 1533, 1303, 1487, 1310), BrinkPodcastCharts.discoveryTopics(picked).map { it.genre })
        val all = BrinkPodcastCharts.mainCategories()
        assertEquals(all.take(5), BrinkPodcastCharts.discoveryTopics(all))
    }

    @Test fun emptySingleAndMultipleSelectionsToggleIndependently() {
        val initial = emptyList<Int>()
        val single = brinkToggleDiscoverGenre(initial, 1303)
        assertEquals(listOf(1303), single)
        val multiple = brinkToggleDiscoverGenre(single, 1489)
        assertEquals(listOf(1303, 1489), multiple)
        assertEquals(listOf(1489), brinkToggleDiscoverGenre(multiple, 1303))
        assertTrue(brinkToggleDiscoverGenre(single, 1303).isEmpty())
        assertTrue(brinkToggleDiscoverGenre(multiple, null).isEmpty())
    }

    @Test fun selectedChartsKeepTheirOrderAndDeduplicateIdenticalShowsAndFeeds() {
        val comedy = BrinkPodcastCharts.category(1303)!!
        val news = BrinkPodcastCharts.category(1489)!!
        fun row(rank: Int, id: String, feed: String) = BrinkRankedShow(rank,
            Show(id, id, "", "", "", 0, emptyList(), feedUrl = feed))
        val first = row(1, "one", "https://example.com/one")
        val second = row(2, "two", "https://example.com/two")
        val third = row(4, "three", "https://example.com/three")
        val shelves = mapOf<Int?, BrinkChartShelf>(
            null to BrinkChartShelf(listOf(third)),
            comedy.genre to BrinkChartShelf(listOf(first, second)),
            news.genre to BrinkChartShelf(listOf(first.copy(rank = 2), second.copy(show = second.show.copy(id = "alias")), third)),
        )
        assertTrue(brinkDistinctDiscoverShelves(emptyList(), shelves).isEmpty())
        assertEquals(shelves[news.genre], brinkDistinctDiscoverShelves(listOf(news), shelves)[news.genre])
        val filtered = brinkDistinctDiscoverShelves(listOf(comedy, news), shelves)
        assertEquals(listOf(first, second), filtered[comedy.genre]?.rows)
        assertEquals(listOf(third), filtered[news.genre]?.rows)
    }
}
