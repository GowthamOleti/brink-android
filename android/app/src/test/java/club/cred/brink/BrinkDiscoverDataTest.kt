package club.cred.brink

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkDiscoverDataTest {
    private val day = 86_400_000L
    private val now = 1_800_000_000_000L

    private fun episode(name: String, daysOld: Double, audio: String = "https://cdn.example.com/$name.mp3") =
        BrinkRemoteEpisode(name, "Show $name", "https://feeds.example.com/$name.xml", "guid-$name", audio,
            now - (daysOld * day).toLong(), 1_800_000, "", emptyList())

    private fun show(publisher: String, id: String = publisher) =
        Show(id, id, publisher, "", "", 0, emptyList(), feedUrl = "https://feeds.example.com/$id.xml")

    @Test fun networkMarketsIncludeInternationalShowsWithoutRepeatingStorefronts() {
        val ted = BrinkPodcastNetworks.network("ted")!!
        val ivm = BrinkPodcastNetworks.network("ivm-podcasts")!!
        assertEquals(listOf("US", "GB", "IN"), BrinkPodcastNetworks.markets(ted, "in"))
        assertEquals(listOf("IN", "US", "GB"), BrinkPodcastNetworks.markets(ivm, "us"))
        val shows = listOf(1L to show("TED", "a"), 1L to show("TED", "a"), 2L to show("TED", "b"))
        assertEquals(listOf("a", "b"), BrinkPodcastNetworks.shelf(ted, shows).map { it.id })
    }

    @Test fun networkGenresCountDistinctShowsAndUsePrimaryCategories() {
        val rows = listOf(
            show("a").copy(category = "Design", genres = listOf("Design", "design", " Podcasts ", "Arts")),
            show("b").copy(category = "arts"),
            show("c").copy(category = "Technology", genres = listOf("Podcast", "")),
        )
        assertEquals(listOf("Arts", "Design", "Technology"), BrinkPodcastNetworks.topGenres(rows))
        assertTrue(BrinkPodcastNetworks.topGenres(emptyList()).isEmpty())
    }

    @Test fun networkDirectoryHasUniqueRoutesAndConsistentPublisherFilters() {
        val networks = BrinkPodcastNetworks.all
        assertEquals(networks.size, networks.distinctBy { it.id }.size)
        for (network in networks) {
            assertEquals(network, BrinkPodcastNetworks.network(network.id))
            for (alias in network.aliases) {
                val shows = listOf(show(alias))
                assertEquals(shows, BrinkPodcastNetworks.filter(shows, network.id))
                assertTrue(BrinkPodcastNetworks.facets(shows).contains(network to 1))
            }
        }
        assertFalse(BrinkPodcastNetworks.network("bbc")!!.matches("BBC Radio 4"))
        assertTrue(BrinkPodcastNetworks.network("the-indian-express")!!.matches("Express Audio"))
    }

    @Test fun trendingScoreBalancesChartRankAgainstFreshness() {
        // Rank 1 at 10 days: 1 × (1 − 10/21) ≈ 0.52. Rank 4 today: 0.5 × 1 = 0.5. Rank 2 at 1 day: 0.707 × 0.952 ≈ 0.67.
        val ranked = BrinkDiscoverData.score(listOf(1 to episode("a", 10.0), 4 to episode("d", 0.0), 2 to episode("b", 1.0)), now)
        assertEquals(listOf("b", "a", "d"), ranked.map { it.title })
    }

    @Test fun trendingScoreDropsStaleDuplicateAndUnplayableEpisodes() {
        val ranked = BrinkDiscoverData.score(listOf(
            1 to episode("old", 22.0),
            2 to episode("fresh", 0.5),
            3 to episode("copy", 0.5, audio = "https://cdn.example.com/FRESH.mp3"),
            4 to episode("silent", 0.5, audio = "").copy(guid = ""),
        ), now)
        assertEquals(listOf("fresh"), ranked.map { it.title })
    }

    @Test fun trendingScoreKeepsTheTopTen() {
        val ranked = BrinkDiscoverData.score((1..15).map { it to episode("e$it", 0.0) }, now)
        assertEquals((1..10).map { "e$it" }, ranked.map { it.title })
    }

    private val chart = (1..30).map { BrinkRankedShow(it, show("Show", it.toString())) }

    @Test fun fillsGapsFromLaterShowsAfterStaleAndFailedLookups() = runBlocking {
        val rows = BrinkDiscoverData.trendingEpisodes(chart, false, now) {
            when (it.id.toInt()) {
                in 1..5 -> error("Unavailable")
                in 6..9 -> episode(it.id, 22.0)
                else -> episode(it.id, 1.0)
            }
        }
        assertEquals((10..19).map(Int::toString), rows.map { it.title })
    }

    @Test fun fullTrendingListSkipsTheSecondBatch() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        BrinkDiscoverData.trendingEpisodes(chart, false, now) {
            calls.incrementAndGet()
            episode(it.id, 1.0)
        }
        assertEquals(BrinkDiscoverData.TRENDING_SEEDS, calls.get())
    }

    @Test fun constrainedPhonesCanFillTenSlotsWithBoundedRequests() = runBlocking {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val rows = BrinkDiscoverData.trendingEpisodes(chart, true, now) {
            calls.incrementAndGet()
            episode(it.id, 1.0)
        }
        assertEquals(10, rows.size)
        assertEquals(2 * BrinkDiscoverData.TRENDING_SEEDS_CONSTRAINED, calls.get())
    }

    @Test(expected = IllegalStateException::class)
    fun totalOutageIsNotAnEmptyChart() {
        runBlocking { BrinkDiscoverData.trendingEpisodes(chart, false, now) { error("Offline") } }
    }

    @Test fun networkGridHasStableKeysEvenWhenDirectoryIdsAreMissing() {
        val network = BrinkPodcastNetworks.network("npr")!!
        val shows = listOf(0L to show("NPR", "a"), 0L to show("NPR", "a"), 0L to show("NPR", "b"))
        assertEquals(listOf("a", "b"), BrinkPodcastNetworks.shelf(network, shows).map { it.id })
    }

    @Test fun networkAliasesMatchLikeIphone() {
        val ted = BrinkPodcastNetworks.network("ted")!!
        assertTrue(ted.matches("TED"))
        assertTrue(ted.matches("  TED   Audio  Collective "))
        assertFalse(ted.matches("Ted Lasso Fans"))
        val vox = BrinkPodcastNetworks.network("vox-media")!!
        assertTrue(vox.matches("Vox Media Podcast Network"))
        assertFalse(vox.matches("Vox"))
    }

    @Test fun facetsCountMatchingShowsInCatalogueOrder() {
        val shows = listOf(show("Wondery", "w1"), show("NPR", "n1"), show("Wondery", "w2"), show("Someone else"))
        assertEquals(listOf("npr" to 1, "wondery" to 2), BrinkPodcastNetworks.facets(shows).map { it.first.id to it.second })
        assertEquals(listOf("w1", "w2"), BrinkPodcastNetworks.filter(shows, "wondery").map { it.id })
        assertEquals(shows, BrinkPodcastNetworks.filter(shows, null))
    }

    @Test fun shelfFiltersDuplicatesBoundsAndPinsTheHero() {
        val npr = BrinkPodcastNetworks.network("npr")!!
        val results = listOf(10L to show("NPR", "a"), 11L to show("Not NPR", "x"), 10L to show("NPR", "a-again"),
            290783428L to show("NPR", "hero")) + (20L..40L).map { it to show("NPR", "s$it") }
        val shelf = BrinkPodcastNetworks.shelf(npr, results, limit = 5)
        assertEquals(listOf("hero", "a", "s20", "s21", "s22"), shelf.map { it.id })
    }
}
