package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth

class BrinkListeningInsightsTest {
    private val today = LocalDate.parse("2026-12-05") // a Saturday
    private fun stats(vararg days: Pair<String, Long>, played: Set<String> = days.map { it.first }.toSet(),
        shows: Map<String, Long> = emptyMap()) = BrinkListeningStats(daily = mapOf(*days), playedDays = played, yearShows = shows)

    @Test fun dailyAverageCountsQuietDaysFromTheFirstListeningDayInThePeriod() {
        val s = stats("2026-12-01" to 3_390_000L, "2026-12-05" to 60_000L)
        // Both ranges start at the first listening day, not January 1: Dec 1 → Dec 5 is five days.
        assertEquals(3_450_000L / 5, BrinkListeningInsights.dailyAverageMs(s, today, 2026))
        assertEquals(3_450_000L / 5, BrinkListeningInsights.dailyAverageMs(s, today, null))
        assertEquals(0L, BrinkListeningInsights.dailyAverageMs(BrinkListeningStats(), today, null))
    }

    @Test fun dailyAverageForSomeoneWhoStartedNineDaysAgoDividesByNine() {
        val s = stats("2026-11-27" to 900_000L, "2026-12-02" to 900_000L)
        assertEquals(1_800_000L / 9, BrinkListeningInsights.dailyAverageMs(s, today, 2026))
    }

    @Test fun dailyAverageForAPastYearEndsOnDecemberThirtyFirst() {
        val s = stats("2025-12-22" to 1_000_000L, "2026-12-01" to 5_000_000L)
        // Dec 22 → Dec 31 is ten days; this year's listening isn't counted.
        assertEquals(100_000L, BrinkListeningInsights.dailyAverageMs(s, today, 2025))
        // Quiet days between the first listening day and today still count.
        assertEquals(6_000_000L / 349, BrinkListeningInsights.dailyAverageMs(s, today, null))
    }

    @Test fun streaksUseMeasuredDaysWithAMinuteAndAllowTodayToBePending() {
        val s = stats("2026-11-20" to 120_000L, "2026-11-21" to 120_000L, "2026-11-22" to 120_000L,
            "2026-12-03" to 120_000L, "2026-12-04" to 120_000L, "2026-12-05" to 10_000L,
            // Backfilled, not measured: never part of a streak.
            "2026-11-23" to 600_000L, played = setOf("2026-11-20", "2026-11-21", "2026-11-22", "2026-12-03", "2026-12-04", "2026-12-05"))
        assertEquals(BrinkListeningInsights.Streaks(current = 2, best = 3), BrinkListeningInsights.streaks(s, today))
    }

    @Test fun percentsAddUpToOneHundred() {
        assertEquals(listOf(34, 33, 33), BrinkListeningInsights.percents(listOf(1f, 1f, 1f)))
        assertEquals(listOf(67, 33), BrinkListeningInsights.percents(listOf(.666f, .334f)))
        assertEquals(listOf(0, 0), BrinkListeningInsights.percents(listOf(0f, 0f)))
        assertEquals(emptyList<Int>(), BrinkListeningInsights.percents(emptyList()))
    }

    @Test fun statsDurationsStayInHours() {
        assertEquals("76h 12m", brinkDuration(76 * 3_600_000L + 12 * 60_000L, java.util.Locale.ENGLISH, days = false))
        assertEquals("1,204h 0m", brinkDuration(1_204 * 3_600_000L, java.util.Locale.ENGLISH, days = false))
        assertEquals("3d 4h", brinkDuration(76 * 3_600_000L, java.util.Locale.ENGLISH))
    }

    @Test fun heatmapMasksDaysOutsideTheYearAndAfterToday() {
        val weeks = BrinkListeningInsights.heatmap(stats("2026-01-01" to 60_000L), 2026, today, DayOfWeek.MONDAY)
        assertEquals(DayOfWeek.MONDAY, weeks.first().first().date.dayOfWeek)
        assertTrue(weeks.first().first().masked) // Dec 29 2025
        assertEquals(60_000L, weeks.first().first { it.date == LocalDate.parse("2026-01-01") }.ms)
        assertTrue(weeks.last().first { it.date == LocalDate.parse("2026-12-06") }.masked)
        assertEquals(49, weeks.size)
    }

    @Test fun levelsSplitTheBusiestDayIntoQuartiles() {
        assertEquals(listOf(0, 1, 1, 2, 4), listOf(0L, 1L, 25L, 26L, 100L).map { BrinkListeningInsights.level(it, 100) })
    }

    @Test fun monthsAndWeekdaysSumDailyListening() {
        val s = stats("2026-03-02" to 1_000L, "2026-03-09" to 2_000L, "2025-12-31" to 5_000L)
        val year = BrinkListeningInsights.months(s, today, 2026)
        assertEquals(12, year.size)
        assertEquals(YearMonth.of(2026, 3) to 3_000L, year[2])
        val trailing = BrinkListeningInsights.months(s, today, null)
        assertEquals(YearMonth.of(2026, 1), trailing.first().first)
        assertEquals(YearMonth.of(2026, 12), trailing.last().first)
        val week = BrinkListeningInsights.weekdays(s, null, DayOfWeek.SUNDAY)
        assertEquals(DayOfWeek.SUNDAY, week.first().first)
        assertEquals(3_000L, week.first { it.first == DayOfWeek.MONDAY }.second)
        assertEquals(5_000L, week.first { it.first == DayOfWeek.WEDNESDAY }.second)
    }

    @Test fun genresKeepTopFourAndFoldTheRestIntoOther() {
        val shows = listOf("a" to 50L, "b" to 20L, "c" to 10L, "d" to 8L, "e" to 7L, "f" to 5L)
        val genre = mapOf("a" to "News", "b" to "Comedy", "c" to "History", "d" to "Science", "e" to "Arts")
        val result = BrinkListeningInsights.genres(shows) { genre[it] }
        assertEquals(listOf("News", "Comedy", "History", "Science", null), result.map { it.label })
        assertEquals(12L, result.last().ms)
        assertEquals(1f, result.sumOf { it.share.toDouble() }.toFloat(), .001f)
    }

    @Test fun personaWaitsForThreeHoursThenPicksTheMostSpecificPattern() {
        val weekdays = DayOfWeek.entries.map { it to 1L }
        val none = BrinkListeningInsights.Streaks(0, 0)
        assertNull(BrinkListeningInsights.persona(3_600_000L, listOf("a" to 1L), emptyList(), weekdays, none))
        val hours = 4 * 3_600_000L
        assertEquals(BrinkListeningInsights.Pattern.FamiliarVoice,
            BrinkListeningInsights.persona(hours, listOf("a" to 60L, "b" to 40L), emptyList(), weekdays, none)?.pattern)
        assertEquals(BrinkListeningInsights.Pattern.SteadyHabit,
            BrinkListeningInsights.persona(hours, listOf("a" to 40L, "b" to 40L, "c" to 20L), emptyList(), weekdays,
                BrinkListeningInsights.Streaks(3, 20))?.pattern)
        val weekend = DayOfWeek.entries.map { it to if (it == DayOfWeek.SATURDAY || it == DayOfWeek.SUNDAY) 10L else 1L }
        val persona = BrinkListeningInsights.persona(hours, listOf("a" to 40L, "b" to 40L, "c" to 20L), emptyList(), weekend, none)
        assertEquals(BrinkListeningInsights.Pattern.WeekendRhythm, persona?.pattern)
        assertEquals(80, persona?.percent)
    }
}
