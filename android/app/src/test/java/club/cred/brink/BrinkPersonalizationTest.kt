package club.cred.brink

import club.cred.brink.thirdparty.glasscast.GlassDiscovery
import club.cred.brink.thirdparty.glasscast.HeardBefore
import org.junit.Assert.*
import org.junit.Test

class BrinkPersonalizationTest {
    private val original = HeardBefore.Episode("old", "42: Life among distant stars", 600_000, 100, true)
    private val replay = original.copy(guid = "new", title = "Life among distant stars (Encore)", pubDate = 200, effectivelyPlayed = false)
    private fun matches(vararg rows: HeardBefore.Episode) =
        HeardBefore.find(mapOf("show" to rows.toList()), emptyList(), emptySet()).keys

    @Test fun dailyFeedFindsAnOldOriginalWithoutKeepingTheWholeArchive() {
        val ids = (1..6000).asSequence().map(Int::toString)
        val window = rerunWindow(ids, setOf("4800")) {}
        assertEquals(257, window.size)
        assertEquals("4800", window.last())
        assertTrue(rerunWindow(ids, setOf("different-show")) {}.isEmpty())
    }

    @Test fun rerunUsesEarlierFinishedEpisodesOfSameShowOnly() {
        assertEquals(setOf("new"), matches(original, replay))
        assertTrue(matches(original.copy(effectivelyPlayed = false), replay).isEmpty())
        assertTrue(matches(original, replay.copy(pubDate = 50)).isEmpty())
        assertTrue(matches(original, replay.copy(positionMs = 30_000)).isEmpty())
        assertTrue(matches(original, replay, replay.copy(guid = "third")).isEmpty())
        assertTrue(HeardBefore.find(mapOf("a" to listOf(original), "b" to listOf(replay)), emptyList(), emptySet()).isEmpty())
        assertTrue(HeardBefore.find(mapOf("a" to listOf(original, replay)), emptyList(), setOf("new")).isEmpty())
    }

    @Test fun approximateTitleNeedsCloseRuntimeAndFiveMinutes() {
        val edited = replay.copy(title = "Life among distant stars today", durationMs = 604_000)
        assertEquals(setOf("new"), matches(original, edited))
        assertTrue(matches(original, edited.copy(durationMs = 604_001)).isEmpty())
        assertTrue(matches(original.copy(durationMs = 299_000), edited.copy(durationMs = 299_000)).isEmpty())
    }

    @Test fun followedGenresAreWeightedOncePerShowAndRotateOnRefresh() {
        val now = 100L * 86_400_000
        fun feed(category: String, days: Int = 20) = GlassDiscovery.Feed("", "", listOf(category, category), now - days * 86_400_000)
        val feeds = listOf(feed("News"), feed("News"), feed("Technology", 13), feed("Comedy"), feed("Music"), feed("History"))
        assertEquals(listOf(1318, 1489, 1303), GlassDiscovery.genres(feeds, 0, now))
        assertEquals(1310, GlassDiscovery.genres(feeds, 1, now).last())
        assertEquals(1487, GlassDiscovery.genres(feeds, 2, now).last())
        assertEquals(1489, GlassDiscovery.genres(feeds + feed("News", 14), 0, now).first())
    }

    @Test fun suggestionsMixChartsWithoutFollowedHiddenOrDuplicateShows() {
        fun row(name: String, url: String = name) = BrinkRankedShow(1, Show(name, name, "", "", "", 0, emptyList(), url))
        val picks = BrinkPicks(listOf(1318, 1489), setOf("known"), setOf("subscribed"))
        val charts = mapOf(1318 to BrinkChartShelf(listOf(row("Known"), row("A"), row("B"), row("Hidden"))),
            1489 to BrinkChartShelf(listOf(row("C"), row("D", "SUBSCRIBED"))),
            null to BrinkChartShelf(listOf(row("A"), row("Other", "C"))))
        assertEquals(listOf("A", "C", "B"), picks.rows(charts, 0, setOf("Hidden")).map { it.show.id })
    }
}
