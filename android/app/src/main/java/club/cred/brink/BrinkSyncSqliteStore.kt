package club.cred.brink

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Local sandbox only: no library tables, transport or account setup. Use from a storage worker. */
internal class BrinkSyncSqliteStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, "brink-replica.db", null, 1), BrinkSyncPersistence {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE replica(scope TEXT NOT NULL, owner TEXT NOT NULL, clock INTEGER NOT NULL,
            commit_id INTEGER NOT NULL, PRIMARY KEY(scope, owner))""")
        db.execSQL("""CREATE TABLE field(scope TEXT NOT NULL, owner TEXT NOT NULL, episode TEXT NOT NULL,
            kind TEXT NOT NULL, data INTEGER, counter INTEGER NOT NULL, actor TEXT NOT NULL, pending INTEGER NOT NULL,
            PRIMARY KEY(scope,owner,episode,kind))""")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        error("No verified Brink replica migration from ${oldVersion} to ${newVersion}")
    }

    override fun load(scope: String, replicaId: String): BrinkSyncSnapshot {
        val db = readableDatabase
        val args = arrayOf(scope, replicaId)
        db.beginTransactionNonExclusive()
        try {
            val (clock, commit) = identity(db, args)
            val values = linkedMapOf<Pair<String, BrinkSyncUpdate.Field>, BrinkSyncUpdate>()
            val pending = linkedMapOf<Pair<String, BrinkSyncUpdate.Field>, BrinkSyncUpdate>()
            db.rawQuery("SELECT episode,kind,data,counter,actor,pending FROM field WHERE scope=? AND owner=? LIMIT ?",
                args + (BrinkLocalSyncReplica.MAX_FIELDS + 1).toString()).use {
                while (it.moveToNext()) {
                    check(values.size < BrinkLocalSyncReplica.MAX_FIELDS)
                    val update = BrinkSyncUpdate(it.getString(0), BrinkSyncUpdate.Field.valueOf(it.getString(1)),
                        if (it.isNull(2)) null else it.getLong(2), it.getLong(3), it.getString(4))
                    check(update.counter <= clock)
                    values[update.key] = update
                    if (it.getInt(5) != 0) pending[update.key] = update
                }
            }
            db.setTransactionSuccessful()
            return BrinkSyncSnapshot(clock, values, pending, commit)
        } finally { db.endTransaction() }
    }

    override fun save(scope: String, replicaId: String, previous: BrinkSyncSnapshot, snapshot: BrinkSyncSnapshot) {
        require(snapshot.values.size <= BrinkLocalSyncReplica.MAX_FIELDS && snapshot.commit == Math.addExact(previous.commit, 1))
        require(snapshot.clock >= previous.clock && snapshot.pending.all { (key, update) -> snapshot.values[key] == update })
        val db = writableDatabase
        val args = arrayOf(scope, replicaId)
        db.beginTransactionNonExclusive()
        try {
            val (clock, revision) = identity(db, args)
            check(clock == previous.clock && revision == previous.commit) { "Sync replica changed; reopen it before writing" }
            val keys = previous.values.keys + snapshot.values.keys
            for (key in keys) {
                val update = snapshot.values[key]
                val wasPending = key in previous.pending
                val pending = key in snapshot.pending
                if (update == previous.values[key] && wasPending == pending) continue
                if (update == null) {
                    db.delete("field", "scope=? AND owner=? AND episode=? AND kind=?", args + arrayOf(key.first, key.second.name))
                } else {
                    val row = ContentValues().apply {
                        put("scope", scope); put("owner", replicaId); put("episode", update.episodeId); put("kind", update.field.name)
                        if (update.value == null) putNull("data") else put("data", update.value)
                        put("counter", update.counter); put("actor", update.replicaId); put("pending", if (pending) 1 else 0)
                    }
                    db.insertWithOnConflict("field", null, row, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
                }
            }
            val record = ContentValues().apply {
                put("scope", scope); put("owner", replicaId); put("clock", snapshot.clock); put("commit_id", snapshot.commit)
            }
            db.insertWithOnConflict("replica", null, record, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    private fun identity(db: SQLiteDatabase, args: Array<String>): Pair<Long, Long> =
        db.rawQuery("SELECT clock,commit_id FROM replica WHERE scope=? AND owner=?", args).use {
            if (it.moveToFirst()) it.getLong(0) to it.getLong(1) else 0L to 0L
        }
}
