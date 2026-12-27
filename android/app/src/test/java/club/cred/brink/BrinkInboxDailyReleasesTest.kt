package club.cred.brink

import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import org.junit.Assert.*
import org.junit.Test

class BrinkInboxDailyReleasesTest {
    private val zone = ZoneId.of("America/New_York")
    private val today = LocalDate.of(2026, 3, 8)
    private val aToday = BrinkInboxReleaseDay("a", today)

    private fun release(id: String, show: String, hour: Int, day: LocalDate = today, duration: Long = 60) =
        Episode(id, show, id, show, "", "https://example.test/$id.mp3", duration, "", 0,
            publishedAt = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli())

    private fun arrange(projection: BrinkInboxDailyReleases, grouping: BrinkInboxGrouping = BrinkInboxGrouping.Flat,
        sort: BrinkInboxSort = BrinkInboxSort.Newest): BrinkInboxDailyReleases.Layout {
        val sorted = BrinkInboxPolicy.sort(projection.episodes, sort)
        return projection.layout(BrinkInboxPolicy.displayGroups(sorted, grouping, today, zone, Locale.US, sort), zone)
    }

    @Test fun eachShowGetsASeparateBudgetAtLocalMidnightIncludingOnADstDay() {
        val rows = listOf(release("a-latest", "a", 23), release("b-latest", "b", 22), release("b-second", "b", 17),
            release("a-early", "a", 0), release("a-yesterday", "a", 23, today.minusDays(1)),
            release("undated", "a", 10).copy(publishedAt = 0), release("undated-2", "a", 10).copy(publishedAt = 0))
        val collapsed = BrinkInboxDailyReleases.cap(rows, BrinkInboxDailyLimit.One, emptyMap(), emptySet(), zone)
        assertEquals(listOf("a-latest", "b-latest", "a-yesterday", "undated", "undated-2"), collapsed.episodes.map { it.id })
        val anchors = arrange(collapsed, BrinkInboxGrouping.Day).overflowByAnchor
        assertEquals(setOf("a-latest", "b-latest"), anchors.keys)
        assertEquals(1, anchors.getValue("a-latest").extraCount)
        assertEquals(aToday, anchors.getValue("a-latest").day)
    }

    @Test fun overridesCanRaiseTheBudgetOrDisableItAndAnUnlimitedWindowIsReused() {
        val rows = listOf(release("a-3", "a", 17), release("b-2", "b", 16), release("a-2", "a", 15),
            release("b-1", "b", 14), release("a-1", "a", 13))
        val collapsed = BrinkInboxDailyReleases.cap(rows, BrinkInboxDailyLimit.One,
            mapOf("a" to BrinkInboxDailyLimit.Two, "b" to BrinkInboxDailyLimit.Unlimited), emptySet(), zone)
        assertEquals(listOf("a-3", "b-2", "a-2", "b-1"), collapsed.episodes.map { it.id })
        assertEquals(setOf("a-3"), arrange(collapsed).overflowByAnchor.keys)
        val unlimited = BrinkInboxDailyReleases.cap(rows, BrinkInboxDailyLimit.Unlimited, emptyMap(), emptySet(), zone)
        assertSame(rows, unlimited.episodes)
        assertTrue(arrange(unlimited).overflowByAnchor.isEmpty())
    }

    @Test fun expandedRowsStayTogetherAndTheCollapseControlFollowsThemInEveryGroupingAndSort() {
        val rows = listOf(release("a-new", "a", 17, duration = 50), release("b-new", "b", 16, duration = 45),
            release("a-mid", "a", 15, duration = 40), release("b-old", "b", 14, duration = 35),
            release("a-old", "a", 13, duration = 30))
        val expanded = BrinkInboxDailyReleases.cap(rows, BrinkInboxDailyLimit.One,
            mapOf("b" to BrinkInboxDailyLimit.Unlimited), setOf(aToday), zone)
        assertEquals(rows, expanded.episodes)
        for (grouping in BrinkInboxGrouping.entries) for (sort in BrinkInboxSort.entries) {
            val result = arrange(expanded, grouping, sort)
            val group = result.groups.first { it.episodes.any { episode -> episode.showId == "a" } }
            val first = group.episodes.indexOfFirst { it.showId == "a" }
            val block = group.episodes.subList(first, first + 3)
            val order = if (sort == BrinkInboxSort.Newest || sort == BrinkInboxSort.Longest)
                listOf("a-new", "a-mid", "a-old") else listOf("a-old", "a-mid", "a-new")
            assertEquals(order, block.map { it.id })
            assertEquals(BrinkInboxDailyOverflow(aToday, "a", 2, true), result.overflowByAnchor.getValue(block.last().id))
        }
    }

    @Test fun decidedOrFilteredReleasesDoNotSpendTheDailyBudget() {
        val rows = (1..6).reversed().map { release("episode-$it", "a", it) }
        val available = BrinkInboxPolicy.available(rows, BrinkInboxSettings(), setOf("episode-6"),
            setOf("episode-5"), setOf("episode-4"), null)
        val liked = BrinkInboxPolicy.refine(available, BrinkInboxRefinement.Starred, null, emptyMap(), emptySet(),
            setOf("episode-2", "episode-1"), emptyMap(), BrinkInboxSort.Newest)
        val capped = BrinkInboxDailyReleases.cap(liked, BrinkInboxDailyLimit.One, emptyMap(), emptySet(), zone)
        assertEquals(listOf("episode-2"), capped.episodes.map { it.id })
        assertEquals(1, arrange(capped).overflowByAnchor.getValue("episode-2").extraCount)
    }

    @Test fun overflowCapturesUpToThreePreviewArtworkUrlsInOrder() {
        val rows = listOf(
            release("e1", "a", 20).copy(artworkUrl = "https://art.test/1.jpg"),
            release("e2", "a", 19).copy(artworkUrl = "https://art.test/2.jpg"),
            release("e3", "a", 18).copy(artworkUrl = ""),
            release("e4", "a", 17).copy(artworkUrl = "https://art.test/4.jpg"),
            release("e5", "a", 16).copy(artworkUrl = "https://art.test/5.jpg"),
        )
        val capped = BrinkInboxDailyReleases.cap(rows, BrinkInboxDailyLimit.One, emptyMap(), emptySet(), zone)
        val overflow = arrange(capped).overflowByAnchor.getValue("e1")
        assertEquals(4, overflow.extraCount)
        assertEquals(
            listOf("https://art.test/2.jpg", "", "https://art.test/4.jpg"),
            overflow.previewArtworkUrls,
        )

        val underLimit = BrinkInboxDailyReleases.cap(rows.take(1), BrinkInboxDailyLimit.One, emptyMap(), emptySet(), zone)
        assertTrue(arrange(underLimit).overflowByAnchor.isEmpty())
    }
}
