package club.cred.brink

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Reader
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ConcurrentHashMap

/** One database/transaction boundary for the library, catalog, progress and playback snapshot.
 * Legacy preferences/files are retained so migration never destroys its input. */
internal data class PlaybackStorageRevision(val library: Long = 0, val playback: Long = 0, val progress: Long = 0)

internal object BrinkStorage {
    private val lock = Any()
    private var helper: SQLiteOpenHelper? = null
    private val preferences = ConcurrentHashMap<String, StoredPreferences>()
    private val changes = linkedMapOf<String, MutableSet<String>>()
    private val writtenRecords = linkedSetOf<String>()
    private val originalPreferenceDocuments = mutableMapOf<String, String?>()
    /** Decoded preference documents for the current outer transaction only. Getters inside a
     * transaction otherwise re-read and re-parse the whole record on every call. */
    private val transactionDocuments = mutableMapOf<String, Map<String, Any>>()
    private var transactionActive = false
    private val reservedRecords = setOf("catalog", "catalog-last-good", "catalog-damaged", "pre-restore", "playback", "download-owner", "catalog-format")
    private fun reservedRecord(name: String): Boolean = name in reservedRecords || name.startsWith("catalog-v3/") || name.startsWith("collections-v1/") || name.startsWith("archive-v1/")
    private fun catalogRecord(name: String): Boolean = name == "catalog" || name.startsWith("catalog-v3/")
    @Volatile private var revision = PlaybackStorageRevision()
    fun playbackRevision(): PlaybackStorageRevision = revision
    private data class RestoreGate(val epoch: Long = 0, val active: Boolean = false)
    private val restoreGateLock = Any()
    @Volatile private var restoreGate = RestoreGate()
    fun restoreEpoch(): Long = restoreGate.epoch
    var restoring: Boolean
        get() = restoreGate.active
        set(value) { synchronized(restoreGateLock) {
            val previous = restoreGate
            restoreGate = RestoreGate(previous.epoch + if (value && !previous.active) 1 else 0, value)
        } }

