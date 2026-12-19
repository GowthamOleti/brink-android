package club.cred.brink

import androidx.core.content.edit

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Service and UI share transactional progress, independently of the bounded recent history.
 *
 * Storage layout:
 * - History and saved positions live in [BrinkProgressTable] rows, and revision/total in its meta
 *   row, so a playback checkpoint writes a few rows instead of every entry ever played.
 * - The `brink-progress` document keeps `completed` (read and observed elsewhere) and a mirror of
 *   the old JSON layout (`history`, `resumes`, `total`, `revision`). The mirror is refreshed on
 *   every non-checkpoint write, completions, new episodes and at least every [MIRROR_INTERVAL_MS]
 *   while playing, so an older build installed over this one still finds the listener's progress.
 * - `tables` marks the revision at which the document and tables last agreed. A document edited by
 *   a build without tables (no marker, or a different revision) is imported into the tables.
 */
class BrinkProgress(context: Context) {
    private val app = context.applicationContext
    private val prefs = BrinkStorage.preferences(app, "brink-progress")

    fun revision(): Long = BrinkStorage.transaction(app) { currentMeta().revision }

    fun snapshot(): ListeningSnapshot = BrinkStorage.transaction(app) { current().snapshot }

    internal fun completedIds(): Set<String> = BrinkStorage.stringSet(app, "brink-progress", "completed")

    /** Played episodes being listened to again. They stay played, and resume from the replay's own playhead. */
    internal fun replayingIds(): Set<String> = BrinkStorage.stringSet(app, "brink-progress", REPLAYING)

    /** The current episode marked played from elsewhere keeps resuming from its place until it finishes or is unmarked. */
    internal fun keepPlaceWhilePlayed(id: String) { if (id.isNotBlank()) setReplaying(id, true) }

    /** After a caller applied [BrinkProgressPolicy.replay] in its own write: the played episode resumes its replay. */
    internal fun markReplaying(id: String) { if (id.isNotBlank() && id in completedIds()) setReplaying(id, true) }

    private fun startsFromZero(id: String) = id in completedIds() && id !in replayingIds()

    private fun setReplaying(id: String, replaying: Boolean) {
        val current = replayingIds()
        if ((id in current) == replaying) return
        val next = if (replaying) (current + id).toList().takeLast(REPLAYING_LIMIT).toSet() else current - id
        prefs.edit { putStringSet(REPLAYING, next) }
    }

    /** Widgets must not trigger legacy document migration on a cold launcher refresh. */
    internal fun widgetPosition(id: String): Long =
        if (tablesAuthoritative()) BrinkStorage.readCommittedResume(id) ?: 0L else 0L

    internal fun widgetHistory(): List<String> = BrinkStorage.transaction(app) {
        if (!tablesAuthoritative()) emptyList()
        else BrinkStorage.progressTables(app, write = false) { db ->
            BrinkProgressTable.history(db, limit = 9).map { it.episodeId }
        }
    }

    fun position(id: String): Long = BrinkStorage.transaction(app) {
        currentMeta()
        if (startsFromZero(id)) 0L
        else BrinkStorage.progressTables(app, write = false) { BrinkProgressTable.resume(it, id)?.positionMs ?: 0 }
    }

    /** Playback startup adopts legacy rows before an automatic transition needs a WAL read. */
    internal fun committedPosition(id: String): Long {
        if (!tablesAuthoritative()) return position(id)
        if (startsFromZero(id)) return 0L
        val saved = BrinkStorage.readCommittedResume(id) ?: return position(id)
        return if (startsFromZero(id)) 0L else saved
    }

