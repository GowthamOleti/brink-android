package club.cred.brink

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

    /** Latest committed or in-flight revision; cheap enough for the UI's change polling. */
    fun revision(): Long = lastRevision.takeIf { it >= 0 } ?: BrinkStorage.transaction(app) { current().revision }

    fun snapshot(): ListeningSnapshot = BrinkStorage.transaction(app) { current().snapshot }

    fun position(id: String): Long = BrinkProgressPolicy.position(snapshot(), id)

    /** [checkpoint] marks the playback service's periodic position save: rows only, no document rewrite. */
    fun record(id: String, position: Long, elapsed: Long, completed: Boolean = false, checkpoint: Boolean = false) {
        if (id.isBlank()) return
        BrinkStorage.transaction(app) {
            write(BrinkProgressPolicy.record(current().snapshot, id, position, elapsed, completed, System.currentTimeMillis()), checkpoint)
        }
    }

    fun markCompleted(id: String, completed: Boolean) {
        if (id.isBlank()) return
        update { if (completed) it.copy(completed = it.completed + id)
            else BrinkProgressPolicy.replay(it, id, System.currentTimeMillis()) }
    }

    fun markManyCompleted(ids: Collection<String>, completed: Boolean) {
        val selected = ids.asSequence().filter { it.isNotBlank() }.distinct().take(100).toSet()
        if (selected.isEmpty()) return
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

    /** A new play of a finished item starts from zero and becomes eligible for future resume. */
    fun replay(id: String) {
        if (id.isBlank()) return
        update { BrinkProgressPolicy.replay(it, id, System.currentTimeMillis()) }
    }

    /** Clearing the recent-history display must not erase independent saved positions. */
    fun clearHistory() { update { it.copy(history = emptyList(), totalMs = 0) } }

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

    /** Paired checkpoints write changed rows and completion only, never a whole-library JSON mirror. */
    internal fun applyPaired(id: String, position: Long, elapsed: Long, completed: Boolean, now: Long) = BrinkStorage.transaction(app) {
        write(BrinkProgressPolicy.paired(current().snapshot, id, position, elapsed, completed, now),
            checkpoint = true, mirrorDocument = false)
    }

    private data class Key(val database: Long, val epoch: Long, val revision: Long)
    private class Loaded(val key: Key, val snapshot: ListeningSnapshot) { val revision get() = key.revision }

    /** Inside a transaction: the authoritative snapshot, migrating a table-less document first. */
    private fun current(): Loaded {
        if (!tablesAuthoritative()) importDocument()
        val meta = BrinkStorage.progressTables(app, write = false) { BrinkProgressTable.meta(it) } ?: return importDocument()
        val key = Key(BrinkStorage.databaseGeneration, BrinkStorage.restoreEpoch(), meta.revision)
        cached?.takeIf { it.key == key }?.let { return it }
        val snapshot = BrinkStorage.progressTables(app, write = false) { db ->
            ListeningSnapshot(BrinkProgressTable.history(db), prefs.getStringSet("completed", emptySet()).orEmpty().toSet(), meta.totalMs,
                BrinkProgressTable.resumes(db))
        }
        return Loaded(key, snapshot).also { cached = it; lastRevision = key.revision }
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
            check(prefs.edit().putStringSet("completed", next.completed).commit()) { "Listening completion could not be saved" }
        }
        remember(next, revision)
    }

    /** Old-layout mirror plus `completed`; `tables` records that rows and document agree here. */
    private fun writeDocument(snapshot: ListeningSnapshot, revision: Long) {
        val document = BrinkProgressPolicy.encode(snapshot.copy(history = snapshot.history.take(BrinkProgressPolicy.HISTORY_LIMIT)))
        check(prefs.edit().putString("history", document.getJSONArray("history").toString())
            .putString("resumes", document.getJSONArray("resumes").toString())
            .putStringSet("completed", snapshot.completed).putLong("total", snapshot.totalMs)
            .putLong("revision", revision).putLong("tables", revision).commit()) { "Listening progress could not be saved" }
        lastMirrorAt = SystemClock.elapsedRealtime()
    }

    /** The rows now hold exactly [snapshot]; a rollback changes the meta revision, so this cannot go stale. */
    private fun remember(snapshot: ListeningSnapshot, revision: Long): Loaded =
        Loaded(Key(BrinkStorage.databaseGeneration, BrinkStorage.restoreEpoch(), revision),
            snapshot.copy(history = snapshot.history.take(BrinkProgressPolicy.HISTORY_LIMIT))).also { cached = it; lastRevision = revision }

    internal companion object {
        const val MIRROR_INTERVAL_MS = 60_000L
        /** Process-wide: every BrinkProgress instance reads the same rows. */
        @Volatile private var cached: Loaded? = null
        @Volatile private var lastRevision = -1L
        @Volatile private var lastMirrorAt = Long.MIN_VALUE / 2
        internal fun clearMemory() { cached = null; lastRevision = -1; lastMirrorAt = Long.MIN_VALUE / 2 }
    }
}
