package club.cred.brink

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.Month

/**
 * One calendar year of listening for the Year in Review story (iPhone BrinkYearInReview), built only from the
 * small listening-stats record the Listening stats page already reads: daily totals, played days, per-year show
 * totals and the per-year count of episodes played. So the story and the stats page never disagree.
 *
 * Android keeps no finish dates, so the iPhone's "Longest episodes" page, its "Episodes finished" count and the
 * covers of what was finished on the biggest day have no source here and are left out rather than invented. The
 * count shown instead is "Episodes played", the same number the stats recap shows.
 */
internal data class BrinkYearInReview(
    val year: Int,
    val totalMs: Long,
    /** Days with real in-app playback in the year, as Listening stats counts them. */
    val daysListened: Int,
    /** Days the story covers so far: today's day of the year while it runs, then the whole counted year. */
    val daysInYear: Int,
    /** First longest run of consecutive listening days, as day-of-year indexes from 0, both ends included. */
    val longestStreak: IntRange?,
    /** 1..12, or null without listening. */
    val busiestMonth: Int?,
    val busiestMonthMs: Long,
    /** Up to three months with listening, in calendar order, for the guess. */
    val busiestMonthChoices: List<Int>,
    /** Twelve monthly totals, January first, or empty without listening. The chart's shape only. */
    val monthMs: List<Long>,
    /** Seven weekday totals, Monday first (ISO), or empty without listening. */
    val weekdayMs: List<Long>,
    val busiestWeekday: DayOfWeek?,
    val biggestDay: LocalDate?,
    val biggestDayMs: Long,
    /** Show id and listened ms, most first, at most [BrinkYearInReviewBuilder.TOP_SHOWS]. */
    val topShows: List<Pair<String, Long>>,
    val showCount: Int,
    /** The top show's part of all per-show listening, 0..1. */
    val topShowShare: Float,
    /** Distinct episodes played this year (the stats recap's count). */
    val episodesPlayed: Int,
    /** Listening days as day-of-year indexes from 0, for the streak page's dot calendar. */
    val listenedDayIndexes: Set<Int>,
    val listenerType: ListenerType?,
    val stillUpdating: Boolean,
) {
    enum class ListenerType { Loyalist, Explorer, Regular, Marathoner }

    val longestStreakDays: Int get() = longestStreak?.let { it.last - it.first + 1 } ?: 0
    val hasStory: Boolean get() = totalMs >= BrinkYearInReviewBuilder.MINIMUM_STORY_MS

    /** How many usual listening days fit in the biggest one, when at least double. */
    val usualDayMultiple: Int? get() {
        if (daysListened <= 1 || totalMs <= 0) return null
        val multiple = biggestDayMs.toDouble() / (totalMs.toDouble() / daysListened)
        return if (multiple.isFinite() && multiple >= 2) Math.round(multiple).toInt() else null
    }

    enum class Page { Intro, Time, TopShow, Shows, BusiestMonth, Weekday, BiggestDay, Streak, ListenerType, Outro }

    /** The iPhone's page rules, without "Longest episodes" (no finish dates on Android). */
    fun pages(): List<Page> = Page.entries.filter { page ->
        when (page) {
            Page.Intro, Page.Outro -> true
            Page.Time -> totalMs > 0
            Page.TopShow -> topShows.isNotEmpty()
            Page.Shows -> topShows.size > 1
            Page.BusiestMonth -> busiestMonth != null
            // A pattern needs at least a week of listening days behind it.
            Page.Weekday -> busiestWeekday != null && daysListened >= 7
            Page.BiggestDay -> biggestDay != null && daysListened >= 7
            Page.Streak -> longestStreakDays >= MINIMUM_STREAK_DAYS
            Page.ListenerType -> listenerType != null
        }
    }

    companion object {
        /** Two days in a row is not yet a streak worth a page. */
        const val MINIMUM_STREAK_DAYS = 3
    }
}

internal object BrinkYearInReviewBuilder {
    const val TOP_SHOWS = 5
    /** A recap needs three hours of listening in the year; below that no entry point offers one. */
    const val MINIMUM_STORY_MS = 3 * 3_600_000L
    private const val FIRST_FULL_YEAR = 2026
    private const val LOYALIST_SHARE = .3f
    private const val EXPLORER_SHOWS = 15
    private const val EXPLORER_MAXIMUM_SHARE = .2f
    private const val REGULAR_DAY_SHARE = .6
    private const val MARATHONER_MS_PER_DAY = 90 * 60_000L
    private const val LISTENER_TYPE_MINIMUM_DAYS = 7

    /** Archive years end on 25 December, as on iPhone; 2026 and later count through 31 December. */
    fun cutoff(year: Int): LocalDate = if (year >= FIRST_FULL_YEAR) LocalDate.of(year + 1, 1, 1) else LocalDate.of(year, 12, 26)
    fun lastCountedDay(year: Int): LocalDate = cutoff(year).minusDays(1)
    fun stillUpdating(year: Int, today: LocalDate): Boolean = today.isBefore(cutoff(year))

    fun daysInYear(year: Int, today: LocalDate): Int =
        if (stillUpdating(year, today) && today.year == year) today.dayOfYear else lastCountedDay(year).dayOfYear

    /** Listening counted for [year]: the daily totals the stats recap sums, inside the story's cutoff. */
    fun countedMs(stats: BrinkListeningStats, year: Int): Long {
        val cutoff = cutoff(year)
        return stats.daily.entries.sumOf { (key, ms) ->
            val day = day(key) ?: return@sumOf 0L
            if (ms > 0 && day.year == year && day.isBefore(cutoff)) ms else 0L
        }
    }