    /** [checkpoint] marks the playback service's periodic position save: rows only, no document rewrite. */
    fun record(id: String, position: Long, elapsed: Long, completed: Boolean = false, checkpoint: Boolean = false,
        publishCheckpoint: Boolean = false) {
        if (id.isBlank()) return
        BrinkStorage.transaction(app) {
            val meta = currentMeta()
            val (previous, first) = BrinkStorage.progressTables(app, write = false) { db ->
                BrinkProgressTable.resume(db, id) to (BrinkProgressTable.historyHead(db) == id)
            }
            val entry = BrinkProgressPolicy.recordedEntry(id, previous, position, elapsed, System.currentTimeMillis())
            val next = BrinkProgressTable.Meta(meta.revision + 1, BrinkProgressPolicy.plus(meta.totalMs, elapsed.coerceAtLeast(0)))
            val statusChanged = completed && id !in completedIds()
            val crossesZero = ((previous?.positionMs ?: 0L) > 0L) != (entry.positionMs > 0L)
            val publish = !checkpoint || publishCheckpoint || !first || statusChanged || crossesZero
            cached = null
            BrinkStorage.progressTables(app, write = true, publish = publish) { db ->
                BrinkProgressTable.record(db, entry, first)
                BrinkProgressTable.setMeta(db, next)
            }
            if (!first) BrinkRecentWidgets.refresh(app)
            if (statusChanged) check(prefs.commitChanges { putStringSet("completed", completedIds() + id) }) { "Listening completion could not be saved" }
            if (completed) setReplaying(id, false)
            if (!checkpoint || statusChanged || !first || SystemClock.elapsedRealtime() - lastMirrorAt >= MIRROR_INTERVAL_MS) {
                writeDocument(current().snapshot, next.revision)
            }
        }
    }

    fun markCompleted(id: String, completed: Boolean) {
        if (id.isBlank()) return
        // Unmarking during a replay keeps the replay's newer place (iPhone 12-12); otherwise the old playhead goes.
        val keepPlace = !completed && id in replayingIds()
        setReplaying(id, false)
        if (keepPlace) { update { it.copy(completed = it.completed - id) }; return }
        // Unmarking is a status edit, like the bulk one: it clears played and the playhead without moving the episode to
        // the top of History as if it had just been played (replay() is for actually starting it again).
        update { if (completed) it.copy(completed = it.completed + id)
            else BrinkProgressPolicy.markManyCompleted(it, setOf(id), completed = false) }
    }

    fun markManyCompleted(ids: Collection<String>, completed: Boolean) {
        val selected = ids.asSequence().filter { it.isNotBlank() }.distinct().take(100).toSet()
        if (selected.isEmpty()) return
        if (!completed) {
            val replaying = replayingIds()
            if (replaying.any { it in selected }) prefs.edit { putStringSet(REPLAYING, replaying - selected) }
        }
        update { BrinkProgressPolicy.markManyCompleted(it, selected, completed) }
    }

    /** Whole-show status action. The catalogue streams IDs; only the final completed set grows.
     * One snapshot and one durable revision, with no write when every ID was already completed. */
    fun markAllCompleted(ids: Sequence<String>): Int = BrinkStorage.transaction(app) {
        val previous = snapshot()
        val completed = previous.completed.toMutableSet()
        var added = 0
        for (id in ids) if (id.isNotBlank() && completed.add(id)) added++
        if (added > 0) write(previous.copy(completed = completed), checkpoint = false)
        added
    }

    /** iPhone "Unmark show as listened": clears the show's played marks in one revision, streaming its IDs. */
    fun unmarkAllCompleted(ids: Sequence<String>): Int = BrinkStorage.transaction(app) {
        val previous = snapshot()
        val removing = ids.filterTo(HashSet()) { it.isNotBlank() && it in previous.completed }
        if (removing.isNotEmpty()) {
            val replaying = replayingIds()
            if (replaying.any { it in removing }) prefs.edit { putStringSet(REPLAYING, replaying - removing) }
            write(BrinkProgressPolicy.markManyCompleted(previous, removing, completed = false), checkpoint = false)
        }
        removing.size
    }

    /** A new play of a finished item starts from zero and becomes eligible for future resume. */
    fun replay(id: String) {
        if (id.isBlank()) return
        // A second start of an unfinished replay resumes it rather than restarting from zero again.
        if (id in replayingIds()) return
        update { BrinkProgressPolicy.replay(it, id, System.currentTimeMillis()) }
        if (id in completedIds()) setReplaying(id, true)
    }

