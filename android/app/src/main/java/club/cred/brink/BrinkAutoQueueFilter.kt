package club.cred.brink

import androidx.core.content.edit

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId

/**
 * Per-show Auto Add filters and daily limit (iPhone 12-12). Length bounds are minutes; episodes with unknown lengths
 * pass them. Title words match case-insensitively: Includes needs any word, Excludes refuses every word. Filters apply
 * to future releases only: a release refused here is settled by the ledger and never added later.
 */
data class BrinkAutoQueueFilter(
    val minMinutes: Int? = null,
    val maxMinutes: Int? = null,
    val titleIncludes: String = "",
    val titleExcludes: String = "",
    /** Automatic additions from this show per local day. Playing or removing an episode doesn't free a slot. */
    val dailyLimit: Int? = null,
    /** iPhone "Include Trailers and Bonus Episodes": off by default, so itunes:episodeType trailer and bonus are skipped. */
    val includeTrailers: Boolean = false,
    /** iPhone "Current Season Only": releases numbered for an older season than the feed's newest are skipped. */
    val currentSeasonOnly: Boolean = false,
) {
    val hasFilters: Boolean get() = minMinutes != null || maxMinutes != null || titleIncludes.isNotBlank() || titleExcludes.isNotBlank() ||
        includeTrailers || currentSeasonOnly
    val isEmpty: Boolean get() = !hasFilters && dailyLimit == null

    /** Reversed bounds are swapped, values clamped, and words trimmed so saved filters always make sense. */
    fun normalized(): BrinkAutoQueueFilter {
        var low = minMinutes?.coerceIn(1, MAX_MINUTES)
        var high = maxMinutes?.coerceIn(1, MAX_MINUTES)
        if (low != null && high != null && low > high) { val swap = low; low = high; high = swap }
        return BrinkAutoQueueFilter(low, high, titleIncludes.trim().take(MAX_WORDS_LENGTH), titleExcludes.trim().take(MAX_WORDS_LENGTH),
            dailyLimit?.coerceIn(1, MAX_DAILY_LIMIT), includeTrailers, currentSeasonOnly)
    }

    /** [currentSeason]: the newest season number in the show's feed, when the feed numbers seasons. */
    fun passes(episode: Episode, currentSeason: Int? = null): Boolean {
        if (!includeTrailers && BrinkAutoQueueEpisodeKinds.extra(episode)) return false
        if (currentSeasonOnly && currentSeason != null && episode.seasonNumber != null && episode.seasonNumber < currentSeason) return false
        val seconds = episode.durationSeconds
        if (seconds > 0) {
            val minutes = seconds / 60.0
            if (minMinutes != null && minutes < minMinutes) return false
            if (maxMinutes != null && minutes > maxMinutes) return false
        }
        val title = episode.title.lowercase()
        val include = words(titleIncludes)
        if (include.isNotEmpty() && include.none { it in title }) return false
        if (words(titleExcludes).any { it in title }) return false
        return true
    }

    internal fun json(): JSONObject = JSONObject().apply {
        minMinutes?.let { put("min", it) }; maxMinutes?.let { put("max", it) }
        if (titleIncludes.isNotBlank()) put("includes", titleIncludes)
        if (titleExcludes.isNotBlank()) put("excludes", titleExcludes)
        dailyLimit?.let { put("daily", it) }
        if (includeTrailers) put("trailers", true)
        if (currentSeasonOnly) put("season", true)
    }

    companion object {
        const val MAX_MINUTES = 600
        const val MAX_DAILY_LIMIT = 50
        const val MAX_WORDS_LENGTH = 200
        val dailyChoices: List<Int?> = listOf(null, 1, 2, 3, 5, 10, 20, 50)

        fun words(text: String): List<String> = text.lowercase().split(',', ' ', '\n', '\t')
            .map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(20)

        fun decode(raw: Any?): BrinkAutoQueueFilter? {
            val json = raw as? JSONObject ?: return null
            fun int(key: String) = if (json.has(key)) json.getInt(key) else null
            return BrinkAutoQueueFilter(int("min"), int("max"), json.optString("includes", ""), json.optString("excludes", ""),
                int("daily"), json.optBoolean("trailers", false), json.optBoolean("season", false)).normalized().takeUnless { it.isEmpty }
        }

        /** A show without saved filters still skips trailers and bonus episodes, as iPhone Auto Add does. */
        fun admits(filter: BrinkAutoQueueFilter?, episode: Episode, currentSeason: Int?): Boolean =
            (filter ?: BrinkAutoQueueFilter()).passes(episode, currentSeason)

        fun currentSeason(episodes: List<Episode>): Int? = episodes.mapNotNull { it.seasonNumber }.maxOrNull()
    }
}

internal object BrinkAutoQueueEpisodeKinds {
    fun extra(episode: Episode): Boolean = episode.episodeType == BrinkFeedMetadata.TRAILER || episode.episodeType == BrinkFeedMetadata.BONUS
}

/** Device-local count of automatic additions per show and local day. */
internal object BrinkAutoQueueDailyBudget {
    fun key(showId: String) = "auto-queue-daily:$showId"
    fun day(now: Long, zone: ZoneId = ZoneId.systemDefault()): String = Instant.ofEpochMilli(now).atZone(zone).toLocalDate().toString()

    /** IDs already added automatically today; another day's record counts as empty. */
    fun usedToday(raw: String?, today: String): Set<String> {
        val json = runCatching { raw?.let(::JSONObject) }.getOrNull() ?: return emptySet()
        if (json.optString("day") != today) return emptySet()
        val ids = json.optJSONArray("ids") ?: return emptySet()
        return (0 until minOf(ids.length(), BrinkAutoQueueFilter.MAX_DAILY_LIMIT * 2)).mapTo(LinkedHashSet()) { ids.getString(it) }
    }

    fun encode(today: String, ids: Collection<String>): String =
        JSONObject().put("day", today).put("ids", JSONArray(ids.toList().takeLast(BrinkAutoQueueFilter.MAX_DAILY_LIMIT * 2))).toString()

    /** Newest releases win the remaining slots. [candidates] is oldest first, as the queue policy orders them. */
    fun admit(candidates: List<Episode>, limit: Int?, used: Set<String>): List<Episode> {
        if (limit == null) return candidates
        val fresh = candidates.filter { it.id !in used }
        val remaining = (limit - used.size).coerceAtLeast(0)
        return if (fresh.size <= remaining) fresh else fresh.takeLast(remaining)
    }
}

/**
 * Which waiting episodes Auto Add put in Up Next, for the "Auto-added" / "Manually queued" row notes (iPhone 12-12).
 * Bounded and device-local; adding an episode by hand clears its mark.
 */
internal object BrinkAutoQueueOwnership {
    private const val FAMILY = "brink-auto-queue-ownership"
    private const val KEY = "ids"
    private const val LIMIT = 200
    fun ids(context: android.content.Context): Set<String> = BrinkStorage.stringSet(context.applicationContext, FAMILY, KEY)
    fun added(context: android.content.Context, episodeIds: Collection<String>) {
        if (episodeIds.isEmpty()) return
        val next = (ids(context) + episodeIds).toList().takeLast(LIMIT).toSet()
        BrinkStorage.preferences(context.applicationContext, FAMILY).edit { putStringSet(KEY, next) }
    }
    fun manual(context: android.content.Context, episodeIds: Collection<String>) {
        val current = ids(context)
        if (episodeIds.none { it in current }) return
        BrinkStorage.preferences(context.applicationContext, FAMILY).edit { putStringSet(KEY, current - episodeIds.toSet()) }
    }
}
