package club.cred.brink

import android.os.Bundle
import androidx.media3.common.Player
import androidx.media3.session.SessionCommand
import club.cred.brink.thirdparty.PocketCastsUpNextSort
import club.cred.brink.thirdparty.PocketCastsUpNextSortEntry
import java.text.Collator
import java.util.Locale

internal enum class BrinkQueueSort(val label: String) {
    Newest("Newest to oldest"), Oldest("Oldest to newest"), Shortest("Shortest remaining first"),
    Longest("Longest remaining first"), ShowName("Show name"), Shuffle("Shuffle current order")
}

internal data class BrinkQueueSortKey(val entry: PocketCastsUpNextSortEntry, val showName: String?)

internal object BrinkQueueSortPolicy {
    fun keys(ids: List<String>, positions: Map<String, Long>, preview: (String) -> Episode?, checkActive: () -> Unit): List<BrinkQueueSortKey> {
        require(ids.distinct().size == ids.size && ids.all { it.isNotBlank() })
        return ids.map { id ->
            checkActive()
            val episode = preview(id)
            require(episode == null || episode.id == id && !episode.detailsLoaded) { "Queue sorting requires the requested preview" }
            val duration = episode?.durationSeconds?.takeIf { it > 0 }?.coerceAtMost(Long.MAX_VALUE / 1000)?.times(1000)
            BrinkQueueSortKey(PocketCastsUpNextSortEntry(id, episode?.publishedAt?.takeIf { it > 0 },
                duration?.let { (it - (positions[id] ?: 0).coerceIn(0, it)).coerceAtLeast(0) }),
                episode?.showTitle?.trim()?.takeIf(String::isNotEmpty))
        }
    }
    fun sorted(entries: List<BrinkQueueSortKey>, mode: BrinkQueueSort, locale: Locale = Locale.getDefault(),
        checkActive: () -> Unit = {}): List<String> {
        if (mode == BrinkQueueSort.Shuffle) return shuffled(entries.map { it.entry.id }, checkActive)
        val comparator: Comparator<BrinkQueueSortKey> = if (mode == BrinkQueueSort.ShowName) {
            val collator = Collator.getInstance(locale).apply { strength = Collator.SECONDARY }
            Comparator { first, second ->
                val left = first.showName
                val right = second.showName
                when {
                    left == null -> if (right == null) 0 else 1
                    right == null -> -1
                    else -> collator.compare(left, right)
                }
            }
        } else {
            val ordering = PocketCastsUpNextSort.valueOf(mode.name)
            Comparator { first, second -> ordering.compare(first.entry, second.entry) }
        }
        return entries.sortedWith { first, second -> checkActive(); comparator.compare(first, second) }.map { it.entry.id }
    }
    fun shuffled(ids: List<String>, checkActive: () -> Unit): List<String> {
        checkActive()
        return ids.shuffled().also { checkActive() }
    }

    /** A single pending-range edit leaves the current window, position and play intent untouched. */
    fun apply(player: Player, before: List<String>, sorted: List<String>): Boolean {
        require(before.size == sorted.size && before.toSet() == sorted.toSet() && sorted.distinct().size == sorted.size)
        val start = player.currentMediaItemIndex + 1
        require(player.currentMediaItem != null && (start until player.mediaItemCount).map { player.getMediaItemAt(it).mediaId } == before) { "Queue changed" }
        if (sorted == before) return false
        val items = (start until player.mediaItemCount).associate { player.getMediaItemAt(it).mediaId to player.getMediaItemAt(it) }
        player.replaceMediaItems(start, player.mediaItemCount, sorted.map { items.getValue(it) })
        return true
    }
}
internal object BrinkQueueSortCommands {
    const val ACTION = "club.cred.brink.queue.SORT"
    val sort = SessionCommand(ACTION, Bundle.EMPTY)
    fun arguments(mode: BrinkQueueSort, epoch: Long) = Bundle().apply { putString("mode", mode.name); putLong("epoch", epoch) }
    fun parse(args: Bundle): Pair<BrinkQueueSort, Long>? = runCatching {
        if (args.keySet() != setOf("mode", "epoch")) return null
        val mode = args.get("mode") as? String ?: return null
        val epoch = args.get("epoch") as? Long ?: return null
        if (epoch < 0) return null
        BrinkQueueSort.valueOf(mode) to epoch
    }.getOrNull()
}
