package club.cred.brink

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

internal data class InboxDayGroup(val id: String, val label: String, val episodes: List<Episode>)

/** Home owns a followed-show inbox, independent of Up Next or catalog discovery. */
internal object BrinkInboxPolicy {
    fun followedEpisodes(shows: List<Show>, followed: Set<String>): List<Episode> = shows
        .filter { it.id in followed }.flatMap { it.episodes }.distinctBy { it.id }
        .sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id })

    /** Calendar dates use the device zone (including DST); week starts follow its locale. */
    fun filter(episodes: List<Episode>, selected: String, priorityShows: Set<String>, today: LocalDate,
        zone: ZoneId, locale: Locale = Locale.getDefault()): List<Episode> {
        if (selected == "All") return episodes
        if (selected == "Priority") return episodes.filter { it.showId in priorityShows }
        val start = when (selected) {
            "Today" -> today
            "Yesterday" -> today.minusDays(1)
            "This week" -> today.with(java.time.temporal.TemporalAdjusters.previousOrSame(
                java.time.temporal.WeekFields.of(locale).firstDayOfWeek))
            else -> return episodes
        }.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = (if (selected == "Yesterday") today else today.plusDays(1))
            .atStartOfDay(zone).toInstant().toEpochMilli()
        return episodes.filter { it.publishedAt > 0 && it.publishedAt >= start && it.publishedAt < end }
    }

    /** Up to six unstarted releases from the last seven days, newest first across followed shows. */
    fun carousel(episodes: List<Episode>, resumes: Map<String, ListeningEntry>, completed: Set<String>,
        nowMs: Long = System.currentTimeMillis(), archived: Set<String> = emptySet()): List<Episode> {
        val cutoff = (nowMs - NEW_RELEASE_WINDOW_MS).coerceAtLeast(1L)
        return episodes.asSequence()
            .filter { it.publishedAt in cutoff..nowMs }
            .filter { it.id !in completed && it.id !in archived && (resumes[it.id]?.positionMs ?: 0) == 0L }
            .sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id })
            .take(6).toList()
    }

    internal const val NEW_RELEASE_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    fun continueListening(episodes: List<Episode>, resumes: Map<String, ListeningEntry>, completed: Set<String>,
        currentId: String?, currentPositionMs: Long): List<Episode> {
        return continueListening(episodes.associateBy { it.id }, resumes, completed, currentId, currentPositionMs)
    }

    fun continueListening(byId: Map<String, Episode>, resumes: Map<String, ListeningEntry>, completed: Set<String>,
        currentId: String?, currentPositionMs: Long): List<Episode> {
        val current = currentId?.takeIf { currentPositionMs > 0 && it !in completed && it in byId }
        val ids = listOfNotNull(current) + resumes.values.filter { it.positionMs > 0 && it.episodeId !in completed }
            .sortedByDescending { it.lastPlayedAt }.map { it.episodeId }
        return ids.distinct().mapNotNull(byId::get).take(8)
    }

    fun groups(episodes: List<Episode>, today: LocalDate, zone: ZoneId, locale: Locale = Locale.getDefault()): List<InboxDayGroup> {
        val dated = linkedMapOf<LocalDate, MutableList<Episode>>()
        val earlier = mutableListOf<Episode>()
        episodes.sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }).forEach { episode ->
            val date = episode.publishedAt.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it).atZone(zone).toLocalDate() }
            if (date == null) earlier += episode else dated.getOrPut(date) { mutableListOf() } += episode
        }
        val groups = dated.entries.sortedByDescending { it.key }.map { (date, rows) ->
            val label = when (date) {
                today -> "Today"
                today.minusDays(1) -> "Yesterday"
                else -> date.format(DateTimeFormatter.ofPattern(if (date.year == today.year) "EEE, d MMM" else "d MMM yyyy", locale))
            }
            InboxDayGroup(date.toString(), label, rows)
        }
        return groups + if (earlier.isNotEmpty()) listOf(InboxDayGroup("earlier", "Earlier releases", earlier)) else emptyList()
    }
}
