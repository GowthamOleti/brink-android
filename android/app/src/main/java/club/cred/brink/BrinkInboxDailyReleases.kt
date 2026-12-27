package club.cred.brink

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal data class BrinkInboxReleaseDay(val showId: String, val date: LocalDate)

internal data class BrinkInboxDailyOverflow(
    val day: BrinkInboxReleaseDay,
    val showTitle: String,
    val extraCount: Int,
    val expanded: Boolean,
    val previewArtworkUrls: List<String> = emptyList(),
)

internal class BrinkInboxDailyReleases private constructor(
    val episodes: List<Episode>,
    private val overflow: Map<BrinkInboxReleaseDay, BrinkInboxDailyOverflow>,
) {
    data class Layout(val groups: List<InboxDayGroup>, val overflowByAnchor: Map<String, BrinkInboxDailyOverflow>)

    private class ReleaseBlock(val overflow: BrinkInboxDailyOverflow, var end: Int) {
        var moved: MutableList<Episode>? = null
    }

    /** Place controls after the first run for a bucket in the chosen sort, and group expanded rows there. */
    fun layout(groups: List<InboxDayGroup>, zone: ZoneId, checkActive: () -> Unit = {}): Layout {
        if (overflow.isEmpty()) return Layout(groups, emptyMap())
        val showsWithOverflow = overflow.keys.mapTo(HashSet(), BrinkInboxReleaseDay::showId)
        val anchors = HashMap<String, BrinkInboxDailyOverflow>()
        val arranged = groups.map { group ->
            val blocks = HashMap<BrinkInboxReleaseDay, ReleaseBlock>()
            val movedIds = HashSet<String>()
            group.episodes.forEachIndexed { index, episode ->
                checkActive()
                if (episode.showId !in showsWithOverflow || episode.publishedAt <= 0) return@forEachIndexed
                val date = Instant.ofEpochMilli(episode.publishedAt).atZone(zone).toLocalDate()
                val day = BrinkInboxReleaseDay(episode.showId, date)
                val entry = overflow[day] ?: return@forEachIndexed
                val block = blocks[day]
                when {
                    block == null -> blocks[day] = ReleaseBlock(entry, index)
                    block.end == index - 1 -> block.end = index
                    entry.expanded -> {
                        val moved = block.moved ?: mutableListOf<Episode>().also { block.moved = it }
                        moved.add(episode)
                        movedIds.add(episode.id)
                    }
                }
            }
            for (block in blocks.values) {
                val anchor = block.moved?.lastOrNull() ?: group.episodes[block.end]
                anchors[anchor.id] = block.overflow
            }
            if (movedIds.isEmpty()) group else {
                val movedByAnchor = blocks.values.mapNotNull { block -> block.moved?.let { block.end to it } }.toMap()
                group.copy(episodes = buildList(group.episodes.size) {
                    group.episodes.forEachIndexed { index, episode ->
                        if (episode.id !in movedIds) add(episode)
                        movedByAnchor[index]?.let(::addAll)
                    }
                })
            }
        }
        return Layout(arranged, anchors)
    }

    private class Bucket(val title: String, val limit: Int, val expanded: Boolean) {
        var count = 0
        val previewArtwork = mutableListOf<String>()
    }

    companion object {
        private val lastTimestamp = Instant.ofEpochMilli(Long.MAX_VALUE)

        /** The eligible Inbox window arrives newest first, so the first releases in each day get its budget. */
        fun cap(
            episodes: List<Episode>, default: BrinkInboxDailyLimit, overrides: Map<String, BrinkInboxDailyLimit>,
            expanded: Set<BrinkInboxReleaseDay>, zone: ZoneId, checkActive: () -> Unit = {},
        ): BrinkInboxDailyReleases {
            if (episodes.isEmpty() || (default == BrinkInboxDailyLimit.Unlimited && overrides.isEmpty())) {
                return BrinkInboxDailyReleases(episodes, emptyMap())
            }
            val buckets = HashMap<String, Bucket>()
            val overflow = HashMap<BrinkInboxReleaseDay, BrinkInboxDailyOverflow>()
            var visible: MutableList<Episode>? = null
            var day = LocalDate.MIN
            var start = Long.MAX_VALUE
            var last = Long.MIN_VALUE
            fun flushDay() {
                for ((showId, bucket) in buckets) {
                    val extraCount = bucket.count - bucket.limit
                    if (extraCount > 0) {
                        val key = BrinkInboxReleaseDay(showId, day)
                        overflow[key] = BrinkInboxDailyOverflow(key, bucket.title, extraCount, bucket.expanded, bucket.previewArtwork.toList())
                    }
                }
                buckets.clear()
            }
            episodes.forEachIndexed { index, episode ->
                checkActive()
                val limit = (overrides[episode.showId] ?: default).count
                if (limit == 0 || episode.publishedAt <= 0 || episode.showId.isBlank()) {
                    visible?.add(episode)
                    return@forEachIndexed
                }
                if (episode.publishedAt < start || episode.publishedAt > last) {
                    flushDay()
                    day = Instant.ofEpochMilli(episode.publishedAt).atZone(zone).toLocalDate()
                    start = day.atStartOfDay(zone).toInstant().toEpochMilli()
                    val dayEnd = day.plusDays(1).atStartOfDay(zone).toInstant()
                    last = minOf(dayEnd.minusMillis(1), lastTimestamp).toEpochMilli()
                }
                val bucket = buckets.getOrPut(episode.showId) {
                    Bucket(episode.showTitle, limit, BrinkInboxReleaseDay(episode.showId, day) in expanded)
                }
                bucket.count++
                if (!bucket.expanded && bucket.count > limit && bucket.previewArtwork.size < 3) {
                    bucket.previewArtwork.add(episode.artworkUrl)
                }
                if (bucket.count <= limit || bucket.expanded) visible?.add(episode)
                else if (visible == null) visible = episodes.subList(0, index).toMutableList()
            }
            flushDay()
            return BrinkInboxDailyReleases(visible ?: episodes, overflow)
        }
    }
}
