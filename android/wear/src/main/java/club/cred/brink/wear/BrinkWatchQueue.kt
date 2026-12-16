package club.cred.brink.wear

import android.content.Context
import androidx.core.content.edit
import club.cred.brink.wear.protocol.BrinkPeerStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Only download replicas are persisted. Deleting and re-saving the same episode cannot resurrect a queue entry. */
internal class BrinkWatchQueue(context: Context, private val library: BrinkWatchLibrary) {
    private val prefs = BrinkWatchControls.preferences(context)
    private val order = MutableStateFlow(prefs.getString("localQueue", "").orEmpty().split(',')
        .filter(String::isNotEmpty).distinct().take(BrinkWatchStoragePolicy.MAX_EPISODES))
    val replicas = order.asStateFlow()

    fun entries() = resolve(order.value, library.entries.value)

    @Synchronized fun add(episode: BrinkWatchEpisode, first: Boolean) {
        if (library.find(episode.id)?.replica != episode.replica || !eligible(episode)) return
        val rest = entries().map { it.replica } - episode.replica
        save(if (first) listOf(episode.replica) + rest else rest + episode.replica)
    }

    // Keep explicit offline choices. Only seed an empty queue from playable phone downloads.
    @Synchronized fun continueFromPhone(current: BrinkWatchEpisode, upcoming: List<String>) {
        val rest = entries().filterNot { it.replica == current.replica }
        save(rest.map { it.replica }.ifEmpty { phoneOrder(current.id, upcoming, library.entries.value) })
    }

    @Synchronized fun remove(replica: String) = save(order.value - replica)

    private fun save(next: List<String>) {
        if (next == order.value) return
        prefs.edit { putString("localQueue", next.joinToString(",")) }
        order.value = next
    }

    companion object {
        fun phoneOrder(current: String, upcoming: List<String>, saved: List<BrinkWatchEpisode>) =
            upcoming.distinct().filterNot { it == current }.mapNotNull { id ->
                saved.firstOrNull { it.id == id && eligible(it) }?.replica
            }

        fun canAdvanceShared(downloadedSource: Boolean, downloadedTarget: Boolean, timer: Long, now: Long) =
            (!downloadedSource || downloadedTarget) && timer != -1L && !BrinkWatchControlPolicy.expired(timer, now)

        fun canAdvance(expected: BrinkWatchEpisode, head: BrinkWatchEpisode?, timer: Long, now: Long): Boolean =
            head?.replica == expected.replica && head.appliedVersion == expected.appliedVersion &&
                eligible(head) && timer != -1L && !BrinkWatchControlPolicy.expired(timer, now)

        fun eligible(item: BrinkWatchEpisode) =
            item.state == BrinkWatchDownloadState.Ready && item.syncStatus != BrinkPeerStatus.Conflict

        fun resolve(order: List<String>, saved: List<BrinkWatchEpisode>): List<BrinkWatchEpisode> =
            order.distinct().mapNotNull { replica -> saved.firstOrNull { it.replica == replica && eligible(it) } }
    }
}