    /** Library highlights the current year's story through December, once there is one to tell. */
    fun libraryBannerYear(today: LocalDate, total: (Int) -> Long): Int? =
        today.year.takeIf { today.month == Month.DECEMBER && total(it) >= MINIMUM_STORY_MS }

    /** The year Listening stats offers: January still belongs to last year's story; else this year, then last year. */
    fun featuredYear(today: LocalDate, total: (Int) -> Long): Int? {
        val preferred = if (today.month == Month.JANUARY) today.year - 1 else today.year
        val alternate = if (today.month == Month.JANUARY) today.year else today.year - 1
        return when {
            total(preferred) >= MINIMUM_STORY_MS -> preferred
            total(alternate) >= MINIMUM_STORY_MS -> alternate
            else -> null
        }
    }

    /** Pure and cheap: one pass over at most 400 daily rows and the year's show totals. Call off the main thread. */
    fun build(stats: BrinkListeningStats, year: Int, today: LocalDate): BrinkYearInReview {
        val cutoff = cutoff(year)
        var total = 0L
        val byMonth = LongArray(12)
        val byWeekday = LongArray(7)
        var biggest: Pair<LocalDate, Long>? = null
        stats.daily.forEach { (key, ms) ->
            val day = day(key) ?: return@forEach
            if (ms <= 0 || day.year != year || !day.isBefore(cutoff)) return@forEach
            total += ms
            byMonth[day.monthValue - 1] += ms
            byWeekday[day.dayOfWeek.ordinal] += ms
            // The first of equal days, so the answer is the same on every build.
            val best = biggest
            if (best == null || ms > best.second || (ms == best.second && day.isBefore(best.first))) biggest = day to ms
        }
        val hasListening = total > 0
        val played = stats.playedDays.asSequence().mapNotNull(::day)
            .filter { it.year == year && it.isBefore(cutoff) }.toSortedSet()
        // The streak lights a day once it has a minute of real playback, as the stats page's streak does.
        val lit = played.filter { (stats.daily[it.toString()] ?: 0L) >= BrinkListeningInsights.STREAK_MIN_MS }
            .map { it.dayOfYear - 1 }
        val months = (1..12).filter { byMonth[it - 1] > 0 }
            .sortedWith(compareByDescending<Int> { byMonth[it - 1] }.thenBy { it }).take(3)
        val busiestMonth = months.firstOrNull()
        val weekday = if (!hasListening) null else DayOfWeek.entries.maxWithOrNull(
            compareBy<DayOfWeek> { byWeekday[it.ordinal] }.thenByDescending { it.ordinal })
        // Not believable: more than a day, or more than the year.
        val believableBiggest = biggest?.takeIf { it.second in 1..86_400_000L && it.second <= total }
        val shows = stats.yearShows.asSequence().filter { (key, ms) -> ms > 0 && key.startsWith("$year|") }
            .map { (key, ms) -> key.substringAfter('|') to ms }
            .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first }).toList()
        val showTotal = shows.sumOf { it.second }
        val share = if (showTotal > 0) (shows.first().second.toFloat() / showTotal).coerceIn(0f, 1f) else 0f
        val daysListened = played.size
        val daysInYear = daysInYear(year, today)
        return BrinkYearInReview(
            year = year,
            totalMs = total,
            daysListened = daysListened,
            daysInYear = daysInYear,
            longestStreak = longestStreak(lit),
            busiestMonth = busiestMonth,
            busiestMonthMs = busiestMonth?.let { byMonth[it - 1] } ?: 0L,
            busiestMonthChoices = months.sorted(),
            monthMs = if (hasListening) byMonth.toList() else emptyList(),
            weekdayMs = if (hasListening) byWeekday.toList() else emptyList(),
            busiestWeekday = weekday,
            biggestDay = believableBiggest?.first,
            biggestDayMs = believableBiggest?.second ?: 0L,
            topShows = shows.take(TOP_SHOWS),
            showCount = shows.size,
            topShowShare = share,
            episodesPlayed = (stats.yearEpisodes["$year"] ?: 0).coerceAtLeast(0),
            listenedDayIndexes = played.mapTo(HashSet()) { it.dayOfYear - 1 },
            listenerType = listenerType(share, shows.size, daysListened, daysInYear, total),
            stillUpdating = stillUpdating(year, today),
        )
    }

    /** The first rule that holds, in the iPhone's order, so a year has one answer; null names no type. */
    fun listenerType(topShare: Float, showCount: Int, daysListened: Int, daysInYear: Int, totalMs: Long): BrinkYearInReview.ListenerType? {
        if (daysListened < LISTENER_TYPE_MINIMUM_DAYS) return null
        return when {
            showCount > 1 && topShare >= LOYALIST_SHARE -> BrinkYearInReview.ListenerType.Loyalist
            showCount >= EXPLORER_SHOWS && topShare < EXPLORER_MAXIMUM_SHARE -> BrinkYearInReview.ListenerType.Explorer
            daysInYear > 0 && daysListened.toDouble() / daysInYear >= REGULAR_DAY_SHARE -> BrinkYearInReview.ListenerType.Regular
            totalMs / daysListened >= MARATHONER_MS_PER_DAY -> BrinkYearInReview.ListenerType.Marathoner
            else -> null
        }
    }

    /** The first longest run of consecutive day indexes. */
    fun longestStreak(days: List<Int>): IntRange? {
        val sorted = days.distinct().sorted()
        val first = sorted.firstOrNull() ?: return null
        var best = first..first
        var start = first
        var previous = first
        sorted.drop(1).forEach { day ->
            if (day != previous + 1) start = day
            if (day - start > best.last - best.first) best = start..day
            previous = day
        }
        return best
    }

    private fun day(key: String): LocalDate? = runCatching { LocalDate.parse(key) }.getOrNull()
}
