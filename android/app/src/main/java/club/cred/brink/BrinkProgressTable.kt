package club.cred.brink

import android.database.sqlite.SQLiteDatabase

/**
 * Listening history and saved positions as SQLite rows. A playback checkpoint touches one resume
 * row and, at most, moves one history row to the front, instead of re-serializing every entry
 * ever played. Completed IDs, total time and the revision stay in the `brink-progress` document,
 * which existing readers and change listeners use.
 *
 * Callers must already hold a [BrinkStorage.transaction]; these helpers never open their own.
 */
internal object BrinkProgressTable {
    const val RESUMES = "progress_resumes"
    const val HISTORY = "progress_history"
    /** `revision` and `total` for the table era; checkpoints update these instead of the document. */
    const val META = "progress_meta"
    private val tables = listOf(RESUMES, HISTORY, META)

    data class Meta(val revision: Long, val totalMs: Long)

    /** Created on every open, so older databases gain the tables without a schema version bump. */
    fun create(db: SQLiteDatabase) {
        for (prefix in listOf("", "recovery_", "recovery_swap_")) {
            db.execSQL("CREATE TABLE IF NOT EXISTS $prefix$RESUMES (id TEXT PRIMARY KEY NOT NULL, position INTEGER NOT NULL, listened INTEGER NOT NULL, at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS $prefix$HISTORY (seq INTEGER PRIMARY KEY NOT NULL, id TEXT NOT NULL UNIQUE, position INTEGER NOT NULL, listened INTEGER NOT NULL, at INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS $prefix$META (key TEXT PRIMARY KEY NOT NULL, value INTEGER NOT NULL)")
        }
    }

    fun meta(db: SQLiteDatabase): Meta? {
        var revision: Long? = null; var total = 0L
        db.rawQuery("SELECT key, value FROM $META", null).use { rows ->
            while (rows.moveToNext()) when (rows.getString(0)) { "revision" -> revision = rows.getLong(1); "total" -> total = rows.getLong(1) }
        }
        return revision?.let { Meta(it, total) }
    }

    fun setMeta(db: SQLiteDatabase, meta: Meta) {
        db.execSQL("INSERT OR REPLACE INTO $META(key, value) VALUES ('revision', ?), ('total', ?)", arrayOf<Any>(meta.revision, meta.totalMs))
    }

    fun history(db: SQLiteDatabase, limit: Int = BrinkProgressPolicy.HISTORY_LIMIT): List<ListeningEntry> =
        db.rawQuery("SELECT id, position, listened, at FROM $HISTORY ORDER BY seq DESC LIMIT ?", arrayOf(limit.toString())).use { rows ->
            buildList { while (rows.moveToNext()) add(ListeningEntry(rows.getString(0), rows.getLong(1), rows.getLong(2), rows.getLong(3))) }
        }

    fun resumes(db: SQLiteDatabase): Map<String, ListeningEntry> =
        db.rawQuery("SELECT id, position, listened, at FROM $RESUMES", null).use { rows ->
            LinkedHashMap<String, ListeningEntry>(rows.count).apply {
                while (rows.moveToNext()) ListeningEntry(rows.getString(0), rows.getLong(1), rows.getLong(2), rows.getLong(3)).let { put(it.episodeId, it) }
            }
        }

    fun forEachResume(db: SQLiteDatabase, action: (ListeningEntry) -> Unit) {
        db.rawQuery("SELECT id, position, listened, at FROM $RESUMES", null).use { rows ->
            while (rows.moveToNext()) action(ListeningEntry(rows.getString(0), rows.getLong(1), rows.getLong(2), rows.getLong(3)))
        }
    }

    fun resume(db: SQLiteDatabase, id: String): ListeningEntry? =
        db.rawQuery("SELECT position, listened, at FROM $RESUMES WHERE id = ?", arrayOf(id)).use { row ->
            if (row.moveToFirst()) ListeningEntry(id, row.getLong(0), row.getLong(1), row.getLong(2)) else null
        }

    fun historyHead(db: SQLiteDatabase): String? =
        db.rawQuery("SELECT id FROM $HISTORY ORDER BY seq DESC LIMIT 1", null).use {
            if (it.moveToFirst()) it.getString(0) else null
        }

