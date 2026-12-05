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

class BrinkTvTabsTest {
    @Test fun selectingATabDropsPushedPagesAndKeepsHomeAtTheBottom() {
        val stack = mutableListOf<TvRoute>(TvRoute.Home, TvRoute.Show("feed:a"), TvRoute.EpisodeDetails("ep:1"))
        TvRouteState.select(stack, TvTab.Library)
        assertEquals(listOf(TvRoute.Home, TvRoute.Library), stack)
        TvRouteState.select(stack, TvTab.Home)
        assertEquals(listOf<TvRoute>(TvRoute.Home), stack)
    }

    @Test fun pagesBelongToTheTabBeneathThem() {
        assertEquals(TvTab.UpNext, TvRouteState.tab(listOf(TvRoute.Home, TvRoute.UpNext, TvRoute.EpisodeDetails("ep:1"))))
        assertEquals(TvTab.Home, TvRouteState.tab(listOf(TvRoute.Home, TvRoute.Show("feed:a"))))
        assertEquals(TvTab.Settings, TvRouteState.tab(listOf(TvRoute.Home, TvRoute.About, TvRoute.Licenses)))
    }

    @Test fun newTabRoutesSurviveSavedState() {
        val stack = listOf(TvRoute.Home, TvRoute.About, TvRoute.Licenses)
        assertEquals(stack, TvRouteState.decode(TvRouteState.encode(stack)))
        assertEquals(listOf(TvRoute.Home, TvRoute.UpNext), TvRouteState.decode(TvRouteState.encode(listOf(TvRoute.Home, TvRoute.UpNext))))
    }

    @Test fun pageKeysDistinguishPagesButIgnoreThePreview() {
        val preview = Episode("ep:2", "feed:radio", "Episode", "Radio", "", "", 120, "", 0)
        assertEquals(TvRouteState.key(TvRoute.EpisodeDetails("ep:2")), TvRouteState.key(TvRoute.EpisodeDetails("ep:2", preview)))
        org.junit.Assert.assertNotEquals(TvRouteState.key(TvRoute.Show("a")), TvRouteState.key(TvRoute.Show("b")))
    }
}

class BrinkTvLaunchQueryTest {
    @Test fun spokenTextIsTrimmedAndBounded() {
        assertEquals("the daily", BrinkTvLaunch.query("  the daily "))
        assertEquals(null, BrinkTvLaunch.query("   "))
        assertEquals(null, BrinkTvLaunch.query("x".repeat(201)))
        assertEquals(null, BrinkTvLaunch.query("bad\u0000text"))
        assertEquals(null, BrinkTvLaunch.query(42))
        assertEquals(null, BrinkTvLaunch.query(null))
    }
}

class BrinkTvWatchNextPlanTest {
    private fun entry(id: String, playedAt: Long = 100) = BrinkTvWatchNext.Entry(id, "T", "S", "", 60_000, 10_000, playedAt)
    private fun row(rowId: Long, id: String, browsable: Boolean = true, engaged: Long = 100) = BrinkTvWatchNext.Row(rowId, id, browsable, engaged)

    @Test fun insertsNewUpdatesVisibleAndDeletesFinished() {
        val changes = BrinkTvWatchNext.plan(listOf(entry("a"), entry("b")), listOf(row(1, "a"), row(2, "gone")))
        assertEquals(listOf(
            BrinkTvWatchNext.Change.Update(1, entry("a")),
            BrinkTvWatchNext.Change.Delete(2),
            BrinkTvWatchNext.Change.Insert(entry("b")),
        ), changes)
    }

    @Test fun aRowTheViewerRemovedStaysRemovedUntilTheyListenAgain() {
        assertEquals(emptyList<BrinkTvWatchNext.Change>(),
            BrinkTvWatchNext.plan(listOf(entry("a", playedAt = 100)), listOf(row(1, "a", browsable = false, engaged = 100))))
        assertEquals(listOf(BrinkTvWatchNext.Change.Delete(1), BrinkTvWatchNext.Change.Insert(entry("a", playedAt = 200))),
            BrinkTvWatchNext.plan(listOf(entry("a", playedAt = 200)), listOf(row(1, "a", browsable = false, engaged = 100))))
    }

    @Test fun duplicateRowsForOneEpisodeCollapse() {
        assertEquals(listOf(BrinkTvWatchNext.Change.Update(1, entry("a")), BrinkTvWatchNext.Change.Delete(2)),
            BrinkTvWatchNext.plan(listOf(entry("a")), listOf(row(1, "a"), row(2, "a"))))
    }
}
