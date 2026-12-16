package club.cred.brink

import androidx.core.content.edit

import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale

/** Listening History filters (iPhone ListeningHistoryView HistoryFilter). */
internal enum class BrinkHistoryFilter { All, InProgress, Played }

/** Listening History orders (iPhone HistorySort). Recent first is the default. */
internal enum class BrinkHistorySort { Recent, Oldest, ShowName, Length }

/** Date sections, in the iPhone order: Today, Yesterday, Earlier this week, This month, then month names. */
internal sealed interface BrinkHistoryBucket {
    data object Today : BrinkHistoryBucket
    data object Yesterday : BrinkHistoryBucket
    data object ThisWeek : BrinkHistoryBucket
    data object ThisMonth : BrinkHistoryBucket
    data class Month(val month: YearMonth) : BrinkHistoryBucket
    data object Undated : BrinkHistoryBucket
}

/** The few catalog fields the show-name and length orders need; rich episode bodies are never kept. */
internal data class BrinkHistorySortKey(val showTitle: String, val title: String, val durationSeconds: Long)

internal object BrinkHistoryPolicy {
    private const val SORT_KEY = "historySort"

    fun played(entry: ListeningEntry, completed: Set<String>): Boolean = entry.episodeId in completed

    /** Started and not finished. A row whose position was reset counts under All only. */
    fun inProgress(entry: ListeningEntry, completed: Set<String>, resumes: Map<String, ListeningEntry>): Boolean =
        entry.episodeId !in completed && (resumes[entry.episodeId]?.positionMs ?: entry.positionMs) > 0

    fun matches(filter: BrinkHistoryFilter, entry: ListeningEntry, completed: Set<String>,
        resumes: Map<String, ListeningEntry>): Boolean = when (filter) {
        BrinkHistoryFilter.All -> true
        BrinkHistoryFilter.InProgress -> inProgress(entry, completed, resumes)
        BrinkHistoryFilter.Played -> played(entry, completed)
    }

    fun counts(history: List<ListeningEntry>, completed: Set<String>, resumes: Map<String, ListeningEntry>): Map<BrinkHistoryFilter, Int> {
        var started = 0
        var finished = 0
        for (entry in history) {
            if (played(entry, completed)) finished++
            else if (inProgress(entry, completed, resumes)) started++
        }
        return mapOf(BrinkHistoryFilter.All to history.size, BrinkHistoryFilter.InProgress to started, BrinkHistoryFilter.Played to finished)
    }

    fun bucket(lastPlayedAt: Long, today: LocalDate, zone: ZoneId): BrinkHistoryBucket {
        if (lastPlayedAt <= 0) return BrinkHistoryBucket.Undated
        val day = Instant.ofEpochMilli(lastPlayedAt).atZone(zone).toLocalDate()
        val days = ChronoUnit.DAYS.between(day, today)
        return when {
            days <= 0L -> BrinkHistoryBucket.Today
            days == 1L -> BrinkHistoryBucket.Yesterday
            days < 7 -> BrinkHistoryBucket.ThisWeek
            days < 30 -> BrinkHistoryBucket.ThisMonth
            else -> BrinkHistoryBucket.Month(YearMonth.from(day))
        }
    }

    private fun bucketRank(bucket: BrinkHistoryBucket): Long = when (bucket) {
        BrinkHistoryBucket.Today -> 0
        BrinkHistoryBucket.Yesterday -> 1
        BrinkHistoryBucket.ThisWeek -> 2
        BrinkHistoryBucket.ThisMonth -> 3
        // Newer months first, then rows without a date.
        is BrinkHistoryBucket.Month -> 4L + (Int.MAX_VALUE.toLong() - bucket.month.year * 12L - bucket.month.monthValue)
        BrinkHistoryBucket.Undated -> Long.MAX_VALUE
    }

    /**
     * Section order stays fixed and the sort applies inside each section, as on iPhone. [keys] is needed only for the
     * show-name and length orders; entries without a key (not in the catalog any more) are dropped from those orders.
     */
    fun order(entries: List<ListeningEntry>, sort: BrinkHistorySort, keys: Map<String, BrinkHistorySortKey>?,
        today: LocalDate, zone: ZoneId, locale: Locale = Locale.getDefault()): List<String> {
        val collator = java.text.Collator.getInstance(locale).apply { strength = java.text.Collator.SECONDARY }
        val rows = if (sort == BrinkHistorySort.ShowName || sort == BrinkHistorySort.Length)
            entries.filter { keys?.containsKey(it.episodeId) == true } else entries
        val rank = rows.associate { it.episodeId to bucketRank(bucket(it.lastPlayedAt, today, zone)) }
        fun title(entry: ListeningEntry) = keys?.get(entry.episodeId)?.title.orEmpty()
        val bySection = compareBy<ListeningEntry> { rank.getValue(it.episodeId) }
        val within: Comparator<ListeningEntry> = when (sort) {
            BrinkHistorySort.Recent -> compareByDescending { it.lastPlayedAt }
            BrinkHistorySort.Oldest -> compareBy { it.lastPlayedAt }
            BrinkHistorySort.ShowName -> Comparator { a, b -> collator.compare(keys!!.getValue(a.episodeId).showTitle, keys.getValue(b.episodeId).showTitle) }
            BrinkHistorySort.Length -> compareByDescending { keys!!.getValue(it.episodeId).durationSeconds }
        }
        val tie = Comparator<ListeningEntry> { a, b -> collator.compare(title(a), title(b)) }.thenBy { it.episodeId }
        return rows.sortedWith(bySection.then(within).then(tie)).map { it.episodeId }
    }

    /** Whole percent listened, for "N% listened"; null without a known length or a saved position. */
    fun percentListened(positionMs: Long, durationSeconds: Long): Int? {
        if (positionMs <= 0 || durationSeconds <= 0) return null
        return ((positionMs.toDouble() / (durationSeconds * 1000.0)) * 100).let { kotlin.math.round(it).toInt() }.coerceIn(1, 99)
    }

    fun savedSort(context: android.content.Context): BrinkHistorySort {
        val name = BrinkStorage.preferences(context.applicationContext, "brink-native").getString(SORT_KEY, null)
        return BrinkHistorySort.entries.firstOrNull { it.name == name } ?: BrinkHistorySort.Recent
    }

    fun saveSort(context: android.content.Context, sort: BrinkHistorySort) {
        BrinkStorage.preferences(context.applicationContext, "brink-native").edit { putString(SORT_KEY, sort.name) }
    }
}