    /** Deleted imported files leave History, resume points and played marks. */
    internal fun forget(ids: Set<String>) {
        if (ids.isEmpty()) return
        update { it.copy(history = it.history.filterNot { entry -> entry.episodeId in ids }, resumes = it.resumes - ids, completed = it.completed - ids) }
    }

    internal fun restorePosition(id: String, position: Long) = BrinkStorage.transaction(app) {
        val old = current().snapshot
        val updated = BrinkProgressPolicy.restorePosition(old, id, position)
        if (updated !== old) write(updated, checkpoint = true, mirrorDocument = false)
    }

    internal fun forgetPosition(id: String) = BrinkStorage.transaction(app) {
        val old = current().snapshot
        val updated = BrinkProgressPolicy.forgetPosition(old, id)
        if (updated !== old) write(updated, checkpoint = true, mirrorDocument = false)
    }

    /** Clearing the recent-history display must not erase independent saved positions, or the listening total. */
    fun clearHistory() { update { it.copy(history = emptyList()) } }

    /** Changes History only, not playback position, played status, totals or downloads. */
    internal fun removeFromHistory(id: String) = BrinkStorage.transaction(app) {
        val meta = currentMeta()
        val nextRevision = meta.revision + 1
        BrinkStorage.progressTables(app, write = true) { db ->
            if (BrinkProgressTable.removeHistory(db, id)) {
                BrinkProgressTable.setMeta(db, meta.copy(revision = nextRevision))
                // Keep the bounded downgrade mirror consistent without reading/serializing resume rows.
                val history = BrinkProgressPolicy.entries(BrinkProgressTable.history(db)).toString()
                check(prefs.commitChanges { putString("history", history).putLong("revision", nextRevision)
                    .putLong("tables", nextRevision) }) { "Listening history could not be saved" }
                cached = null
                BrinkRecentWidgets.refresh(app)
            }
        }
    }

    /** Removes several History rows in one transaction and one mirror write; positions and played marks stay. */
    internal fun removeFromHistory(ids: Set<String>) = BrinkStorage.transaction(app) {
        if (ids.isEmpty()) return@transaction
        val meta = currentMeta()
        val nextRevision = meta.revision + 1
        BrinkStorage.progressTables(app, write = true) { db ->
            var removed = false
            for (id in ids) if (BrinkProgressTable.removeHistory(db, id)) removed = true
            if (removed) {
                BrinkProgressTable.setMeta(db, meta.copy(revision = nextRevision))
                val history = BrinkProgressPolicy.entries(BrinkProgressTable.history(db)).toString()
                check(prefs.commitChanges { putString("history", history).putLong("revision", nextRevision)
                    .putLong("tables", nextRevision) }) { "Listening history could not be saved" }
                cached = null
                BrinkRecentWidgets.refresh(app)
            }
        }
    }

    fun export(): JSONObject = BrinkProgressPolicy.encode(snapshot())

    /** IDs with a saved position, optionally limited to [among]; no JSON is built or parsed. */
    fun inProgress(among: Set<String>? = null): Set<String> =
        snapshot().resumes.values.asSequence().filter { it.positionMs > 0 && (among == null || it.episodeId in among) }.map { it.episodeId }.toSet()

    fun restore(json: JSONObject) {
        val snapshot = BrinkProgressPolicy.decode(json)
        BrinkStorage.transaction(app) { replaceAll(snapshot, current().revision + 1) }
    }

    /** One decode/write for compound playback operations; caller transforms an immutable snapshot. */
    internal fun update(transform: (ListeningSnapshot) -> ListeningSnapshot) = BrinkStorage.transaction(app) {
        write(transform(current().snapshot), checkpoint = false)
    }

    /** The table is authoritative. Importing a library must not serialize all of its resume rows. */
    internal fun fillFromIphone(transform: (ListeningSnapshot) -> ListeningSnapshot) = BrinkStorage.transaction(app) {
        val previous = current().snapshot
        val imported = transform(previous)
        if (imported != previous) write(imported, checkpoint = false, mirrorDocument = false)
    }