    private fun database(context: Context): SQLiteDatabase {
        if (helper == null) {
            val app = context.applicationContext
            helper = object : SQLiteOpenHelper(app, "brink-library.db", null, 1) {
                override fun onCreate(db: SQLiteDatabase) {
                    db.execSQL("CREATE TABLE records (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
                    for (name in listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads")) {
                        val values = app.getSharedPreferences(name, Context.MODE_PRIVATE).all
                        val document = JSONObject()
                        values.forEach { (key, value) ->
                            if (key != "restoring" && value != null) document.put(key, encode(value))
                        }
                        put(db, name, document.toString())
                    }
                    // Legacy catalog files are retained and streamed by BrinkCatalogStore on
                    // first access. Never allocate their whole text during database creation.
                }
                override fun onOpen(db: SQLiteDatabase) {
                    super.onOpen(db)
                    db.execSQL("CREATE TABLE IF NOT EXISTS recovery_records (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS recovery_swap (name TEXT PRIMARY KEY NOT NULL, value TEXT NOT NULL)")
                    BrinkProgressTable.create(db)
                }
                override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    error("Unsupported Brink library migration: $oldVersion to $newVersion")
                }
            }.apply { setWriteAheadLoggingEnabled(true) }
            databaseGeneration++
        }
        return checkNotNull(helper).writableDatabase
    }
    private fun put(db: SQLiteDatabase, name: String, value: String) {
        // A previously unopened preference family may be acquired after its first write in an
        // outer transaction. Keep its committed preimage so lock-free readers cannot see pending
        // values even if that new preference object is shared before commit.
        if (transactionActive && !reservedRecord(name) && !preferences.containsKey(name) && !originalPreferenceDocuments.containsKey(name)) {
            originalPreferenceDocuments[name] = readRecord(db, name)
        }
        transactionDocuments.remove(name)
        val values = ContentValues().apply { put("name", name); put("value", value) }
        check(db.insertWithOnConflict("records", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "Library could not be saved" }
        writtenRecords.add(name)
    }
    fun initialize(context: Context) = synchronized(lock) { database(context); Unit }
    /** Changes whenever the database is reopened (tests, restores that replace the file). */
    @Volatile var databaseGeneration = 0L
        private set
    /** Progress table access for [BrinkProgress]; always inside a transaction. Table writes mark the
     * progress record written so storage revisions and the playback service see the change. */
    internal fun <T> progressTables(context: Context, write: Boolean, action: (SQLiteDatabase) -> T): T = transaction(context) {
        action(database(context)).also { if (write) writtenRecords.add("brink-progress") }
    }
    /** Device-local paired-watch acknowledgements; indexed rows, excluded from portable backups. */
    internal fun <T> wearPeerRows(context: Context, write: Boolean, action: (SQLiteDatabase) -> T): T = transaction(context) {
        action(database(context)).also { if (write) writtenRecords.add("wear-peer-ledger") }
    }
    fun read(context: Context, name: String): String? = synchronized(lock) { readRecord(database(context), name) }
    private fun readRecord(db: SQLiteDatabase, name: String): String? {
        val length = db.rawQuery("SELECT length(value) FROM records WHERE name = ?", arrayOf(name)).use {
            if (!it.moveToFirst()) return null
            it.getInt(0)
        }
        // Catalogs/resume banks may exceed Android's CursorWindow size. Read text in bounded
        // SQLite character chunks (not UTF-16 offsets), preserving supplementary Unicode.
        val result = StringBuilder()
        var offset = 1
        while (offset <= length) {
            db.rawQuery("SELECT substr(value, ?, ?) FROM records WHERE name = ?",
                arrayOf(offset.toString(), "100000", name)).use {
                check(it.moveToFirst()) { "Library record disappeared during read" }
                result.append(it.getString(0))
            }
            offset += 100_000
        }
        return result.toString()
    }
    fun hasRecord(context: Context, name: String): Boolean = synchronized(lock) {
        database(context).rawQuery("SELECT 1 FROM records WHERE name = ?", arrayOf(name)).use { it.moveToFirst() }
    }
    fun hasCatalogRecords(context: Context): Boolean = synchronized(lock) {
        database(context).rawQuery("SELECT 1 FROM records WHERE name LIKE 'catalog-v3/%' LIMIT 1", null).use { it.moveToFirst() }
    }
    /** UTF-16 Reader backed by bounded SQLite Unicode-character slices. Callers that need a
     * consistent snapshot consume it inside transaction; no full record String is constructed. */
    fun recordReader(context: Context, name: String): Reader? = synchronized(lock) {
        if (!hasRecord(context, name)) return@synchronized null
        object : Reader() {
            private var offset = 1
            private var chunk = ""
            private var position = 0
            private var ended = false
            private var closed = false
            override fun read(target: CharArray, start: Int, length: Int): Int = synchronized(lock) {
                check(!closed) { "Reader is closed" }
                if (start < 0 || length < 0 || start + length > target.size) throw IndexOutOfBoundsException()
                if (length == 0) return@synchronized 0
                if (position == chunk.length && !ended) {
                    chunk = database(context).rawQuery("SELECT substr(value, ?, 100000) FROM records WHERE name = ?",
                        arrayOf(offset.toString(), name)).use { rows ->
                        check(rows.moveToFirst()) { "Library record disappeared during streaming read" }
                        rows.getString(0)
                    }
                    position = 0
                    if (chunk.isEmpty()) ended = true
                    else offset += chunk.codePointCount(0, chunk.length)
                }
                if (ended) return@synchronized -1
                val count = minOf(length, chunk.length - position)
                chunk.toCharArray(target, start, position, position + count)
                position += count
                count
            }
            override fun close() { synchronized(lock) { closed = true; chunk = "" } }
        }
    }
    /** Catalog rows stay small and unchanged values generate no record rewrite. */
    fun writeCatalogRecord(context: Context, name: String, value: String): Boolean = transaction(context) {
        require(name.startsWith("catalog-v3/"))
        val db = database(context)
        val inserted = db.compileStatement("INSERT OR IGNORE INTO records(name, value) VALUES (?, ?)").use {
            it.bindString(1, name); it.bindString(2, value); it.executeInsert() != -1L
        }
        val changed = inserted || db.compileStatement("UPDATE records SET value = ? WHERE name = ? AND value != ?").use {
            it.bindString(1, value); it.bindString(2, name); it.bindString(3, value); it.executeUpdateDelete() > 0
        }
        if (changed) writtenRecords.add(name)
        changed
    }
    /** ID-only native reachability cache; bodies never enter Java to reclaim obsolete rows. */
    fun beginCatalogReachability(context: Context) = transaction(context) {
        val db = database(context)
        db.execSQL("CREATE TABLE IF NOT EXISTS catalog_members (slot TEXT NOT NULL, name TEXT NOT NULL, PRIMARY KEY(slot, name))")
        db.execSQL("CREATE TABLE IF NOT EXISTS catalog_member_versions (slot TEXT PRIMARY KEY NOT NULL, version TEXT NOT NULL)")
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS catalog_live_names (name TEXT PRIMARY KEY NOT NULL)")
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS catalog_live_slots (slot TEXT PRIMARY KEY NOT NULL)")
        db.delete("catalog_live_names", null, null); db.delete("catalog_live_slots", null, null)
    }
    fun markCatalogLive(context: Context, name: String) {
        database(context).execSQL("INSERT OR IGNORE INTO catalog_live_names(name) VALUES (?)", arrayOf(name))
    }
    fun clearCatalogMembership(context: Context, slot: String) {
        val db = database(context)
        db.delete("catalog_members", "slot = ?", arrayOf(slot)); db.delete("catalog_member_versions", "slot = ?", arrayOf(slot))
    }
    fun markCatalogMember(context: Context, slot: String, name: String) {
        database(context).execSQL("INSERT OR IGNORE INTO catalog_members(slot, name) VALUES (?, ?)", arrayOf(slot, name))
    }
    fun reuseCatalogMembership(context: Context, slot: String, version: String): Boolean {
        val db = database(context)
        val valid = db.rawQuery("SELECT 1 FROM catalog_member_versions WHERE slot = ? AND version = ?", arrayOf(slot, version)).use { it.moveToFirst() }
        if (valid) {
            db.execSQL("INSERT OR IGNORE INTO catalog_live_names(name) SELECT name FROM catalog_members WHERE slot = ?", arrayOf(slot))
            db.execSQL("INSERT OR IGNORE INTO catalog_live_slots(slot) VALUES (?)", arrayOf(slot))
        }
        return valid
    }
    fun sealCatalogMembership(context: Context, slot: String, version: String) {
        database(context).execSQL("INSERT OR REPLACE INTO catalog_member_versions(slot, version) VALUES (?, ?)", arrayOf(slot, version))
        check(reuseCatalogMembership(context, slot, version))
    }
    fun collectCatalogGarbage(context: Context) {
        val db = database(context)
        if (db.delete("records", "name LIKE 'catalog-v3/%' AND name NOT IN (SELECT name FROM catalog_live_names)", null) > 0) writtenRecords.add("catalog-v3/collected")
        db.delete("catalog_members", "slot NOT IN (SELECT slot FROM catalog_live_slots)", null)
        db.delete("catalog_member_versions", "slot NOT IN (SELECT slot FROM catalog_live_slots)", null)
        db.delete("catalog_live_names", null, null); db.delete("catalog_live_slots", null, null)
    }
    internal fun catalogRecordCount(context: Context): Long = synchronized(lock) {
        database(context).rawQuery("SELECT count(*) FROM records WHERE name LIKE 'catalog-v3/%'", null).use { it.moveToFirst(); it.getLong(0) }
    }
    fun removeCatalogRecords(context: Context) = transaction(context) {
        if (database(context).delete("records", "name LIKE ?", arrayOf("catalog-v3/%")) > 0) writtenRecords.add("catalog-v3/deleted")
    }
    /** Collections use independent rows; restrict deletion to their disposable metadata namespace. */
    internal fun removeArchiveRecords(context: Context) = transaction(context) {
        if (database(context).delete("records", "name LIKE ?", arrayOf("archive-v1/%")) > 0) writtenRecords.add("archive-v1/deleted")
    }
    internal fun removeCollectionRecord(context: Context, name: String) = transaction(context) {
        require(name.startsWith("collections-v1/") || name.startsWith("archive-v1/")) { "Only a collection record may be removed here" }
        if (database(context).delete("records", "name = ?", arrayOf(name)) > 0) writtenRecords.add(name)
    }
    fun write(context: Context, name: String, value: String) = transaction(context) { put(database(context), name, value) }
    fun <T> transaction(context: Context, action: () -> T): T = synchronized(lock) {
        val db = database(context)
        if (db.inTransaction()) return@synchronized action()
        writtenRecords.clear()
        originalPreferenceDocuments.clear()
        transactionDocuments.clear()
        db.beginTransaction()
        transactionActive = true
        var successful = false
        try {
            val result = action()
            db.setTransactionSuccessful()
            successful = true
            result
        } finally {
            try {
                db.endTransaction()
                // Publish only committed preference documents. Unrelated catalog writes must not
                // make UI getters wait for the database or repeatedly decode JSON.
                // A preference family may have been first acquired inside this transaction.
                // On rollback its constructor must not leave an uncommitted read snapshot behind.
                // A committed family's final decoded document is already known; reuse it instead
                // of reading and parsing the record again. Rollbacks always re-read.
                writtenRecords.forEach { preferences[it]?.refreshCommitted(if (successful) transactionDocuments[it] else null) }
                if (successful) revision = revision.copy(
                    library = revision.library + if (writtenRecords.any(::catalogRecord)) 1 else 0,
                    playback = revision.playback + if ("playback" in writtenRecords) 1 else 0,
                    progress = revision.progress + if ("brink-progress" in writtenRecords) 1 else 0,
                )
                val notifications = if (successful) changes.mapValues { it.value.toList() } else emptyMap()
                changes.clear()
                notifications.forEach { (name, keys) -> preferences[name]?.notifyChanges(keys) }
            } finally { changes.clear(); writtenRecords.clear(); originalPreferenceDocuments.clear(); transactionDocuments.clear(); transactionActive = false }
        }
    }
    fun <T> restore(context: Context, action: () -> T): T {
        val previous = restoring
        restoring = true
        return try { transaction(context, action) } finally { restoring = previous }
    }
    fun preferences(context: Context, name: String): SharedPreferences {
        require(!reservedRecord(name)) { "This library record is not a preference family" }
        preferences[name]?.let { return it }
        return synchronized(lock) { preferences.getOrPut(name) { StoredPreferences(context.applicationContext, name) } }
    }
    /** SQL snapshots preserve large legacy rows and incremental rows without materializing JSON. */
    fun saveRecoveryPoint(context: Context) = transaction(context) {
        val db = database(context)
        db.delete("recovery_records", null, null)
        db.execSQL("INSERT INTO recovery_records(name, value) SELECT name, value FROM records WHERE name != 'pre-restore'")
        BrinkProgressTable.saveRecovery(db)
        put(db, "pre-restore", "{\"version\":2,\"storage\":\"recovery_records\"}")
    }
    fun hasRecoveryPoint(context: Context): Boolean = hasRecord(context, "pre-restore")
    private fun preserveUnopenedPreferencePreimages(context: Context) {
        database(context).query("records", arrayOf("name"), null, null, null, null, null).use { rows ->
            while (rows.moveToNext()) {
                val name = rows.getString(0)
                if (!reservedRecord(name) && !preferences.containsKey(name) && !originalPreferenceDocuments.containsKey(name)) {
                    originalPreferenceDocuments[name] = read(context, name)
                }
            }
        }
    }
    fun recoverPreviousLibrary(context: Context, validate: () -> Unit = {}) = restore(context) {
        check(hasRecoveryPoint(context)) { "There is no previous library to recover" }
        val db = database(context)
        val length = db.rawQuery("SELECT length(value) FROM records WHERE name = 'pre-restore'", null).use { it.moveToFirst(); it.getLong(0) }
        val modern = length < 2048 && runCatching { JSONObject(read(context, "pre-restore")!!).optString("storage") == "recovery_records" }.getOrDefault(false)
        db.delete("recovery_swap", null, null)
        if (modern) db.execSQL("INSERT INTO recovery_swap(name, value) SELECT name, value FROM recovery_records")
        else {
            // Version-one snapshots are flat JSON objects whose values are escaped record
            // Strings. Decode each string into bounded SQL append chunks, including a 40MB
            // legacy catalog, without allocating that value as a Java String.
            recordReader(context, "pre-restore")!!.use { source ->
                LegacyRecoveryStrings(source).copy { name, chunks ->
                    require(name != "pre-restore") { "Recursive recovery snapshot" }
                    db.execSQL("INSERT INTO recovery_swap(name, value) VALUES (?, '')", arrayOf(name))
                    chunks { chunk -> db.execSQL("UPDATE recovery_swap SET value = value || ? WHERE name = ?", arrayOf(chunk, name)) }
                }
            }
        }
        val previousKeys = preferences.keys.associateWith { name ->
            read(context, name)?.let { JSONObject(it).keys().asSequence().toSet() }.orEmpty()
        }
        preserveUnopenedPreferencePreimages(context)
        db.delete("recovery_records", null, null)
        db.execSQL("INSERT INTO recovery_records(name, value) SELECT name, value FROM records WHERE name != 'pre-restore'")
        db.delete("records", "name != ?", arrayOf("pre-restore"))
        db.execSQL("INSERT INTO records(name, value) SELECT name, value FROM recovery_swap")
        db.delete("recovery_swap", null, null)
        BrinkProgressTable.swapRecovery(db, modern)
        transactionDocuments.clear()
        writtenRecords.addAll(preferences.keys)
        writtenRecords.addAll(listOf("catalog", "playback", "brink-progress"))
        put(db, "pre-restore", "{\"version\":2,\"storage\":\"recovery_records\"}")
        validate()
        preferences.keys.forEach { name ->
            val keys = read(context, name)?.let { JSONObject(it).keys().asSequence().toSet() }.orEmpty()
            changes.getOrPut(name) { linkedSetOf() }.addAll(keys + previousKeys[name].orEmpty())
        }
    }
    internal fun closeForTests() = synchronized(lock) {
        helper?.close(); helper = null; preferences.clear(); changes.clear(); writtenRecords.clear(); originalPreferenceDocuments.clear(); transactionDocuments.clear(); transactionActive = false; restoreGate = RestoreGate(); revision = PlaybackStorageRevision(); BrinkCatalogStore.clearMemory(); BrinkProgress.clearMemory()
    }
    private fun encode(value: Any): JSONObject = when (value) {
        is String -> JSONObject().put("type", "string").put("value", value)
        is Boolean -> JSONObject().put("type", "boolean").put("value", value)
        is Int -> JSONObject().put("type", "int").put("value", value)
        is Long -> JSONObject().put("type", "long").put("value", value)
        is Float -> JSONObject().put("type", "float").put("value", value)
        is Set<*> -> JSONObject().put("type", "set").put("value", JSONArray(value.toList()))
        else -> error("Unsupported library preference type")
    }
    private fun decode(entry: JSONObject): Any = when (entry.getString("type")) {
        "string" -> entry.getString("value")
        "boolean" -> entry.getBoolean("value")
        "int" -> entry.getInt("value")
        "long" -> entry.getLong("value")
        "float" -> entry.getDouble("value").toFloat()
        "set" -> entry.getJSONArray("value").let { rows -> (0 until rows.length()).map { rows.getString(it) }.toSet() }
        else -> error("Unsupported library preference type")
    }
    private class StoredPreferences(private val app: Context, private val name: String) : SharedPreferences {
        private val listeners = CopyOnWriteArraySet<SharedPreferences.OnSharedPreferenceChangeListener>()
        private fun document() = JSONObject(read(app, name) ?: "{}")
        @Volatile private var committed: Result<Map<String, Any>> = runCatching {
            decodeDocument(if (transactionActive && originalPreferenceDocuments.containsKey(name)) originalPreferenceDocuments[name] else read(app, name))
        }
        private fun decodeDocument(raw: String? = read(app, name)): Map<String, Any> {
            val json = JSONObject(raw ?: "{}")
            return json.keys().asSequence().associateWith { decode(json.getJSONObject(it)) }
        }
        fun refreshCommitted(known: Map<String, Any>? = null) { committed = if (known != null) Result.success(known) else runCatching { decodeDocument() } }
        // Transaction owners see their own pending writes. Other threads see the last durable
        // snapshot without acquiring a lock held by a feed refresh or restore.
        private fun values(): Map<String, Any> {
            if (!Thread.holdsLock(lock)) return committed.getOrThrow()
            if (!transactionActive) return decodeDocument()
            transactionDocuments[name]?.let { return it }
            // Not yet written in this transaction: the durable record is exactly the last
            // published snapshot, so no SQLite read or JSON parse is needed.
            // A family whose committed value is a pre-transaction preimage must read the record.
            val durable = name !in writtenRecords && !originalPreferenceDocuments.containsKey(name)
            val value = (if (durable) committed.getOrNull() else null) ?: decodeDocument()
            transactionDocuments[name] = value
            return value
        }
        private fun value(key: String?): Any? = values()[key ?: ""]
        override fun getAll(): MutableMap<String, *> = values().mapValues { (_, value) ->
            if (value is Set<*>) value.toMutableSet() else value
        }.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? = value(key)?.let { it as String } ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = value(key)?.let {
            @Suppress("UNCHECKED_CAST")
            (it as Set<String>).toMutableSet()
        } ?: defValues?.toMutableSet()
        override fun getInt(key: String?, defValue: Int): Int = value(key)?.let { it as Int } ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = value(key)?.let { it as Long } ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = value(key)?.let { it as Float } ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = value(key)?.let { it as Boolean } ?: defValue
        override fun contains(key: String?): Boolean = values().containsKey(key ?: "")
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) { listener?.let(listeners::add) }
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) { listeners.remove(listener) }
        fun notifyChanges(keys: List<String>) {
            val notify = Runnable { keys.forEach { key -> listeners.forEach { it.onSharedPreferenceChanged(this, key) } } }
            Handler(Looper.getMainLooper()).post(notify)
        }
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val updates = linkedMapOf<String, Any?>()
            private var clear = false
            override fun putString(key: String?, value: String?) = apply { updates[requireNotNull(key)] = value }
            override fun putStringSet(key: String?, values: MutableSet<String>?) = apply { updates[requireNotNull(key)] = values?.toSet() }
            override fun putInt(key: String?, value: Int) = apply { updates[requireNotNull(key)] = value }
            override fun putLong(key: String?, value: Long) = apply { updates[requireNotNull(key)] = value }
            override fun putFloat(key: String?, value: Float) = apply { updates[requireNotNull(key)] = value }
            override fun putBoolean(key: String?, value: Boolean) = apply { updates[requireNotNull(key)] = value }
            override fun remove(key: String?) = apply { updates[requireNotNull(key)] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                transaction(app) {
                    // Diff decoded values: no record read, deep JSON copy or per-key toString.
                    val old = runCatching { values() }.getOrNull() ?: return@transaction commitDocument()
                    val next: LinkedHashMap<String, Any> = if (clear) LinkedHashMap() else LinkedHashMap(old)
                    updates.forEach { (key, value) -> if (value == null) next.remove(key) else next[key] = value }
                    val keys = (old.keys + next.keys).filter { old[it] != next[it] }
                    if (keys.isNotEmpty()) {
                        val document = JSONObject()
                        next.forEach { (key, value) -> document.put(key, encode(value)) }
                        write(app, name, document.toString())
                        transactionDocuments[name] = next
                        changes.getOrPut(name) { linkedSetOf() }.addAll(keys)
                    }
                }
                return true
            }
            /** Raw-JSON path for a document this build cannot decode; unknown entries survive. */
            private fun commitDocument() {
                    val old = document()
                    val next = if (clear) JSONObject() else JSONObject(old.toString())
                    updates.forEach { (key, value) -> if (value == null) next.remove(key) else next.put(key, encode(value)) }
                    val keys = (old.keys().asSequence().toSet() + next.keys().asSequence().toSet()).filter { old.opt(it)?.toString() != next.opt(it)?.toString() }
                    if (keys.isNotEmpty()) {
                        write(app, name, next.toString())
                        changes.getOrPut(name) { linkedSetOf() }.addAll(keys)
                    }
            }
            override fun apply() { commit() }
        }
    }
}
