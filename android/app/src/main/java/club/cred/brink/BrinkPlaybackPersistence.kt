package club.cred.brink

import android.content.Context
import androidx.media3.common.MediaItem
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.RejectedExecutionException

internal data class PlaybackProgressUpdate(val episodeId: String, val positionMs: Long, val elapsedMs: Long)
internal data class PlaybackRestorePlan(val items: List<MediaItem>, val positionMs: Long, val revision: PlaybackStorageRevision, val restoreEpoch: Long)

/** The service captures player values on main; this single owner performs all durable work in order. */
internal class BrinkPlaybackPersistence(context: Context,
    private val executor: ExecutorService = BrinkPersistenceExecutor.executor) {
    private val app = context.applicationContext
    private val progress by lazy { BrinkProgress(app) }
    private val playback by lazy { BrinkPlaybackStore(app) }
    private data class CachedListening(val snapshot: ListeningSnapshot, val revision: PlaybackStorageRevision, val epoch: Long)
    @Volatile private var cached = CachedListening(ListeningSnapshot(emptyList(), emptySet(), 0), PlaybackStorageRevision(-1, -1, -1), -1)

    fun isCompleted(id: String): Boolean {
        val value = cached
        val revision = BrinkStorage.playbackRevision()
        return value.epoch == BrinkStorage.restoreEpoch() && value.revision.progress == revision.progress && id in value.snapshot.completed
    }

    fun refreshProgress(): CompletableFuture<Unit> = enqueue { refreshListening() }
    private fun refreshListening() {
        val current = BrinkStorage.playbackRevision()
        if (cached.epoch == BrinkStorage.restoreEpoch() && cached.revision.progress == current.progress) return
        BrinkStorage.transaction(app) {
            cached = CachedListening(progress.snapshot(), BrinkStorage.playbackRevision(), BrinkStorage.restoreEpoch())
        }
    }

    fun restorePlan(includeDetachedQueue: Boolean = false, drainAutoQueue: Boolean = false, canDrain: () -> Boolean = { true }): CompletableFuture<PlaybackRestorePlan?> = enqueue {
        // Legacy initialization can itself create a playback record. Retry until the returned
        // plan is tied to one committed library/session generation.
        if (drainAutoQueue) {
            val cold = try { BrinkStorage.transaction(app) {
                if (!canDrain() || BrinkStorage.restoring) return@transaction null
                val result = BrinkAutoQueueStore.drainCold(app, BrinkStorage.restoreEpoch())
                if (!canDrain()) throw ColdAutoQueueOwnershipLost()
                result
            } } catch (_: ColdAutoQueueOwnershipLost) { null }
            if (cold?.handledTokens?.isNotEmpty() == true) BrinkLauncherShortcuts.refresh(app)
        }
        while (true) {
            val before = BrinkStorage.playbackRevision()
            val plan = BrinkStorage.transaction(app) {
                val saved = playback.snapshot()
                val listening = progress.snapshot()
                cached = CachedListening(listening, before, BrinkStorage.restoreEpoch())
                val currentId = saved.currentId ?: (if (includeDetachedQueue) saved.queue.firstOrNull() else null) ?: return@transaction null
                val ids = listOf(currentId) + saved.queue.filterNot { it == currentId }
                // Cold external controls resolve the saved timeline only, never the whole catalogue.
                val items = ids.map { id -> episodeMediaItem(app, requireNotNull(BrinkCatalogStore.preview(app, id)) {
                    "Saved playback contains an unavailable library item"
                }) }
                PlaybackRestorePlan(items,
                    if (currentId in listening.completed) 0L else if (saved.currentId == null) BrinkProgressPolicy.position(listening, currentId) else saved.positionMs, before, BrinkStorage.restoreEpoch())
            }
            if (before == BrinkStorage.playbackRevision()) return@enqueue plan
        }
        @Suppress("UNREACHABLE_CODE") null
    }

    private var lastShortcutCurrent: String? = null
    fun checkpoint(epoch: Long, update: PlaybackProgressUpdate?, snapshot: PlaybackSnapshot?,
        autoQueue: PlaybackAutoQueueReceipt? = null): CompletableFuture<Boolean> {
        // Copy caller-owned collections now, never read a mutable service token set on the writer.
        val captured = snapshot?.copy(queue = snapshot.queue.toList())
        val receipt = autoQueue?.copy(tokens = autoQueue.tokens.toList())
        require(receipt == null || captured != null) { "Queue acknowledgement requires its matching snapshot" }
        return enqueue {
        val result = mutate(epoch, receipt) {
            // Periodic position saves touch progress rows only; see BrinkProgress for the document mirror.
            update?.let { progress.record(it.episodeId, it.positionMs, it.elapsedMs, checkpoint = true) }
            captured?.let { saveSnapshot(it, receipt, epoch) }
        }
        if (result && snapshot != null && snapshot.currentId != lastShortcutCurrent) {
            lastShortcutCurrent = snapshot.currentId
            BrinkLauncherShortcuts.refresh(app)
        }
        result
        }
    }

    fun advance(epoch: Long, previousId: String, previousDurationMs: Long, elapsedMs: Long,
        nextId: String?, queue: List<String>, autoQueue: PlaybackAutoQueueReceipt? = null): CompletableFuture<Long?> {
        val pending = queue.toList()
        val receipt = autoQueue?.copy(tokens = autoQueue.tokens.toList())
        return enqueue {
            var position: Long? = null
            mutate(epoch, receipt) {
                position = nextId?.let(progress::position) ?: 0L
                val next = PlaybackSnapshot(nextId, pending, requireNotNull(position))
                playback.advance(previousId, previousDurationMs, elapsedMs, next)
                // Same outer transaction as completion/replay, position and queue advancement.
                if (receipt != null) saveSnapshot(next, receipt, epoch)
            }
            position
        }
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
        if (result?.handledTokens?.isNotEmpty() == true) BrinkLauncherShortcuts.refresh(app)
        result
    }

    private class ColdAutoQueueOwnershipLost : RuntimeException()

    private fun saveSnapshot(snapshot: PlaybackSnapshot, receipt: PlaybackAutoQueueReceipt?, epoch: Long) {
        if (receipt == null) playback.save(snapshot)
        else check(BrinkAutoQueueStore.commitSnapshotAndAck(app, snapshot, receipt.generation, receipt.tokens, epoch))
    }

    fun replay(epoch: Long, id: String): CompletableFuture<Boolean> = enqueue { mutate(epoch) { progress.replay(id) } }
    fun complete(epoch: Long, id: String, positionMs: Long): CompletableFuture<Boolean> = enqueue {
        mutate(epoch) { progress.record(id, positionMs, 0, completed = true) }
    }
    fun clearSleepTimer(epoch: Long): CompletableFuture<Boolean> = enqueue {
        mutate(epoch) { BrinkStorage.preferences(app, "brink-native").edit().remove("sleepUntil").commit() }
    }

    private fun mutate(epoch: Long, receipt: PlaybackAutoQueueReceipt? = null, action: () -> Unit): Boolean {
        val applied = BrinkStorage.transaction(app) {
            // Check inside the transaction: a replacement library may have committed while this
            // command waited behind another writer. Older checkpoints must never overwrite it.
            if (BrinkStorage.restoring || epoch != BrinkStorage.restoreEpoch()) return@transaction false
            if (receipt != null && (receipt.restoreEpoch != epoch || BrinkAutoQueueStore.state(app).generation != receipt.generation))
                return@transaction false
            action()
            true
        }
        if (applied) refreshListening()
        return applied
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