    /** Paired checkpoints write changed rows and completion only, never a whole-library JSON mirror. */
    internal fun applyPaired(id: String, position: Long, elapsed: Long, completed: Boolean, now: Long) = BrinkStorage.transaction(app) {
        write(BrinkProgressPolicy.paired(current().snapshot, id, position, elapsed, completed, now),
            checkpoint = true, mirrorDocument = false)
    }

    internal fun forEachLinkedResume(positionId: String? = null, action: (ListeningEntry, Boolean) -> Unit) = BrinkStorage.transaction(app) {
        currentMeta()
        val completed = completedIds()
        val replaying = replayingIds()
        BrinkStorage.progressTables(app, write = false) { db ->
            if (positionId != null) {
                BrinkProgressTable.resume(db, positionId)?.let { action(it, positionId in completed && positionId !in replaying) }
            } else BrinkProgressTable.forEachResume(db) {
                // The played badge survives a replay. Other players still need its live resume point.
                action(it, it.episodeId in completed && it.episodeId !in replaying)
            }
        }
    }

    internal fun acceptLinkedResume(id: String, position: Long, playedAt: Long, completed: Boolean? = null) = BrinkStorage.transaction(app) {
        val meta = currentMeta()
        val before = completedIds()
        if (id in before && completed == null) return@transaction
        val previous = BrinkStorage.progressTables(app, write = false) { BrinkProgressTable.resume(it, id) }
        if (playedAt <= (previous?.lastPlayedAt ?: -1)) return@transaction
        cached = null
        BrinkStorage.progressTables(app, write = true, publish = true) { db ->
            val entry = ListeningEntry(id, position, previous?.listenedMs ?: 0, playedAt)
            BrinkProgressTable.record(db, entry, BrinkProgressTable.historyHead(db) == id)
            BrinkProgressTable.setMeta(db, meta.copy(revision = meta.revision + 1))
        }
        BrinkRecentWidgets.refresh(app)
        if (completed != null && completed != (id in before)) {
            check(prefs.commitChanges { putStringSet("completed", if (completed) before + id else before - id) })
        }
        if (completed != null) setReplaying(id, false)
        // A cold resume reads the playback record, not history. Update just the matching position
        // generation. Preserve another selection, its pending tail and any newer explicit seek.
        BrinkStorage.linkedLibrary(app) { db ->
            if (playedAt > (BrinkStorage.editTime(db, BrinkSyncEditTimes.PLAYHEAD) ?: 0L) &&
                BrinkPlaybackStore(app).acceptHandoff(id, if (completed == true) 0L else position)) {
                BrinkStorage.appliedEdit(app, BrinkSyncEditTimes.PLAYHEAD, playedAt)
                BrinkStorage.markHandoff()
            }
        }
    }

    private data class Key(val database: Long, val epoch: Long, val revision: Long)
    private class Loaded(val key: Key, val snapshot: ListeningSnapshot) { val revision get() = key.revision }

    /** Inside a transaction: the authoritative snapshot, migrating a table-less document first. */
    private fun currentMeta(): BrinkProgressTable.Meta {
        if (!tablesAuthoritative()) importDocument()
        return BrinkStorage.progressTables(app, write = false) { BrinkProgressTable.meta(it) }
            ?: importDocument().let { BrinkProgressTable.Meta(it.revision, it.snapshot.totalMs) }
    }

    private fun current(): Loaded {
        val meta = currentMeta()
        val key = Key(BrinkStorage.databaseGeneration, BrinkStorage.restoreEpoch(), meta.revision)
        cached?.takeIf { it.key == key }?.let { return it }
        val snapshot = BrinkStorage.progressTables(app, write = false) { db ->
            ListeningSnapshot(BrinkProgressTable.history(db), completedIds(), meta.totalMs,
                BrinkProgressTable.resumes(db))
        }
        return Loaded(key, snapshot).also { cached = it }
    }

    private fun tablesAuthoritative(): Boolean =
        prefs.contains("tables") && prefs.getLong("tables", -1) == prefs.getLong("revision", -2)

