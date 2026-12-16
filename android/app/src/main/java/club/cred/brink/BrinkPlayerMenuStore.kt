package club.cred.brink

import android.content.Context

internal data class BrinkPlayerMenuMutation(val epoch: Long, val action: BrinkPlayerMenuAction, val id: String,
    val position: Long, val duration: Long, val elapsed: Long, val pending: List<String>)

internal object BrinkPlayerMenuStore {
    /** Ordered IO only. Progress, next resume/replay, pending queue and mailbox ack commit together. */
    fun commit(context: Context, mutation: BrinkPlayerMenuMutation, receipt: PlaybackAutoQueueReceipt?,
        canCommit: () -> Boolean, checkActive: () -> Unit = {}): PlaybackSnapshot = BrinkStorage.transaction(context) {
        fun checkCurrent() { checkActive(); check(!BrinkStorage.restoring && mutation.epoch == BrinkStorage.restoreEpoch() && canCommit()) { "Playback changed" } }
        checkCurrent()
        require(receipt == null || receipt.restoreEpoch == mutation.epoch) { "Automatic queue belongs to another library" }
        require(mutation.id.isNotBlank() && mutation.pending.all { it.isNotBlank() && it != mutation.id } && mutation.pending.distinct().size == mutation.pending.size)
        require(mutation.action != BrinkPlayerMenuAction.NextEpisode || mutation.pending.isNotEmpty())
        val nextId = mutation.pending.firstOrNull()
        val progress = BrinkProgress(context)
        val intro = nextId?.let { id ->
            val preview = requireNotNull(BrinkCatalogStore.preview(context, id)) { "The next episode is unavailable" }
            require(preview.id == id && !preview.detailsLoaded)
            BrinkShowPreferencesStore(context).get(preview.showId).skipIntroSeconds
        } ?: 0
        val completed = mutation.action == BrinkPlayerMenuAction.MarkPlayed
        var nextPosition = 0L
        val replayNext = nextId != null && nextId in progress.completedIds() && nextId !in progress.replayingIds()
        progress.update { listening ->
            nextPosition = if (nextId == null) 0L else BrinkShowPlaybackPolicy.initialPosition(BrinkProgressPolicy.position(listening, nextId), intro)
            val now = System.currentTimeMillis()
            val after = BrinkProgressPolicy.record(listening, mutation.id,
                if (completed) maxOf(mutation.position, mutation.duration).coerceAtLeast(0) else mutation.position.coerceAtLeast(0),
                mutation.elapsed.coerceAtLeast(0), completed, now)
            // One progress write: a played next episode replays from the start but stays played (iPhone 12-12).
            if (replayNext) BrinkProgressPolicy.replay(after, nextId!!, now) else after
        }
        if (replayNext) progress.markReplaying(nextId!!)
        if (completed) BrinkKeptPlayed.record(context, listOf(mutation.id))
        val snapshot = PlaybackSnapshot(nextId, mutation.pending.drop(1), nextPosition)
        if (receipt == null) BrinkPlaybackStore(context).save(snapshot)
        else check(BrinkAutoQueueStore.commitSnapshotAndAck(context, snapshot, receipt.generation, receipt.tokens, mutation.epoch)) { "Automatic queue changed" }
        checkCurrent()
        snapshot
    }
}
