package club.cred.brink.tv

import club.cred.brink.BrinkAutoPlaySource
import club.cred.brink.Episode
import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkTvRouteStateTest {
    @Test fun restoresEpisodeAndAutoplayContextFromTheRouteState() {
        val stack = listOf(
            TvRoute.Home, TvRoute.Search, TvRoute.Show("feed:radio"),
            TvRoute.EpisodeDetails("ep:2", source = BrinkAutoPlaySource.Show("feed:radio")),
            TvRoute.NowPlaying,
        )
        assertEquals(stack, TvRouteState.decode(TvRouteState.encode(stack)))
    }

    @Test fun savedStateDoesNotRetainThePreviewOrMediaAndFeedUrls() {
        val episode = Episode("ep:2", "feed:radio", "Episode", "Radio", "body",
            "https://example.com/private.mp3", 120, "", 0, feedUrl = "https://example.com/feed")
        val stack = listOf(TvRoute.Home, TvRoute.EpisodeDetails(episode.id, episode))
        val encoded = TvRouteState.encode(stack)
        assertEquals(listOf("home", "", "", "episode", "ep:2", ""), encoded)
        assertEquals(TvRoute.EpisodeDetails("ep:2"), TvRouteState.decode(encoded).last())
    }

    @Test fun repeatedNavigationDoesNotDuplicateTheCurrentRouteAndPreservesHome() {
        val stack = mutableListOf<TvRoute>(TvRoute.Home)
        repeat(80) { TvRouteState.push(stack, TvRoute.Show("show-$it")) }
        TvRouteState.push(stack, TvRoute.Show("show-79"))
        assertEquals(12, stack.size)
        assertEquals(TvRoute.Home, stack.first())
        assertEquals(TvRoute.Show("show-78"), stack[stack.lastIndex - 1])
        assertEquals(TvRoute.Show("show-79"), stack.last())
        assertEquals(stack, TvRouteState.decode(TvRouteState.encode(stack)))
    }

    @Test fun invalidStateFallsBackToHomeAndSkipsInvalidIds() {
        assertEquals(listOf(TvRoute.Home), TvRouteState.decode(listOf("episode")))
        assertEquals(
            listOf(TvRoute.Home, TvRoute.About),
            TvRouteState.decode(listOf("show", "", "", "episode", "x".repeat(4097), "", "about", "", "")),
        )
    }
}
