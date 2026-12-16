package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate

class BrinkYearInReviewTest {
    private val hour = 3_600_000L
    private val minute = 60_000L
    private val today = LocalDate.of(2026, 12, 15)

    private fun stats(daily: Map<LocalDate, Long>, shows: Map<String, Long> = emptyMap(), played: Set<LocalDate> = daily.keys,
        episodes: Int = 0, year: Int = 2026) = BrinkListeningStats(
        daily = daily.mapKeys { it.key.toString() },
        yearShows = shows.mapKeys { "$year|${it.key}" },
        yearEpisodes = mapOf("$year" to episodes),
        playedDays = played.mapTo(HashSet()) { it.toString() },
    )

    @Test fun bannerShowsOnlyInDecemberOnceTheYearHasThreeHours() {
        val enough = stats(mapOf(LocalDate.of(2026, 3, 2) to 3 * hour))
        val short = stats(mapOf(LocalDate.of(2026, 3, 2) to 3 * hour - 1))
        assertEquals(2026, BrinkYearInReviewBuilder.libraryBannerYear(today) { BrinkYearInReviewBuilder.countedMs(enough, it) })
        assertNull(BrinkYearInReviewBuilder.libraryBannerYear(today) { BrinkYearInReviewBuilder.countedMs(short, it) })
        assertNull(BrinkYearInReviewBuilder.libraryBannerYear(LocalDate.of(2026, 11, 30)) { BrinkYearInReviewBuilder.countedMs(enough, it) })
    }

    @Test fun januaryStillFeaturesLastYearThenFallsBack() {
        val totals = mapOf(2026 to 5 * hour, 2027 to hour)
        assertEquals(2026, BrinkYearInReviewBuilder.featuredYear(LocalDate.of(2027, 1, 10)) { totals[it] ?: 0 })
        assertEquals(2026, BrinkYearInReviewBuilder.featuredYear(LocalDate.of(2027, 3, 1)) { totals[it] ?: 0 })
        assertEquals(2027, BrinkYearInReviewBuilder.featuredYear(LocalDate.of(2027, 1, 10)) { mapOf(2027 to 4 * hour)[it] ?: 0 })
        assertNull(BrinkYearInReviewBuilder.featuredYear(LocalDate.of(2027, 6, 1)) { 0 })
    }

    @Test fun archiveYearsStopOnChristmasDayAndFullYearsRunToNewYearsEve() {
        val daily = mapOf(LocalDate.of(2025, 12, 25) to hour, LocalDate.of(2025, 12, 28) to hour)
        assertEquals(hour, BrinkYearInReviewBuilder.countedMs(stats(daily, year = 2025), 2025))
        val full = mapOf(LocalDate.of(2026, 12, 31) to hour)
        assertEquals(hour, BrinkYearInReviewBuilder.countedMs(stats(full), 2026))
        assertTrue(BrinkYearInReviewBuilder.stillUpdating(2026, today))
        assertFalse(BrinkYearInReviewBuilder.stillUpdating(2025, today))
        assertEquals(349, BrinkYearInReviewBuilder.daysInYear(2026, today))
        assertEquals(359, BrinkYearInReviewBuilder.daysInYear(2025, today))
    }

    @Test fun buildReadsTotalsMonthsWeekdaysAndTheBiggestDay() {
        val daily = mapOf(
            LocalDate.of(2026, 3, 2) to 2 * hour, // Monday
            LocalDate.of(2026, 3, 9) to 2 * hour, // Monday
            LocalDate.of(2026, 7, 4) to 30 * minute, // Saturday
            LocalDate.of(2025, 12, 31) to 9 * hour, // other year: ignored
        )
        val review = BrinkYearInReviewBuilder.build(stats(daily, mapOf("a" to 3 * hour, "b" to hour + 30 * minute), episodes = 12), 2026, today)
        assertEquals(4 * hour + 30 * minute, review.totalMs)
        assertEquals(3, review.busiestMonth)
        assertEquals(4 * hour, review.busiestMonthMs)
        assertEquals(listOf(3, 7), review.busiestMonthChoices)
        assertEquals(DayOfWeek.MONDAY, review.busiestWeekday)
        // Equal days: the first wins, so every build gives the same answer.
        assertEquals(LocalDate.of(2026, 3, 2), review.biggestDay)
        assertEquals(listOf("a", "b"), review.topShows.map { it.first })
        assertEquals(2f / 3f, review.topShowShare, .001f)
        assertEquals(12, review.episodesPlayed)
        assertTrue(review.hasStory)
    }

