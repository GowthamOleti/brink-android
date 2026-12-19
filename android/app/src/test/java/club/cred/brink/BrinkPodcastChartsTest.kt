package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkPodcastChartsTest {
    @Test fun homeFoldersUseOnlySelectedGenresUpToFive() {
        val genres = BrinkPodcastCharts.homeGenres(setOf("Tech", "Cybersecurity", "Design", "Gaming"))
        assertEquals(listOf(1318, 1402, 1509), genres.map { it.genre })
        assertEquals(0, BrinkPodcastCharts.homeGenres(emptySet()).size)
        assertEquals(5, BrinkPodcastCharts.homeGenres(BrinkOnboardingPolicy.allTopics.map { it.name }.toSet()).size)
    }

    @Test fun recommendationsExcludeFollowedIdsAndAlternateFeedUrls() {
        val saved = show("1", "feed")
        val other = show("2", "other")
        val filter = BrinkHomeExclusions(listOf(saved, other), setOf(saved.id))
        val chart = listOf(show("1", "new"), show("3", "feed/"), other)
            .mapIndexed { index, show -> BrinkRankedShow(index + 1, show) }
        assertEquals(listOf(chart.last()), filter.recommendations(chart))
        assertEquals(true, filter.excludes("http://EXAMPLE.com/feed/"))
        assertEquals(false, filter.excludes(other.feedUrl))
    }

    @Test fun worldwideChartsMixRanksAndKeepEarlierPagesStable() {
        val markets = BrinkPodcastCharts.globalMarkets("in")
        assertEquals("in", markets.first())
        assertEquals(BrinkRegions.codes.toSet(), markets.toSet())
        assertEquals(markets.distinct(), markets)
        val followed = show("1", "saved")
        val excluded = BrinkHomeExclusions(listOf(followed), setOf(followed.id))
        val charts = markets.mapIndexed { i, _ ->
            listOf(BrinkRankedShow(1, show("a$i", "a$i")), BrinkRankedShow(2, show("b$i", "b$i")),
                BrinkRankedShow(3, show("c$i", "saved/")), BrinkRankedShow(4, show("d$i", "shared/")),
                BrinkRankedShow(5, show("a0", "duplicate$i")))
        }
        val first = BrinkPodcastCharts.globalShows(charts.take(BrinkPodcastCharts.MarketsPerPage), excluded)
        val all = BrinkPodcastCharts.globalShows(charts, excluded)
        assertEquals(first, all.take(first.size))
        assertEquals(listOf("Show d0", "Show a0", "Show a1"), all.take(3).map { it.show.title })
        assertEquals(markets.size * 2 + 1, all.size)
        assertEquals(emptyList<BrinkRankedShow>(), BrinkPodcastCharts.globalShows(listOf(emptyList()), excluded))
    }

    @Test fun widespreadHitsLeadRegionalNumberOnesAndDuplicatesOnlyVoteOnce() {
        val local = show("local", "local")
        val hit = show("hit", "hit")
        val regional = show("regional", "regional")
        val charts = listOf(
            listOf(BrinkRankedShow(1, local), BrinkRankedShow(2, local)),
            listOf(BrinkRankedShow(1, regional), BrinkRankedShow(4, hit)),
            listOf(BrinkRankedShow(5, show("alias", "hit/"))),
        )
        val rows = BrinkPodcastCharts.globalShows(charts, BrinkHomeExclusions(emptyList(), emptySet()))
        assertEquals(listOf(hit, local, regional), rows.map { it.show })
        assertEquals(listOf(1, 2, 3), rows.map { it.rank })
    }

    @Test fun rankingSurvivesUnorderedLookupMissingMetadataAndDuplicateFeeds() {
        val ranks = BrinkPodcastCharts.legacyRanks("""
            {"feed":{"entry":[
                {"id":{"attributes":{"im:id":"251"}}},
                {},
                {"id":{"attributes":{"im:id":"252"}}},
                {"id":{"attributes":{"im:id":"253"}}},
                {"id":{"attributes":{"im:id":"254"}}}
            ]}}
        """.trimIndent())
        val first = show("251", "same-feed")
        val duplicate = show("253", "same-feed")
        val last = show("254", "another-feed")

        val chart = BrinkPodcastCharts.ranked(ranks, listOf(last, duplicate, first, show("300", "unranked")))

        assertEquals(listOf(BrinkRankedShow(1, first), BrinkRankedShow(5, last)), chart)
    }

    @Test fun currentFeedKeepsTheFirstPositionForRepeatedIds() {
        val ranks = BrinkPodcastCharts.currentRanks("""{"feed":{"results":[{"id":"21"},{"id":"21"},{"id":"11"}]}}""")
        assertEquals(listOf("21" to 1, "11" to 3), ranks.toList())
    }

    @Test fun profileTopicsOnlyProduceDistinctMatchingAppleCategories() {
        assertEquals(
            listOf(1318, 1402, 1509, 1487),
            BrinkPodcastCharts.categories(setOf("Tech", "AI", "Design", "Gaming", "History", "Cybersecurity")).map { it.genre },
        )
        assertEquals(emptyList<BrinkChartCategory>(), BrinkPodcastCharts.categories(emptySet()))
    }

    @Test fun likesCountEpisodesOncePerGenreAndPreferSpecificCategoriesOverTheirParents() {
        val shows = listOf(
            show("1", "health").copy(category = "Health & Fitness", genres = listOf("Health & Fitness > Mental Health", " mental health ")),
            show("2", "history").copy(category = "History"),
            show("3", "technology").copy(category = "Podcast", genres = listOf("TECHNOLOGY", "Podcasts")),
            show("4", "unknown").copy(category = "Unrecognized genre"),
            show("5", "local").copy(id = "local-files", category = "History"),
        )
        val likes = sequenceOf("itunes-1", "itunes-1", "itunes-2", "itunes-3", "itunes-4", "deleted-show", "local-files")

        assertEquals(mapOf(1517 to 2, 1487 to 1, 1318 to 1), BrinkPodcastCharts.likedGenreCounts(shows, likes) {})
    }

    @Test fun selectedTopicsStayFirstAndLikesAddOnlyTheStrongestDistinctShelves() {
        val likedGenres = mapOf(1318 to 20, 1517 to 4, 1301 to 3, 1487 to 3, 1533 to 1)
        assertEquals(listOf("Technology", "Design", "Mental Health", "Arts", "History"),
            BrinkPodcastCharts.categories(setOf("Tech", "Design"), likedGenres).map { it.name })
        assertEquals(listOf("Technology", "Mental Health", "Arts"),
            BrinkPodcastCharts.categories(emptySet(), likedGenres).map { it.name })
        assertEquals(listOf("Technology", "Design"),
            BrinkPodcastCharts.categories(setOf("Tech", "Design"), emptyMap()).map { it.name })
    }

    private fun show(id: String, feed: String) =
        Show("itunes-$id", "Show $id", "", "", "", 1, emptyList(), "https://example.com/$feed")
}
