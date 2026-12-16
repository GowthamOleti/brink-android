package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.ZoneId

class BrinkExpectedReleasePolicyTest {
    private val zone = ZoneId.of("UTC")
    // A Thursday.
    private val today = LocalDate.of(2026, 11, 26)
    private val now = today.atTime(10, 0).atZone(zone).toInstant()

    private fun at(day: LocalDate, hour: Int = 8) = day.atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()
    private fun episode(id: String, show: String, date: Long, seconds: Long = 60) =
        Episode(id, show, "Episode $id", show, "", "https://example.com/$id.mp3", seconds, "", 0, publishedAt = date)
    private fun show(id: String, vararg daysAgo: Long, hour: Int = 8) =
        Show(id, id, "", "", "", 0, daysAgo.map { episode("$id-$it", id, at(today.minusDays(it), hour)) })
    private fun schedule(vararg shows: Show) =
        BrinkExpectedReleasePolicy.schedule(shows.toList(), shows.mapTo(HashSet()) { it.id }, now, zone)

    @Test fun cadenceClassesFollowTheMedianGap() {
        fun cadence(vararg daysAgo: Long) = BrinkExpectedReleasePolicy.cadence(daysAgo.sortedDescending().map { today.minusDays(it) })
        assertEquals(BrinkReleaseCadence.Daily, cadence(1, 2, 3, 4)?.cadence)
        assertEquals(BrinkCadenceInfo(BrinkReleaseCadence.Weekly, DayOfWeek.THURSDAY, 7.0), cadence(7, 14, 21, 28))
        assertNull("every three days has no dominant weekday", cadence(3, 6, 9, 12)?.weekday)
        assertEquals(BrinkReleaseCadence.Weekly, cadence(3, 6, 9, 12)?.cadence)
        assertEquals(BrinkReleaseCadence.Biweekly, cadence(14, 28, 42, 56)?.cadence)
        assertEquals(BrinkReleaseCadence.Monthly, cadence(30, 60, 90, 120)?.cadence)
        assertEquals(BrinkReleaseCadence.Occasional, cadence(60, 120, 180, 240)?.cadence)
        assertNull(cadence(7, 14, 21))
    }

    @Test fun weeklyShowsStayExpectedForFortyFiveDaysOfSilence() {
        assertEquals(listOf("quiet"), schedule(show("quiet", 42, 49, 56, 63)).expectedToday.map { it.showId })
        assertTrue(schedule(show("gone", 49, 56, 63, 70)).expectedToday.isEmpty())
    }

    @Test fun anEveryThreeDaysShowIsNotPredicted() {
        val result = schedule(show("loose", 3, 6, 9, 12))
        assertTrue(result.week.all { day -> day.rows.isEmpty() })
    }

    @Test fun weekHoldsSevenDaysInClockOrderWithReleasedRowsToday() {
        val early = show("early", 7, 14, 21, 28, hour = 6)
        val late = show("late", 7, 14, 21, 28, hour = 18)
        val released = show("released", 0, 7, 14, 21, hour = 9)
        val untimed = Show("untimed", "untimed", "", "", "", 0, (1..4).map {
            episode("u-$it", "untimed", at(today.minusWeeks(it.toLong()), it * 5))
        })
        val result = schedule(late, untimed, released, early)
        assertEquals(7, result.week.size)
        assertEquals(today, result.week.first().date)
        assertEquals(listOf("early", "released", "late", "untimed"), result.week.first().rows.map { it.showId })
        assertEquals(BrinkReleaseKind.Released, result.week.first().rows[1].kind)
        assertNotNull(result.week.first().rows[1].episode)
        assertEquals(listOf("early", "late", "untimed"), result.week[0].rows.filter { it.pending }.map { it.showId })
        // The next Thursday is outside the seven-day strip; no other day has a weekly Thursday show.
        assertTrue(result.week.drop(1).all { it.rows.isEmpty() })
    }

    @Test fun dailyShowsSkipUnseenWeekendsAcrossTheWeek() {
        // Mon–Fri only, last on Wednesday the 25th.
        val weekdays = (1L..10L).filter { today.minusDays(it).dayOfWeek.value <= 5 }.toLongArray()
        val result = schedule(show("news", *weekdays))
        val expectedDays = result.week.filter { day -> day.rows.isNotEmpty() }.map { it.date.dayOfWeek }
        assertEquals(listOf(DayOfWeek.THURSDAY, DayOfWeek.FRIDAY, DayOfWeek.MONDAY, DayOfWeek.TUESDAY, DayOfWeek.WEDNESDAY), expectedDays)
    }

    @Test fun anOffDayWeeklyEpisodeIsASurpriseDropButOneDayDriftIsNot() {
        // Weekly on Monday; an episode lands on Thursday.
        val monday = show("monday", 3, 10, 17, 24)
        val surprise = monday.copy(episodes = monday.episodes + episode("bonus", "monday", at(today)))
        assertEquals(BrinkReleaseKind.Surprise, schedule(surprise).releasedToday.single().kind)
        // Weekly on Wednesday; Thursday is normal drift.
        val wednesday = show("wednesday", 1, 8, 15, 22)
        val drift = wednesday.copy(episodes = wednesday.episodes + episode("late", "wednesday", at(today)))
        assertEquals(BrinkReleaseKind.Released, schedule(drift).releasedToday.single().kind)
    }

    @Test fun aLongBreakEndingTodayIsAComeback() {
        val back = show("back", 0, 90, 97, 104, 111, 118)
        val row = schedule(back).releasedToday.single()
        assertEquals(BrinkReleaseKind.Comeback, row.kind)
        assertEquals(90, row.silentDays)
        assertNull("too few earlier gaps", BrinkExpectedReleasePolicy.comebackSilence(
            listOf(100L, 93L, 86L, 0L).map { today.minusDays(it) }))
        assertNull("a monthly show's usual month off is not a comeback", BrinkExpectedReleasePolicy.comebackSilence(
            listOf(150L, 120L, 90L, 60L, 30L, 0L).map { today.minusDays(it) }))
        assertNull("four times the usual gap but under 30 days", BrinkExpectedReleasePolicy.comebackSilence(
            listOf(25L, 24L, 23L, 22L, 21L, 0L).map { today.minusDays(it) }))
        assertNull("a weekly release on time", BrinkExpectedReleasePolicy.comebackSilence(
            listOf(35L, 28L, 21L, 14L, 7L, 0L).map { today.minusDays(it) }))
    }

    @Test fun releasedRowsCarryDurationAndPublishTime() {
        val feed = Show("feed", "Feed", "", "", "", 0, listOf(episode("today", "feed", at(today, 7), seconds = 2_700)) +
            (1L..4L).map { episode("w$it", "feed", at(today.minusWeeks(it), 7)) })
        val row = schedule(feed).releasedToday.single()
        assertEquals(2_700L, row.durationSeconds)
        assertEquals(at(today, 7), row.publishedAt)
    }
}
