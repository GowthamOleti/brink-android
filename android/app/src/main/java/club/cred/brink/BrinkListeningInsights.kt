package club.cred.brink

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/**
 * The iPhone Listening stats breakdowns, derived from the small recorder record only: daily totals (newest 400
 * days), played days and per-year show totals. Nothing here reads history, the catalogue or episode bodies.
 * Android does not keep finish dates, so the month and weekday charts measure time listened, not finishes.
 */
internal object BrinkListeningInsights {
    /** A day lights the streak once it has a minute of real playback; a stray scrub does not. */
    const val STREAK_MIN_MS = 60_000L
    const val GENRE_SLICES = 4

    data class Streaks(val current: Int, val best: Int)
    data class Genre(val label: String?, val ms: Long, val share: Float)
    data class HeatDay(val date: LocalDate, val ms: Long, val masked: Boolean)

    enum class Pattern { FamiliarVoice, WideRotation, SteadyHabit, WeekendRhythm, AcrossTheWeek, GenreFocus, LongForm, TakingShape }
    data class Persona(val pattern: Pattern, val percent: Int = 0, val count: Int = 0, val showId: String? = null,
        val genre: String? = null, val listenedMs: Long = 0)

    private fun days(stats: BrinkListeningStats, year: Int?): Sequence<Pair<LocalDate, Long>> = stats.daily.asSequence()
        .filter { (day, ms) -> ms > 0 && (year == null || day.startsWith("$year-")) }
        .mapNotNull { (day, ms) -> runCatching { LocalDate.parse(day) }.getOrNull()?.let { it to ms } }

    /**
     * Listening per elapsed day, counting quiet days in between. The span starts at the first listening day in the
     * period, not January 1, so someone who began nine days ago sees their total over nine days rather than over the
     * whole year (which read as "7 seconds"). It ends today, or on December 31 for a past year.
     */
    fun dailyAverageMs(stats: BrinkListeningStats, today: LocalDate, year: Int?): Long {
        val rows = days(stats, year).filter { !it.first.isAfter(today) }.toList()
        if (rows.isEmpty()) return 0
        val start = rows.minOf { it.first }
        val end = if (year != null) minOf(LocalDate.of(year, 12, 31), today) else today
        val elapsed = (ChronoUnit.DAYS.between(start, end) + 1).coerceAtLeast(1)
        return rows.sumOf { it.second } / elapsed
    }

    /**
     * The last seven days ending today, oldest first, for "Recent activity" (iPhone ListeningStatsView recentActivity).
     * In a year view, days before January 1 are left out. Quiet days read as zero.
     */
    fun recentActivity(stats: BrinkListeningStats, today: LocalDate, year: Int?): List<Pair<LocalDate, Long>> =
        (6 downTo 0).mapNotNull { back ->
            val day = today.minusDays(back.toLong())
            if (year != null && day.year != year) null else day to (stats.daily[day.toString()] ?: 0L).coerceAtLeast(0L)
        }

    /** The average over the days the chart shows, quiet days included. */
    fun recentAverageMs(days: List<Pair<LocalDate, Long>>): Long = if (days.isEmpty()) 0 else days.sumOf { it.second } / days.size

        /** Streaks over measured playback days only, as "Days listened" counts them; today may still be pending. */
    fun streaks(stats: BrinkListeningStats, today: LocalDate): Streaks {
        val lit = stats.playedDays.asSequence().filter { (stats.daily[it] ?: 0) >= STREAK_MIN_MS }
            .mapNotNull { runCatching { LocalDate.parse(it) }.getOrNull() }.filter { !it.isAfter(today) }.toSortedSet()
        var best = 0; var run = 0; var previous: LocalDate? = null
        lit.forEach { day ->
            run = if (previous?.plusDays(1) == day) run + 1 else 1
            best = maxOf(best, run); previous = day
        }
        var current = 0
        var cursor = if (today in lit) today else today.minusDays(1)
        while (cursor in lit) { current++; cursor = cursor.minusDays(1) }
        return Streaks(current, best)
    }

    /** Years with any daily listening, newest first; always includes the current year. */
    fun heatmapYears(stats: BrinkListeningStats, today: LocalDate): List<Int> =
        (days(stats, null).map { it.first.year }.toSet() + today.year).filter { it <= today.year }.sortedDescending()

    /** One calendar year as week columns from the locale's first weekday; days outside the year or after today are masked. */
    fun heatmap(stats: BrinkListeningStats, year: Int, today: LocalDate, firstDay: DayOfWeek): List<List<HeatDay>> {
        val first = LocalDate.of(year, 1, 1)
        val last = minOf(LocalDate.of(year, 12, 31), today)
        if (last.isBefore(first)) return emptyList()
        var start = first.with(TemporalAdjusters.previousOrSame(firstDay))
        val weeks = ArrayList<List<HeatDay>>(54)
        while (!start.isAfter(last)) {
            weeks += (0L until 7L).map { offset ->
                val date = start.plusDays(offset)
                HeatDay(date, stats.daily[date.toString()] ?: 0, date.year != year || date.isAfter(last))
            }
            start = start.plusWeeks(1)
        }
        return weeks
    }

