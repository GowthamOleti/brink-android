package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

class BrinkHistoryPolicyTest {
    private val zone = ZoneId.of("UTC")
    private val today = LocalDate.of(2026, 12, 15)
    private fun at(day: LocalDate, hour: Int = 12) = day.atStartOfDay(zone).plusHours(hour.toLong()).toInstant().toEpochMilli()
    private fun entry(id: String, day: LocalDate, hour: Int = 12, position: Long = 0) = ListeningEntry(id, position, position, at(day, hour))

    @Test fun scrollProgressAccountsForPendingPagesAndPartialRows() {
        assertEquals(0f, historyScrollProgress(0f, 0f, 0), 0f)
        assertEquals(0f, historyScrollProgress(0f, 10f, 50), 0f)
        assertEquals(.5f, historyScrollProgress(50f, 0f, 50), 0f)
        assertEquals(.5f, historyScrollProgress(50f, 50f, 0), 0f)
        assertEquals(.75f, historyScrollProgress(1.5f, .5f, 0), 0f)
        assertEquals(1f, historyScrollProgress(100f, 0f, 0), 0f)
    }

    @Test fun bucketsFollowTheIphoneSections() {
        assertEquals(BrinkHistoryBucket.Today, BrinkHistoryPolicy.bucket(at(today), today, zone))
        assertEquals(BrinkHistoryBucket.Yesterday, BrinkHistoryPolicy.bucket(at(today.minusDays(1)), today, zone))
        assertEquals(BrinkHistoryBucket.ThisWeek, BrinkHistoryPolicy.bucket(at(today.minusDays(6)), today, zone))
        assertEquals(BrinkHistoryBucket.ThisMonth, BrinkHistoryPolicy.bucket(at(today.minusDays(7)), today, zone))
        assertEquals(BrinkHistoryBucket.ThisMonth, BrinkHistoryPolicy.bucket(at(today.minusDays(29)), today, zone))
        assertEquals(BrinkHistoryBucket.Month(YearMonth.of(2026, 11)), BrinkHistoryPolicy.bucket(at(today.minusDays(30)), today, zone))
        assertEquals(BrinkHistoryBucket.Undated, BrinkHistoryPolicy.bucket(0, today, zone))
    }

    @Test fun filtersAndCountsSplitPlayedFromStarted() {
        val history = listOf(entry("played", today, position = 0), entry("started", today, position = 30_000), entry("reset", today))
        val completed = setOf("played")
        val resumes = history.associateBy { it.episodeId }
        assertEquals(mapOf(BrinkHistoryFilter.All to 3, BrinkHistoryFilter.InProgress to 1, BrinkHistoryFilter.Played to 1),
            BrinkHistoryPolicy.counts(history, completed, resumes))
        assertEquals(listOf("started"), history.filter { BrinkHistoryPolicy.matches(BrinkHistoryFilter.InProgress, it, completed, resumes) }.map { it.episodeId })
        assertEquals(listOf("played"), history.filter { BrinkHistoryPolicy.matches(BrinkHistoryFilter.Played, it, completed, resumes) }.map { it.episodeId })
    }

    @Test fun sectionsStayInOrderAndTheSortAppliesWithinEach() {
        val rows = listOf(
            entry("old-month", today.minusDays(40)), entry("today-early", today, 8), entry("today-late", today, 20),
            entry("yesterday", today.minusDays(1)), entry("older-month", today.minusDays(80)),
        )
        assertEquals(listOf("today-late", "today-early", "yesterday", "old-month", "older-month"),
            BrinkHistoryPolicy.order(rows, BrinkHistorySort.Recent, null, today, zone))
        assertEquals(listOf("today-early", "today-late", "yesterday", "old-month", "older-month"),
            BrinkHistoryPolicy.order(rows, BrinkHistorySort.Oldest, null, today, zone))
    }

    @Test fun showNameAndLengthOrdersUseKeysAndDropMissingRows() {
        val rows = listOf(entry("a", today, 9), entry("b", today, 10), entry("c", today, 11), entry("gone", today, 12))
        val keys = mapOf("a" to BrinkHistorySortKey("Zeta", "One", 60), "b" to BrinkHistorySortKey("alpha", "Two", 3_600),
            "c" to BrinkHistorySortKey("Alpha", "Three", 600))
        assertEquals(listOf("c", "b", "a"), BrinkHistoryPolicy.order(rows, BrinkHistorySort.ShowName, keys, today, zone, Locale.UK))
        assertEquals(listOf("b", "c", "a"), BrinkHistoryPolicy.order(rows, BrinkHistorySort.Length, keys, today, zone, Locale.UK))
    }

    @Test fun percentListenedStaysBetweenOneAndNinetyNine() {
        assertEquals(50, BrinkHistoryPolicy.percentListened(30_000, 60))
        assertEquals(1, BrinkHistoryPolicy.percentListened(100, 3_600))
        assertEquals(99, BrinkHistoryPolicy.percentListened(60_000, 60))
        assertNull(BrinkHistoryPolicy.percentListened(0, 60))
        assertNull(BrinkHistoryPolicy.percentListened(10_000, 0))
    }

    @Test fun recentActivityCoversSevenDaysAndStopsAtTheYearStart() {
        val stats = BrinkListeningStats(daily = mapOf("2026-12-15" to 600_000L, "2026-12-10" to 1_200_000L, "2025-12-31" to 60_000L))
        val week = BrinkListeningInsights.recentActivity(stats, today, 2026)
        assertEquals(7, week.size)
        assertEquals(today.minusDays(6), week.first().first)
        assertEquals(1_800_000L / 7, BrinkListeningInsights.recentAverageMs(week))
        val january = BrinkListeningInsights.recentActivity(stats, LocalDate.of(2026, 1, 2), 2026)
        assertEquals(listOf(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 2)), january.map { it.first })
        assertEquals(7, BrinkListeningInsights.recentActivity(stats, LocalDate.of(2026, 1, 2), null).size)
    }
}