    fun record(db: SQLiteDatabase, entry: ListeningEntry, alreadyFirst: Boolean) {
        upsertResume(db, entry)
        val id = entry.episodeId
        if (alreadyFirst) {
            db.execSQL("UPDATE $HISTORY SET position = ?, listened = ?, at = ? WHERE id = ?",
                arrayOf<Any>(entry.positionMs, entry.listenedMs, entry.lastPlayedAt, id))
        } else {
            db.delete(HISTORY, "id = ?", arrayOf(id))
            insertHistory(db, nextSeq(db), entry)
            db.execSQL("DELETE FROM $HISTORY WHERE seq <= (SELECT seq FROM $HISTORY ORDER BY seq DESC LIMIT 1 OFFSET ?)",
                arrayOf<Any>(BrinkProgressPolicy.HISTORY_LIMIT))
        }
    }

    fun removeHistory(db: SQLiteDatabase, id: String): Boolean =
        db.delete(HISTORY, "id = ?", arrayOf(id)) != 0

    /** Replace both tables with [snapshot]; for restores, legacy migration and unusual edits. */
    fun replace(db: SQLiteDatabase, snapshot: ListeningSnapshot) {
        db.delete(RESUMES, null, null)
        snapshot.resumes.values.forEach { upsertResume(db, it) }
        rewriteHistory(db, snapshot.history.take(BrinkProgressPolicy.HISTORY_LIMIT))
    }

    /** Write only what differs between [old] (the current rows) and [next]. */
    fun apply(db: SQLiteDatabase, old: ListeningSnapshot, next: ListeningSnapshot) {
        for ((id, entry) in next.resumes) {
            val previous = old.resumes[id]
            if (previous !== entry && previous != entry) upsertResume(db, entry)
        }
        for (id in old.resumes.keys) if (id !in next.resumes) db.delete(RESUMES, "id = ?", arrayOf(id))
        val history = next.history.take(BrinkProgressPolicy.HISTORY_LIMIT)
        if (history == old.history) return
        val front = history.firstOrNull()
        // A play moves one entry to the front and may push the oldest out. Anything else rewrites
        // the bounded history (at most HISTORY_LIMIT rows).
        if (front != null && history.subList(1, history.size) ==
            old.history.asSequence().filter { it.episodeId != front.episodeId }.take(history.size - 1).toList()) {
            db.delete(HISTORY, "id = ?", arrayOf(front.episodeId))
            insertHistory(db, nextSeq(db), front)
            val kept = history.mapTo(HashSet(history.size)) { it.episodeId }
            for (entry in old.history) if (entry.episodeId !in kept) db.delete(HISTORY, "id = ?", arrayOf(entry.episodeId))
        } else rewriteHistory(db, history)
    }

    /** Recovery points hold a copy of both tables beside `recovery_records`. */
    fun saveRecovery(db: SQLiteDatabase) {
        for (table in tables) {
            db.delete("recovery_$table", null, null)
            db.execSQL("INSERT INTO recovery_$table SELECT * FROM $table")
        }
    }

    /** Swap live and recovery copies. A legacy (pre-table) recovery point restores empty tables;
     * its document still carries the old JSON layout, which [BrinkProgress] migrates on first read. */
    fun swapRecovery(db: SQLiteDatabase, modern: Boolean) {
        for (table in tables) {
            db.delete("recovery_swap_$table", null, null)
            if (modern) db.execSQL("INSERT INTO recovery_swap_$table SELECT * FROM recovery_$table")
            db.delete("recovery_$table", null, null)
            db.execSQL("INSERT INTO recovery_$table SELECT * FROM $table")
            db.delete(table, null, null)
            db.execSQL("INSERT INTO $table SELECT * FROM recovery_swap_$table")
            db.delete("recovery_swap_$table", null, null)
        }
    }

    private fun rewriteHistory(db: SQLiteDatabase, history: List<ListeningEntry>) {
        db.delete(HISTORY, null, null)
        history.forEachIndexed { index, entry -> insertHistory(db, (history.size - index).toLong(), entry) }
    }

    private fun nextSeq(db: SQLiteDatabase): Long =
        db.rawQuery("SELECT COALESCE(MAX(seq), 0) + 1 FROM $HISTORY", null).use { it.moveToFirst(); it.getLong(0) }

    private fun upsertResume(db: SQLiteDatabase, entry: ListeningEntry) {
        db.execSQL("INSERT OR REPLACE INTO $RESUMES(id, position, listened, at) VALUES (?, ?, ?, ?)",
            arrayOf<Any>(entry.episodeId, entry.positionMs, entry.listenedMs, entry.lastPlayedAt))
    }

    private fun insertHistory(db: SQLiteDatabase, seq: Long, entry: ListeningEntry) {
        db.execSQL("INSERT INTO $HISTORY(seq, id, position, listened, at) VALUES (?, ?, ?, ?, ?)",
            arrayOf<Any>(seq, entry.episodeId, entry.positionMs, entry.listenedMs, entry.lastPlayedAt))
    }
}