    /**
     * Whole percentages that add up to 100 (largest remainder), so a legend never reads 33 + 33 + 33. Empty or
     * zero shares give zeros.
     */
    fun percents(shares: List<Float>): List<Int> {
        val total = shares.sum()
        if (shares.isEmpty() || total <= 0f) return List(shares.size) { 0 }
        val exact = shares.map { it / total * 100f }
        val result = exact.map { it.toInt() }.toMutableList()
        var left = 100 - result.sum()
        exact.indices.sortedByDescending { exact[it] - result[it] }.forEach { if (left > 0) { result[it]++; left-- } }
        return result
    }

    /** Five intensity levels: none, then quartiles of the year's busiest day. */
    fun level(ms: Long, peak: Long): Int = when {
        ms <= 0 || peak <= 0 -> 0
        else -> (1 + (ms * 4 - 1) / peak).toInt().coerceIn(1, 4)
    }

    /** Twelve months: January–December of [year], or the trailing twelve ending this month. */
    fun months(stats: BrinkListeningStats, today: LocalDate, year: Int?): List<Pair<YearMonth, Long>> {
        val buckets = if (year != null) (1..12).map { YearMonth.of(year, it) }
            else (11 downTo 0).map { YearMonth.from(today).minusMonths(it.toLong()) }
        val totals = HashMap<YearMonth, Long>()
        days(stats, year).forEach { (date, ms) -> totals.merge(YearMonth.from(date), ms, Long::plus) }
        return buckets.map { it to (totals[it] ?: 0L) }
    }

    /** Listening per weekday, ordered from the locale's first weekday. */
    fun weekdays(stats: BrinkListeningStats, year: Int?, firstDay: DayOfWeek): List<Pair<DayOfWeek, Long>> {
        val totals = LongArray(7)
        days(stats, year).forEach { (date, ms) -> totals[date.dayOfWeek.ordinal] += ms }
        return (0L until 7L).map { firstDay.plus(it) }.map { it to totals[it.ordinal] }
    }

    /** Show totals in [year], or summed over the years the record keeps. */
    fun shows(stats: BrinkListeningStats, year: Int?): List<Pair<String, Long>> {
        val totals = HashMap<String, Long>()
        stats.yearShows.forEach { (key, ms) ->
            if (ms > 0 && (year == null || key.startsWith("$year|"))) totals.merge(key.substringAfter('|'), ms, Long::plus)
        }
        return totals.entries.sortedByDescending { it.value }.map { it.key to it.value }
    }

    /**
     * Top genres by listening, the rest (and shows with no known genre) folded into one trailing bucket with a null
     * label. [genreOf] gives a show's primary genre, or null when it isn't known (an unfollowed show).
     */
    fun genres(shows: List<Pair<String, Long>>, genreOf: (String) -> String?): List<Genre> {
        val totals = LinkedHashMap<String, Long>()
        var other = 0L
        shows.forEach { (id, ms) -> genreOf(id)?.let { totals.merge(it, ms, Long::plus) } ?: run { other += ms } }
        val sum = totals.values.sum() + other
        if (sum <= 0) return emptyList()
        val ranked = totals.entries.sortedByDescending { it.value }
        other += ranked.drop(GENRE_SLICES).sumOf { it.value }
        return ranked.take(GENRE_SLICES).map { Genre(it.key, it.value, it.value.toFloat() / sum) } +
            listOfNotNull(Genre(null, other, other.toFloat() / sum).takeIf { other > 0 })
    }

    /**
     * An observed pattern, most specific first, once there are three hours to describe. Mirrors the iPhone
     * cascade; "Finishing momentum" becomes a streak pattern because Android doesn't record finish dates.
     */
    fun persona(listenedMs: Long, shows: List<Pair<String, Long>>, genres: List<Genre>,
        weekdays: List<Pair<DayOfWeek, Long>>, streaks: Streaks): Persona? {
        if (listenedMs < 3 * 3_600_000L || shows.isEmpty()) return null
        val showTotal = shows.sumOf { it.second }.coerceAtLeast(1)
        val topShare = shows.first().second.toFloat() / showTotal
        val weekTotal = weekdays.sumOf { it.second }
        val weekend = weekdays.filter { it.first == DayOfWeek.SATURDAY || it.first == DayOfWeek.SUNDAY }.sumOf { it.second }
        val activeWeekdays = weekdays.count { it.second > 0 }
        val hours = listenedMs / 3_600_000L
        fun percent(share: Float) = (share * 100).toInt().coerceIn(0, 100)
        val topGenre = genres.firstOrNull { it.label != null }
        return when {
            topShare >= .5f && shows.size >= 2 -> Persona(Pattern.FamiliarVoice, percent = percent(topShare), showId = shows.first().first)
            shows.size >= 12 && topShare < .25f -> Persona(Pattern.WideRotation, count = shows.size)
            streaks.best >= 14 -> Persona(Pattern.SteadyHabit, count = streaks.best)
            weekTotal > 0 && weekend.toFloat() / weekTotal >= .6f && activeWeekdays >= 2 ->
                Persona(Pattern.WeekendRhythm, percent = percent(weekend.toFloat() / weekTotal))
            activeWeekdays >= 6 && hours >= 10 -> Persona(Pattern.AcrossTheWeek, count = activeWeekdays)
            topGenre != null && topGenre.share >= .55f -> Persona(Pattern.GenreFocus, percent = percent(topGenre.share), genre = topGenre.label)
            hours >= 50 -> Persona(Pattern.LongForm, listenedMs = listenedMs)
            else -> Persona(Pattern.TakingShape, count = shows.size, listenedMs = listenedMs)
        }
    }
}
