package club.cred.brink

import android.content.Context
import androidx.media3.common.MediaItem
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

internal data class PlaybackProgressUpdate(val episodeId: String, val positionMs: Long, val elapsedMs: Long)
internal data class PlaybackPositionUpdate(val episodeId: String, val positionMs: Long)
internal data class PlaybackRestorePlan(val items: List<MediaItem>, val positionMs: Long, val revision: PlaybackStorageRevision, val restoreEpoch: Long)

/** The service captures player values on main; this single owner performs all durable work in order. */
internal class BrinkPlaybackPersistence(context: Context,
    private val executor: ExecutorService = BrinkPersistenceExecutor.executor) {
    private val app = context.applicationContext
    private val progress by lazy { BrinkProgress(app) }
    private val playback by lazy { BrinkPlaybackStore(app) }
    private val playbackItems by lazy { BrinkPlaybackMediaItems(app) }
    fun isCompleted(id: String): Boolean = runCatching { id in progress.completedIds() }.getOrDefault(false)
    fun committedPosition(id: String): Long = progress.committedPosition(id)

    fun restorePlan(includeDetachedQueue: Boolean = false, drainAutoQueue: Boolean = false, allowVideo: Boolean = true,
        canDrain: () -> Boolean = { true }): CompletableFuture<PlaybackRestorePlan?> = enqueue {
        progress.revision()
        // Legacy initialization can itself create a playback record. Retry until the returned
        // plan is tied to one committed library/session generation.
        if (drainAutoQueue) {
            val cold = try { BrinkStorage.transaction(app) {
                if (!canDrain() || BrinkStorage.restoring) return@transaction null
                val result = BrinkAutoQueueStore.drainCold(app, BrinkStorage.restoreEpoch())
                if (!canDrain()) throw ColdAutoQueueOwnershipLost()
                result
            } } catch (_: ColdAutoQueueOwnershipLost) { null }
            cold?.addedIds?.let { BrinkAutoQueueOwnership.added(app, it) }
            if (cold?.handledTokens?.isNotEmpty() == true) BrinkLauncherShortcuts.refresh(app)
        }
        while (true) {
            val before = BrinkStorage.playbackRevision()
            val plan = BrinkStorage.transaction(app) {
                val saved = playback.snapshot()
                val currentId = saved.currentId ?: (if (includeDetachedQueue) saved.queue.firstOrNull() else null) ?: return@transaction null
                val ids = listOf(currentId) + saved.queue.filterNot { it == currentId }
                // Cold external controls resolve the saved timeline only, never the whole catalogue.
                val items = BrinkCatalogStore.previews(app, ids).map { episode -> playbackItems.create(requireNotNull(episode) {
                    "Saved playback contains an unavailable library item"
                }, allowVideo) }
                PlaybackRestorePlan(items,
                    if (saved.currentId == null) progress.position(currentId)
                    else if (currentId in progress.completedIds()) 0L else saved.positionMs, before, BrinkStorage.restoreEpoch())
            }
            if (before == BrinkStorage.playbackRevision()) return@enqueue plan
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    private var lastShortcutCurrent: String? = null
    fun checkpoint(epoch: Long, update: PlaybackProgressUpdate?, snapshot: PlaybackSnapshot?,
        autoQueue: PlaybackAutoQueueReceipt? = null, position: PlaybackPositionUpdate? = null,
        publishProgress: Boolean = false): CompletableFuture<Boolean> {
        // Copy caller-owned collections now, never read a mutable service token set on the writer.
        val captured = snapshot?.copy(queue = snapshot.queue.toList())
        val receipt = autoQueue?.copy(tokens = autoQueue.tokens.toList())
        require(receipt == null || captured != null) { "Queue acknowledgement requires its matching snapshot" }
        require(position == null || captured == null) { "A timeline save already includes its playhead" }
        return enqueue {
            val result = mutate(epoch, receipt) {
                if (captured == null && receipt == null && !publishProgress) BrinkStorage.suppressSyncForCheckpoint()
                position?.let { check(playback.savePosition(it.episodeId, it.positionMs)) { "Playback timeline must be saved before its playhead" } }
                update?.let { progress.record(it.episodeId, it.positionMs, it.elapsedMs, checkpoint = true, publishCheckpoint = publishProgress) }
                captured?.let { saveSnapshot(it, receipt, epoch) }
            }
            if (result && captured != null) refreshShortcut(captured.currentId)
            result
        }
    }

    fun advance(epoch: Long, previousId: String, previousDurationMs: Long, elapsedMs: Long,
        snapshot: PlaybackSnapshot, autoQueue: PlaybackAutoQueueReceipt? = null): CompletableFuture<Boolean> {
        val next = snapshot.copy(queue = snapshot.queue.toList())
        val receipt = autoQueue?.copy(tokens = autoQueue.tokens.toList())
        return enqueue {
            val result = mutate(epoch, receipt) {
                playback.advance(previousId, previousDurationMs, elapsedMs, next)
                // Same outer transaction as completion/replay, position and queue advancement.
                if (receipt != null) saveSnapshot(next, receipt, epoch)
            }
            if (result) refreshShortcut(next.currentId)
            result
        }
    }

    private fun refreshShortcut(currentId: String?) {
        if (currentId == lastShortcutCurrent) return
        lastShortcutCurrent = currentId
        BrinkLauncherShortcuts.refresh(app)
    }

    fun drainAutoQueueCold(epoch: Long, expectedPlaybackRevision: Long, isCurrent: () -> Boolean): CompletableFuture<BrinkAutoQueueStore.ColdResult?> = enqueue {
        val result = try { BrinkStorage.transaction(app) {
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch() || !isCurrent() ||
                expectedPlaybackRevision != BrinkStorage.playbackRevision().playback) return@transaction null
            if (playback.snapshot().currentId != null) return@transaction null
            val cold = BrinkAutoQueueStore.drainCold(app, epoch)
            if (!isCurrent()) throw ColdAutoQueueOwnershipLost()
            cold
        } } catch (_: ColdAutoQueueOwnershipLost) { null }
        result?.addedIds?.let { BrinkAutoQueueOwnership.added(app, it) }
        if (result?.handledTokens?.isNotEmpty() == true) BrinkLauncherShortcuts.refresh(app)
        result
    }

    private class ColdAutoQueueOwnershipLost : RuntimeException()

    private fun saveSnapshot(snapshot: PlaybackSnapshot, receipt: PlaybackAutoQueueReceipt?, epoch: Long) {
        if (receipt == null) playback.save(snapshot)
        else check(BrinkAutoQueueStore.commitSnapshotAndAck(app, snapshot, receipt.generation, receipt.tokens, epoch))
    }

    fun replay(epoch: Long, id: String): CompletableFuture<Boolean> = enqueue { mutate(epoch) { progress.replay(id) } }
    fun complete(epoch: Long, id: String, positionMs: Long, elapsedMs: Long = 0): CompletableFuture<Boolean> = enqueue {
        mutate(epoch) { progress.record(id, positionMs, elapsedMs, completed = true); BrinkKeptPlayed.record(app, listOf(id)) }
    }
    fun clearSleepTimer(epoch: Long): CompletableFuture<Boolean> = enqueue {
        mutate(epoch) { BrinkStorage.preferences(app, "brink-native").commitChanges { remove("sleepUntil") } }
    }

    private fun mutate(epoch: Long, receipt: PlaybackAutoQueueReceipt? = null, action: () -> Unit): Boolean {
        return BrinkStorage.transaction(app) {
            // Check inside the transaction: a replacement library may have committed while this
            // command waited behind another writer. Older checkpoints must never overwrite it.
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return@transaction false
            if (receipt != null && (receipt.restoreEpoch != epoch || BrinkAutoQueueStore.state(app).generation != receipt.generation))
                return@transaction false
            action()
            true
        }
    }

    private fun <T> enqueue(action: () -> T): CompletableFuture<T> {
        val result = CompletableFuture<T>()
        try {
            executor.execute {
                try { result.complete(action()) }
                catch (failure: Throwable) { result.completeExceptionally(failure) }
            }
        } catch (closed: RejectedExecutionException) { result.completeExceptionally(closed) }
        return result
    }

    /** Drain the final checkpoint even after the service scope is cancelled; never wait on main. */
    fun closeAfterDrain() { if (executor !== BrinkPersistenceExecutor.executor) executor.shutdown() }
}
