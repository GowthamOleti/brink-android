package club.cred.brink

import android.content.Context

/** Thin ID/number snapshot. Active timeline ownership remains on the service looper. */
internal data class BrinkQueueSortSnapshot(val mode: BrinkQueueSort, val pending: List<String>, val saved: PlaybackSnapshot,
    val detached: Boolean, val epoch: Long, val libraryRevision: Long, val playbackRevision: Long,
    val historySerial: Long, val positions: Map<String, Long>)

internal object BrinkQueueSortStore {
    private fun remaining(mode: BrinkQueueSort) = mode == BrinkQueueSort.Shortest || mode == BrinkQueueSort.Longest
    fun capture(context: Context, mode: BrinkQueueSort, activeIds: List<String>?, epoch: Long): BrinkQueueSortSnapshot = BrinkStorage.transaction(context) {
        check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch()) { "Library changed" }
        val saved = BrinkPlaybackStore(context).snapshot()
        val pending = activeIds?.toList() ?: saved.queue
        require(pending.distinct().size == pending.size)
        val progress = if (remaining(mode)) BrinkProgress(context).snapshot() else null
        val revision = BrinkStorage.playbackRevision()
        BrinkQueueSortSnapshot(mode, pending, saved, activeIds == null, epoch, revision.library, revision.playback,
            BrinkQueueHistoryStore.invalidationSerial(), if (progress == null) emptyMap() else pending.associateWith { BrinkProgressPolicy.position(progress, it) })
    }
    fun current(snapshot: BrinkQueueSortSnapshot): Boolean = !BrinkStorage.restoring && snapshot.epoch == BrinkStorage.restoreEpoch() &&
        snapshot.libraryRevision == BrinkStorage.playbackRevision().library && snapshot.historySerial == BrinkQueueHistoryStore.invalidationSerial()

    /** Call on IO. Each transaction reads at most 32 lightweight previews. */
    fun sorted(context: Context, snapshot: BrinkQueueSortSnapshot, checkActive: () -> Unit = {}): List<String> {
        if (snapshot.mode == BrinkQueueSort.Shuffle) {
            return BrinkQueueSortPolicy.shuffled(snapshot.pending) {
                checkActive()
                check(current(snapshot)) { "Library changed" }
            }
        }
        val keys = ArrayList<BrinkQueueSortKey>(snapshot.pending.size)
        for (chunk in snapshot.pending.chunked(32)) {
            checkActive(); check(current(snapshot)) { "Library changed" }
            keys.addAll(BrinkStorage.transaction(context) {
                BrinkQueueSortPolicy.keys(chunk, snapshot.positions, { BrinkCatalogStore.preview(context, it) }) {
                    checkActive(); check(current(snapshot)) { "Library changed" }
                }
            })
        }
        return BrinkQueueSortPolicy.sorted(keys, snapshot.mode, context.resources.configuration.locales[0]) { checkActive(); check(current(snapshot)) { "Library changed" } }
    }
    /** Returns whether undo was saved. Detached reorder and history share this SQL commit. */
    fun commit(context: Context, snapshot: BrinkQueueSortSnapshot, sorted: List<String>, canCommit: () -> Boolean,
        checkActive: () -> Unit = {}): Boolean = BrinkStorage.transaction(context) {
        checkActive(); check(current(snapshot) && canCommit()) { "Queue changed" }
        require(sorted.size == snapshot.pending.size && sorted.toSet() == snapshot.pending.toSet()) { "Sort must preserve every queue ID" }
        if (snapshot.detached) check(snapshot.playbackRevision == BrinkStorage.playbackRevision().playback) { "Queue changed" }
        if (remaining(snapshot.mode)) {
            val latest = BrinkProgress(context).snapshot()
            check(snapshot.pending.all { BrinkProgressPolicy.position(latest, it) == snapshot.positions[it] }) { "Listening progress changed" }
        }
        if (sorted == snapshot.pending) return@transaction true
        val label = if (snapshot.mode == BrinkQueueSort.Shuffle) "Before shuffling queue" else "Before sorting queue"
        val history = BrinkQueueHistoryStore.capture(context, label, snapshot.pending, snapshot.epoch)
        if (snapshot.detached) BrinkPlaybackStore(context).save(snapshot.saved.copy(queue = sorted))
        checkActive(); check(current(snapshot) && canCommit()) { "Queue changed" }
        history != BrinkQueueHistoryCapture.Failed && history != BrinkQueueHistoryCapture.TooLarge
    }
}
