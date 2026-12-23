package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkInboxCarouselTest {
    @Test fun latestEpisodesDefaultToSixWithoutReplacingSavedSettings() {
        val defaults = BrinkInboxSettingsCodec.decode(JSONObject())
        assertEquals(BrinkCarouselSource.NewEpisodes, defaults.carouselSource)
        assertEquals(6, defaults.carouselLimit)

        BrinkCarouselSource.entries.forEach { source ->
            val saved = defaults.copy(carouselSource = source, carouselLimit = 12)
            assertEquals(saved, BrinkInboxSettingsCodec.decode(BrinkInboxSettingsCodec.encode(saved)))
        }
    }

    @Test fun latestEpisodeRankingStopsAtSixWithMoreEligibleReleases() {
        val now = 1_800_000_000_000L
        val releases = (1..9).map { index ->
            Episode("episode-$index", "show-$index", "Episode $index", "Show $index", "",
                "https://example.org/$index.mp3", 60, "", 0, publishedAt = now - index)
        }
        val ranked = BrinkInboxPolicy.carousel(releases, setOf("episode-2"), now,
            archived = setOf("episode-4"), limit = BrinkInboxSettings().carouselLimit)
        assertEquals(listOf(1, 3, 5, 6, 7, 8).map { "episode-$it" }, ranked.map(Episode::id))
    }

    @Test fun pagerStartsOnTheFirstEpisodeWithRoomToSwipeInEachDirection() {
        assertEquals(0, brinkHomeCarouselCenterPage(0))
        assertEquals(0, brinkHomeCarouselCenterPage(1))
        for (episodeCount in 2..12) {
            val center = brinkHomeCarouselCenterPage(episodeCount)
            assertTrue(center > episodeCount)
            assertEquals(0, center % episodeCount)
            assertEquals(episodeCount - 1, (center - 1) % episodeCount)
            assertEquals(1, (center + 1) % episodeCount)
        }
    }
}