    /** The document is the newer source (first run, older build, raw restore): adopt it wholesale. */
    private fun importDocument(): Loaded {
        val document = JSONObject().put("history", JSONArray(prefs.getString("history", "[]")))
            .put("completed", JSONArray(prefs.getStringSet("completed", emptySet()).orEmpty().toList()))
            .put("total", prefs.getLong("total", 0))
        // Absence identifies the oldest store, where history doubled as resume points.
        if (prefs.contains("resumes")) document.put("resumes", JSONArray(prefs.getString("resumes", null)))
        val snapshot = BrinkProgressPolicy.decode(document)
        val tableRevision = BrinkStorage.progressTables(app, write = false) { BrinkProgressTable.meta(it)?.revision } ?: 0
        return replaceAll(snapshot, maxOf(tableRevision, prefs.getLong("revision", 0)) + 1)
    }

    private fun replaceAll(snapshot: ListeningSnapshot, revision: Long): Loaded {
        BrinkStorage.progressTables(app, write = true) { db ->
            BrinkProgressTable.replace(db, snapshot)
            BrinkProgressTable.setMeta(db, BrinkProgressTable.Meta(revision, snapshot.totalMs))
        }
        writeDocument(snapshot, revision)
        return remember(snapshot, revision)
    }

    private fun write(next: ListeningSnapshot, checkpoint: Boolean, mirrorDocument: Boolean = true) {
        val old = current()
        val revision = old.revision + 1
        BrinkStorage.progressTables(app, write = true) { db ->
            BrinkProgressTable.apply(db, old.snapshot, next)
            BrinkProgressTable.setMeta(db, BrinkProgressTable.Meta(revision, next.totalMs))
        }
        val now = SystemClock.elapsedRealtime()
        val mirror = !checkpoint || next.completed != old.snapshot.completed ||
            next.history.firstOrNull()?.episodeId != old.snapshot.history.firstOrNull()?.episodeId ||
            now - lastMirrorAt >= MIRROR_INTERVAL_MS
        if (mirrorDocument && mirror) writeDocument(next, revision)
        else if (next.completed != old.snapshot.completed) {
            check(prefs.commitChanges { putStringSet("completed", next.completed) }) { "Listening completion could not be saved" }
        }
        if (old.snapshot.history.take(9).map { it.episodeId } != next.history.take(9).map { it.episodeId }) {
            BrinkRecentWidgets.refresh(app)
        }
        remember(next, revision)
    }

    /** Old-layout mirror plus `completed`; `tables` records that rows and document agree here. */
    private fun writeDocument(snapshot: ListeningSnapshot, revision: Long) {
        val document = BrinkProgressPolicy.encode(snapshot.copy(history = snapshot.history.take(BrinkProgressPolicy.HISTORY_LIMIT)))
        check(prefs.commitChanges { putString("history", document.getJSONArray("history").toString())
            .putString("resumes", document.getJSONArray("resumes").toString())
            .putStringSet("completed", snapshot.completed).putLong("total", snapshot.totalMs)
            .putLong("revision", revision).putLong("tables", revision) }) { "Listening progress could not be saved" }
        lastMirrorAt = SystemClock.elapsedRealtime()
    }

    /** The rows now hold exactly [snapshot]; a rollback changes the meta revision, so this cannot go stale. */
    private fun remember(snapshot: ListeningSnapshot, revision: Long): Loaded =
        Loaded(Key(BrinkStorage.databaseGeneration, BrinkStorage.restoreEpoch(), revision),
            snapshot.copy(history = snapshot.history.take(BrinkProgressPolicy.HISTORY_LIMIT))).also { cached = it }

    internal companion object {
        private const val REPLAYING = "replaying"
        private const val REPLAYING_LIMIT = 50
        // Each mirror rebuilds and re-encodes every history and resume row under the storage lock, and
        // it only serves a downgrade to an older build. Every five minutes of continuous play is enough.
        const val MIRROR_INTERVAL_MS = 5 * 60_000L
        /** Process-wide: every BrinkProgress instance reads the same rows. */
        @Volatile private var cached: Loaded? = null
        @Volatile private var lastMirrorAt = Long.MIN_VALUE / 2
        internal fun clearMemory() { cached = null; lastMirrorAt = Long.MIN_VALUE / 2 }
    }

}