    @Test fun daysAndStreakCountOnlyMeasuredPlaybackWithAMinute() {
        val days = (1..5).map { LocalDate.of(2026, 5, it) }
        val daily = days.associateWith { 20 * minute } + (LocalDate.of(2026, 5, 6) to 30_000L) + (LocalDate.of(2026, 8, 1) to 4 * hour)
        // 1 August was filled in from history, never played in the app: it adds time but no day.
        val played = days.toSet() + LocalDate.of(2026, 5, 6)
        val review = BrinkYearInReviewBuilder.build(stats(daily, played = played), 2026, today)
        assertEquals(6, review.daysListened)
        assertEquals(5, review.longestStreakDays)
        assertEquals(LocalDate.of(2026, 5, 1).dayOfYear - 1, review.longestStreak?.first)
    }

    @Test fun longestStreakKeepsTheFirstOfEqualRuns() {
        assertEquals(0..2, BrinkYearInReviewBuilder.longestStreak(listOf(0, 1, 2, 5, 6, 7)))
        assertEquals(10..13, BrinkYearInReviewBuilder.longestStreak(listOf(13, 11, 12, 10, 3)))
        assertNull(BrinkYearInReviewBuilder.longestStreak(emptyList()))
    }

    @Test fun listenerTypesFollowTheIphoneOrder() {
        assertNull(BrinkYearInReviewBuilder.listenerType(.9f, 3, 6, 300, 100 * hour))
        assertEquals(BrinkYearInReview.ListenerType.Loyalist, BrinkYearInReviewBuilder.listenerType(.3f, 2, 10, 300, 10 * hour))
        assertEquals(BrinkYearInReview.ListenerType.Explorer, BrinkYearInReviewBuilder.listenerType(.19f, 15, 10, 300, 10 * hour))
        assertEquals(BrinkYearInReview.ListenerType.Regular, BrinkYearInReviewBuilder.listenerType(.1f, 5, 180, 300, 10 * hour))
        assertEquals(BrinkYearInReview.ListenerType.Marathoner, BrinkYearInReviewBuilder.listenerType(.1f, 5, 10, 300, 15 * hour))
        assertNull(BrinkYearInReviewBuilder.listenerType(.1f, 5, 10, 300, 10 * hour))
    }

    @Test fun pagesDropWhatTheYearCannotShow() {
        val short = BrinkYearInReviewBuilder.build(stats(mapOf(LocalDate.of(2026, 2, 1) to 4 * hour), mapOf("a" to 4 * hour)), 2026, today)
        assertEquals(listOf(BrinkYearInReview.Page.Intro, BrinkYearInReview.Page.Time, BrinkYearInReview.Page.TopShow,
            BrinkYearInReview.Page.BusiestMonth, BrinkYearInReview.Page.Outro), short.pages())
        val empty = BrinkYearInReviewBuilder.build(BrinkListeningStats(), 2026, today)
        assertFalse(empty.hasStory)
        assertNull(empty.busiestWeekday)
        assertTrue(empty.monthMs.isEmpty())
    }

    @Test fun anImplausibleDayIsNotTheBiggestDay() {
        val review = BrinkYearInReviewBuilder.build(stats(mapOf(LocalDate.of(2026, 4, 1) to 25 * hour)), 2026, today)
        assertNull(review.biggestDay)
        assertNull(review.usualDayMultiple)
    }
}
