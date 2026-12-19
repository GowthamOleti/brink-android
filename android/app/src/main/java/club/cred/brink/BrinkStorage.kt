package club.cred.brink

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Reader
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.ConcurrentHashMap

/** One database/transaction boundary for the library, catalog, progress and playback snapshot.
 * Legacy preferences/files are retained so migration never destroys its input. */
internal data class PlaybackStorageRevision(val library: Long = 0, val playback: Long = 0, val progress: Long = 0)

internal data class BrinkLibraryUiRevision(
    val catalog: Long = 0,
    val playback: Long = 0,
    val progress: Long = 0,
    val bookmarks: Long = 0,
    val archive: Long = 0,
    val settings: Long = 0,
    val downloads: Long = 0,
    val handoff: Long = 0,
)

internal object BrinkStorage {
    private val lock = Any()
    private var helper: SQLiteOpenHelper? = null
    @Volatile private var openDatabase: SQLiteDatabase? = null
    private val preferences = ConcurrentHashMap<String, StoredPreferences>()
    private val changes = linkedMapOf<String, MutableSet<String>>()
    private val writtenRecords = linkedSetOf<String>()
    private val originalPreferenceDocuments = mutableMapOf<String, String?>()
    private val rollbackActions = mutableListOf<() -> Unit>()
    private val commitActions = mutableListOf<() -> Unit>()
    /** Decoded preference documents for the current outer transaction only. Getters inside a
     * transaction otherwise re-read and re-parse the whole record on every call. */
    private val transactionDocuments = mutableMapOf<String, Map<String, Any>>()
    private var transactionActive = false
    /** Set when a sync apply has written the merged version's edit times; its writes are not new edits. */
    private var editTimesReplaced = false
    /** Set by periodic playing checkpoints so playhead-only ticks don't bump sync state or trigger uploads. */
    private var checkpointSyncSuppressed = false
    /** Fields a store named as edited in this transaction, beyond what its record names imply. */
    private val markedFields = linkedSetOf<String>()
    private val reservedRecords = setOf("catalog", "catalog-last-good", "catalog-damaged", "pre-restore", "playback", "playback-position", "download-owner", "catalog-format")
    private fun reservedRecord(name: String): Boolean = name in reservedRecords || name.startsWith("catalog-v3/") || name.startsWith("collections-v1/") || name.startsWith("archive-v1/")
    private fun catalogRecord(name: String): Boolean = name == "catalog" || name.startsWith("catalog-v3/")
    @Volatile private var revision = PlaybackStorageRevision()
    fun playbackRevision(): PlaybackStorageRevision = revision
    private val mutableUiRevision = MutableStateFlow(BrinkLibraryUiRevision())
    val uiRevision = mutableUiRevision.asStateFlow()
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
        openDatabase?.let { return it }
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
                    db.execSQL("CREATE TABLE IF NOT EXISTS episode_browse_keys (name TEXT PRIMARY KEY NOT NULL, id TEXT NOT NULL, title TEXT NOT NULL, published INTEGER NOT NULL, duration INTEGER NOT NULL, season INTEGER, audio TEXT NOT NULL, guid TEXT NOT NULL)")
                    for ((event, row) in listOf("INSERT" to "NEW", "UPDATE OF value" to "NEW", "DELETE" to "OLD")) {
                        db.execSQL("CREATE TRIGGER IF NOT EXISTS episode_browse_${event.substringBefore(' ')} AFTER $event ON records " +
                            "WHEN $row.name LIKE 'catalog-v3/preview/%' BEGIN DELETE FROM episode_browse_keys WHERE name = $row.name; END")
                    }
                    BrinkProgressTable.create(db)
                    db.execSQL("CREATE TABLE IF NOT EXISTS google_sync_state (id INTEGER PRIMARY KEY CHECK(id = 1), revision INTEGER NOT NULL DEFAULT 0, email TEXT, owner TEXT, baseline TEXT, synced INTEGER NOT NULL DEFAULT -1, installation TEXT)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS linked_library_state (scope TEXT PRIMARY KEY, cursor INTEGER NOT NULL DEFAULT 0, captured INTEGER NOT NULL DEFAULT -1)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS linked_library_items (scope TEXT NOT NULL, kind TEXT NOT NULL, id TEXT NOT NULL, local_id TEXT, value TEXT, modified TEXT NOT NULL DEFAULT '', winner TEXT NOT NULL DEFAULT '', device TEXT NOT NULL DEFAULT '', PRIMARY KEY(scope, kind, id))")
                    db.execSQL("CREATE INDEX IF NOT EXISTS linked_library_local ON linked_library_items(scope, kind, local_id)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS linked_library_outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, scope TEXT NOT NULL, kind TEXT NOT NULL, entity TEXT NOT NULL, mutation TEXT NOT NULL, payload TEXT NOT NULL)")
                    db.execSQL("CREATE INDEX IF NOT EXISTS linked_library_pending ON linked_library_outbox(scope, seq)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS linked_library_queue (scope TEXT NOT NULL, revision TEXT NOT NULL, slot INTEGER NOT NULL, data TEXT NOT NULL, PRIMARY KEY(scope, revision, slot))")
                    db.execSQL("CREATE INDEX IF NOT EXISTS episode_browse_audio ON episode_browse_keys(audio)")
                    // Added 12-15 for the "Season and episode" sort. Rows cached before it hold NULL, which is right:
                    // their previews predate episode numbers, and a refreshed preview replaces its row (trigger above).
                    val hasEpisode = db.rawQuery("PRAGMA table_info(episode_browse_keys)", null).use { columns ->
                        var found = false
                        while (columns.moveToNext()) if (columns.getString(1) == "episode") found = true
                        found
                    }
                    if (!hasEpisode) db.execSQL("ALTER TABLE episode_browse_keys ADD COLUMN episode INTEGER")
                    db.execSQL("INSERT OR IGNORE INTO google_sync_state(id) VALUES (1)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS google_sync_edits (field TEXT PRIMARY KEY NOT NULL, at INTEGER NOT NULL)")
                    db.execSQL("CREATE TABLE IF NOT EXISTS google_sync_audio (account TEXT NOT NULL COLLATE NOCASE, episode TEXT NOT NULL, path TEXT NOT NULL, modified INTEGER NOT NULL, bytes INTEGER NOT NULL, drive_id TEXT NOT NULL, sha256 TEXT NOT NULL, PRIMARY KEY(account, episode))")
                }
                override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
                    error("Unsupported Brink library migration: $oldVersion to $newVersion")
                }
            }.apply { setWriteAheadLoggingEnabled(true) }
            databaseGeneration++
        }
        return checkNotNull(helper).writableDatabase.also { openDatabase = it }
    }
    private fun put(db: SQLiteDatabase, name: String, value: String) {
        // A previously unopened preference family may be acquired after its first write in an
        // outer transaction. Keep its committed preimage so lock-free readers cannot see pending
        // values even if that new preference object is shared before commit.
        if (transactionActive && !reservedRecord(name) && !preferences.containsKey(name) && !originalPreferenceDocuments.containsKey(name)) {
            originalPreferenceDocuments[name] = readRecord(db, name)
        }
        transactionDocuments.remove(name)
        // Writing the value a record already holds is not a change. Marking it written would count as a library edit
        // (Google sync publishes again) and refresh every reader of that record.
        val unchanged = db.compileStatement("SELECT count(*) FROM records WHERE name = ? AND value = ?").use {
            it.bindString(1, name); it.bindString(2, value); it.simpleQueryForLong() > 0
        }
        if (unchanged) return
        val values = ContentValues().apply { put("name", name); put("value", value) }
        check(db.insertWithOnConflict("records", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "Library could not be saved" }
        writtenRecords.add(name)
    }
    fun initialize(context: Context) = synchronized(lock) { database(context); Unit }
    /** Changes whenever the database is reopened (tests, restores that replace the file). */
    @Volatile var databaseGeneration = 0L
    @Volatile var downloadOwnerWriteCount = 0L
        private set
    /** A row write must not invalidate the decoded legacy preference document. */
    internal fun <T> progressTables(context: Context, write: Boolean, publish: Boolean = write,
        action: (SQLiteDatabase) -> T): T = transaction(context) {
        action(database(context)).also {
            if (write) writtenRecords.add("progress-rows")
            if (publish) writtenRecords.add("progress-visible")
        }
    }
    /** An indexed read on the WAL pool. Catalog writers hold the app lock, which this read bypasses. */
    internal fun readCommittedResume(id: String): Long? = openDatabase?.let { db ->
        BrinkProgressTable.resume(db, id)?.positionMs ?: 0L
    }
    /** Device-local paired-watch acknowledgements; indexed rows, excluded from portable backups. */
    internal fun <T> wearPeerRows(context: Context, write: Boolean, action: (SQLiteDatabase) -> T): T = transaction(context) {
        action(database(context)).also { if (write) writtenRecords.add("wear-peer-ledger") }
    }
    internal fun <T> linkedLibrary(context: Context, block: (SQLiteDatabase) -> T): T = transaction(context) {
        block(database(context))
    }

    internal fun episodeForAudio(context: Context, url: String): String? = transaction(context) {
        database(context).rawQuery("SELECT id FROM episode_browse_keys WHERE audio = ? LIMIT 4", arrayOf(url)).use { rows ->
            while (rows.moveToNext()) {
                val id = rows.getString(0)
                if (BrinkCatalogStore.containsEpisode(context, id)) return@transaction id
            }
            null
        }
    }

    fun read(context: Context, name: String): String? = synchronized(lock) { readRecord(database(context), name) }
    internal const val CATALOG_PREVIEW_BATCH_SIZE = 32
    private const val RECORD_CHUNK = 100_000
    private const val CATALOG_PREVIEW_PREFIX = "catalog-v3/preview/"

    internal fun catalogBrowseKeys(context: Context, names: List<String>): List<BrinkEpisodeBrowseKey> = transaction(context) {
        if (names.isEmpty()) return@transaction emptyList()
        require(names.size <= CATALOG_PREVIEW_BATCH_SIZE)
        val db = database(context)
        val found = HashMap<String, BrinkEpisodeBrowseKey>(names.size)
        db.rawQuery("SELECT name, id, title, published, duration, season, audio, guid, episode FROM episode_browse_keys " +
            "WHERE name IN (${names.joinToString { "?" }})", names.toTypedArray()).use { rows ->
            while (rows.moveToNext()) found[rows.getString(0)] = BrinkEpisodeBrowseKey(rows.getString(1), rows.getString(2),
                rows.getLong(3), rows.getLong(4), if (rows.isNull(5)) null else rows.getInt(5), rows.getString(6), rows.getString(7),
                if (rows.isNull(8)) null else rows.getInt(8))
        }
        val missing = names.filterNot(found::containsKey)
        if (missing.isNotEmpty()) readCatalogPreviews(context, missing, requireBodies = false) { name, value ->
            val key = BrinkEpisodeBrowseKey.decode(JSONObject(value))
            found[name] = key
            saveCatalogBrowseKey(context, name, key)
        }
        names.map { found[it] ?: error("A saved episode preview is missing") }
    }

    internal fun saveCatalogBrowseKey(context: Context, name: String, key: BrinkEpisodeBrowseKey) {
        database(context).execSQL("INSERT OR REPLACE INTO episode_browse_keys(name, id, title, published, duration, season, audio, guid, episode) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any?>(name, key.id, key.title, key.publishedAt, key.durationSeconds, key.seasonNumber, key.audio, key.guid, key.episodeNumber))
    }

    internal fun catalogRecentIds(context: Context, slot: String, expected: Int, since: Long,
        includeUndated: Boolean): List<String>? = transaction(context) {
        val range = arrayOf("$CATALOG_PREVIEW_PREFIX$slot/", "$CATALOG_PREVIEW_PREFIX${slot}0")
        val db = database(context)
        val count = db.rawQuery("SELECT count(*) FROM episode_browse_keys WHERE name >= ? AND name < ?", range).use {
            check(it.moveToFirst()); it.getInt(0)
        }
        if (count != expected) return@transaction null
        val date = if (includeUndated) "(published <= 0 OR published >= ?)" else "published >= ? AND published > 0"
        db.rawQuery("SELECT id FROM episode_browse_keys WHERE name >= ? AND name < ? AND $date", range + since.toString()).use { rows ->
            buildList { while (rows.moveToNext()) add(rows.getString(0)) }
        }
    }

    internal fun catalogLatestEligibleIds(context: Context, slot: String, expected: Int, until: Long,
        eligible: (String) -> Boolean): List<String>? {
        var latest: String? = null
        val indexed = visitCatalogDatedIds(context, slot, expected, 1L, until) { id, _ ->
            if (eligible(id)) latest = id
            latest == null
        }
        return if (indexed) listOfNotNull(latest) else null
    }

    /** Visit newest dates first; the visitor can stop once it has enough samples. */
    internal fun visitCatalogDatedIds(context: Context, slot: String, expected: Int, since: Long, until: Long,
        visit: (String, Long) -> Boolean): Boolean = transaction(context) {
        val range = arrayOf("$CATALOG_PREVIEW_PREFIX$slot/", "$CATALOG_PREVIEW_PREFIX${slot}0")
        val db = database(context)
        val count = db.rawQuery("SELECT count(*) FROM episode_browse_keys WHERE name >= ? AND name < ?", range).use {
            check(it.moveToFirst()); it.getInt(0)
        }
        if (count != expected) return@transaction false
        db.rawQuery("SELECT id, published FROM episode_browse_keys WHERE name >= ? AND name < ? AND published BETWEEN ? AND ? " +
            "ORDER BY published DESC, id ASC", range + arrayOf(since.coerceAtLeast(1L).toString(), until.toString())).use { rows ->
            while (rows.moveToNext()) {
                if (!visit(rows.getString(0), rows.getLong(1))) break
            }
        }
        true
    }

    /** Reads one small batch of previews. The optional body check uses only the name index. */
    internal fun readCatalogPreviews(context: Context, names: List<String>, requireBodies: Boolean,
        consume: (String, String) -> Unit) = synchronized(lock) {
        require(names.size in 1..CATALOG_PREVIEW_BATCH_SIZE && names.all { it.startsWith(CATALOG_PREVIEW_PREFIX) })
        val placeholders = names.joinToString { "?" }
        val bodyColumn = if (requireBodies) ", EXISTS(SELECT 1 FROM records AS body " +
            "WHERE body.name = 'catalog-v3/episode/' || substr(preview.name, ${CATALOG_PREVIEW_PREFIX.length + 1}))" else ""
        val db = database(context)
        db.rawQuery("SELECT preview.name, length(preview.value), " +
            "CASE WHEN typeof(preview.value) = 'blob' THEN NULL ELSE substr(preview.value, 1, $RECORD_CHUNK) END$bodyColumn, " +
            "CASE WHEN typeof(preview.value) = 'blob' THEN preview.value END " +
            "FROM records AS preview WHERE preview.name IN ($placeholders)", names.toTypedArray()).use { rows ->
            val packedColumn = if (requireBodies) 4 else 3
            while (rows.moveToNext()) {
                check(!requireBodies || rows.getInt(3) != 0) { "A saved episode body is missing" }
                val name = rows.getString(0)
                val packed = rows.getBlob(packedColumn)
                if (packed != null) { consume(name, inflateRecord(packed)); continue }
                val length = rows.getInt(1)
                val first = rows.getString(2)
                consume(name, if (length <= RECORD_CHUNK) first else readRecordRemainder(db, name, length, first))
            }
        }
    }

    private fun readRecord(db: SQLiteDatabase, name: String): String? {
        val (length, first) = db.rawQuery("SELECT typeof(value) = 'blob', CASE WHEN typeof(value) = 'blob' THEN value END, " +
            "length(value), CASE WHEN typeof(value) = 'blob' THEN NULL ELSE substr(value, 1, $RECORD_CHUNK) END FROM records WHERE name = ?", arrayOf(name)).use {
            if (!it.moveToFirst()) return null
            if (it.getInt(0) != 0) return inflateRecord(it.getBlob(1))
            val length = it.getInt(2)
            val first = it.getString(3)
            if (length <= RECORD_CHUNK) return first
            length to first
        }
        return readRecordRemainder(db, name, length, first)
    }

    /**
     * Episode bodies and previews are stored deflated. At 524 shows they were 1.25 GB of a 2.6 GB library: full show notes,
     * a plain-text copy of the same notes and the same artwork and feed URLs on every row compress 1.7–2.6×. Other records
     * stay text. A row's SQLite type says which it is, so rows written before this change read as they are and are packed
     * the next time they are written. One deflater and inflater are reused under [lock].
     */
    private fun packable(name: String) = name.startsWith(CATALOG_EPISODE_PREFIX) || name.startsWith(CATALOG_PREVIEW_PREFIX)
    private const val CATALOG_EPISODE_PREFIX = "catalog-v3/episode/"
    /** A packed row is read in one cursor value, so it stays well inside Android's 2 MB CursorWindow. */
    private const val MAX_PACKED_BYTES = 512 * 1024
    private const val MAX_UNPACKED_BYTES = 8 * 1024 * 1024
    private val deflater = java.util.zip.Deflater(6)
    private val inflater = java.util.zip.Inflater()
    private val packBuffer = ByteArray(16 * 1024)
    private fun packRecord(text: String): ByteArray? {
        check(Thread.holdsLock(lock))
        val input = text.toByteArray(Charsets.UTF_8)
        if (input.size < 256) return null
        deflater.reset(); deflater.setInput(input); deflater.finish()
        val out = java.io.ByteArrayOutputStream(input.size / 2 + 64)
        while (!deflater.finished()) {
            out.write(packBuffer, 0, deflater.deflate(packBuffer))
            if (out.size() > MAX_PACKED_BYTES) return null
        }
        return out.toByteArray().takeIf { it.size < input.size * 9 / 10 }
    }
    private fun inflateRecord(packed: ByteArray): String {
        check(Thread.holdsLock(lock))
        inflater.reset(); inflater.setInput(packed)
        val out = java.io.ByteArrayOutputStream(packed.size * 3)
        while (!inflater.finished()) {
            val count = inflater.inflate(packBuffer)
            check(count > 0 || !(inflater.needsInput() || inflater.needsDictionary())) { "A saved episode record is damaged" }
            out.write(packBuffer, 0, count)
            check(out.size() <= MAX_UNPACKED_BYTES) { "A saved episode record is too large" }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun readRecordRemainder(db: SQLiteDatabase, name: String, length: Int, first: String): String {
        // Catalogs/resume banks may exceed Android's CursorWindow size. Read text in bounded
        // SQLite character chunks (not UTF-16 offsets), preserving supplementary Unicode.
        val result = StringBuilder(first)
        var offset = RECORD_CHUNK + 1
        while (offset <= length) {
            db.rawQuery("SELECT substr(value, ?, ?) FROM records WHERE name = ?",
                arrayOf(offset.toString(), RECORD_CHUNK.toString(), name)).use {
                check(it.moveToFirst()) { "Library record disappeared during read" }
                result.append(it.getString(0))
            }
            offset += RECORD_CHUNK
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
        database(context).rawQuery("SELECT value FROM records WHERE name = ? AND typeof(value) = 'blob'", arrayOf(name)).use { row ->
            if (row.moveToFirst()) return@synchronized java.io.StringReader(inflateRecord(row.getBlob(0)))
        }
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
        // Deflate output is deterministic, so an unchanged packed row still compares equal and is not rewritten. A text
        // row from before packing never equals a blob, so it is packed on its first rewrite.
        val packed = if (packable(name)) packRecord(value) else null
        fun android.database.sqlite.SQLiteStatement.bindValue(index: Int) {
            if (packed != null) bindBlob(index, packed) else bindString(index, value)
        }
        val inserted = db.compileStatement("INSERT OR IGNORE INTO records(name, value) VALUES (?, ?)").use {
            it.bindString(1, name); it.bindValue(2); it.executeInsert() != -1L
        }
        val changed = inserted || db.compileStatement("UPDATE records SET value = ? WHERE name = ? AND value IS NOT ?").use {
            it.bindValue(1); it.bindString(2, name); it.bindValue(3); it.executeUpdateDelete() > 0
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
    fun catalogMembershipSealed(context: Context, slot: String, version: String): Boolean =
        database(context).rawQuery("SELECT 1 FROM catalog_member_versions WHERE slot = ? AND version = ?", arrayOf(slot, version)).use { it.moveToFirst() }
    /** Before one show's slot is rewritten, sets its current members aside for [collectCatalogSlotGarbage]. */
    fun beginCatalogSlotUpdate(context: Context, slot: String?) {
        val db = database(context)
        db.execSQL("CREATE TEMP TABLE IF NOT EXISTS catalog_previous_members (name TEXT PRIMARY KEY NOT NULL)")
        db.delete("catalog_previous_members", null, null)
        if (slot != null) db.execSQL("INSERT INTO catalog_previous_members(name) SELECT name FROM catalog_members WHERE slot = ?", arrayOf(slot))
    }
    /**
     * Deletes the rows one rewritten show no longer uses, reading only that show's membership. Names inside the
     * slot belong to it alone. An episode index can also be claimed by a second show following the same feed, so
     * it stays while any other slot lists it.
     */
    fun collectCatalogSlotGarbage(context: Context, slot: String) {
        val db = database(context)
        db.execSQL("DELETE FROM catalog_previous_members WHERE name IN (SELECT name FROM catalog_members WHERE slot = ?)", arrayOf(slot))
        val own = "catalog-v3/%/$slot/%"
        var deleted = db.delete("records", "name IN (SELECT name FROM catalog_previous_members WHERE name LIKE ?)", arrayOf(own))
        deleted += db.delete("records", "name IN (SELECT p.name FROM catalog_previous_members p WHERE p.name NOT LIKE ? AND " +
            "NOT EXISTS (SELECT 1 FROM catalog_members m WHERE m.name = p.name))", arrayOf(own))
        db.delete("catalog_previous_members", null, null)
        if (deleted > 0) writtenRecords.add("catalog-v3/collected")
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
        require(name.startsWith("collections-v1/") || name.startsWith("archive-v1/") || name.startsWith(BrinkBookmarkFolderStore.MEMBERS)) { "Only a collection record may be removed here" }
        if (database(context).delete("records", "name = ?", arrayOf(name)) > 0) writtenRecords.add(name)
    }
    internal fun removeBookmarkFolderMemberships(context: Context, folderId: String?) = transaction(context) {
        val prefix = BrinkBookmarkFolderStore.MEMBERS
        val range = arrayOf(prefix, prefix.dropLast(1) + "0")
        val deleted = if (folderId == null) database(context).delete("records", "name >= ? AND name < ?", range)
            else database(context).delete("records", "name >= ? AND name < ? AND value = ?", range + folderId)
        if (deleted > 0) writtenRecords.add(prefix)
    }
    fun write(context: Context, name: String, value: String) = transaction(context) {
        put(database(context), name, value)
        if (name == "download-owner") downloadOwnerWriteCount++
    }
    fun <T> transaction(context: Context, action: () -> T): T = synchronized(lock) {
        val db = database(context)
        if (db.inTransaction()) return@synchronized action()
        writtenRecords.clear()
        originalPreferenceDocuments.clear()
        transactionDocuments.clear()
        db.beginTransaction()
        transactionActive = true
        var successful = false
        var googleChanged = false
        try {
            val result = action()
            googleChanged = googleSyncChanges()
            if (googleChanged && checkpointSyncSuppressed &&
                writtenRecords.all { it == "progress-rows" || it == "playback-position" }) {
                googleChanged = false
            }
            if (googleChanged) db.execSQL("UPDATE google_sync_state SET revision = revision + 1 WHERE id = 1")
            if (googleChanged && !editTimesReplaced) stampEdits(db, editedFields(), System.currentTimeMillis())
            db.setTransactionSuccessful()
            successful = true
            result
        } finally {
            var committed = false
            try {
                db.endTransaction()
                committed = successful
                if (committed && googleChanged) BrinkGoogleSync.libraryChanged()
                // Publish only committed preference documents. Unrelated catalog writes must not
                // make UI getters wait for the database or repeatedly decode JSON.
                // A preference family may have been first acquired inside this transaction.
                // On rollback its constructor must not leave an uncommitted read snapshot behind.
                // A committed family's final decoded document is already known; reuse it instead
                // of reading and parsing the record again. Rollbacks always re-read.
                writtenRecords.forEach { preferences[it]?.refreshCommitted(if (successful) transactionDocuments[it] else null) }
                if (successful && writtenRecords.isNotEmpty()) publishRevisions()
                else if (!successful && ("progress-rows" in writtenRecords || "brink-progress" in writtenRecords)) BrinkProgress.clearMemory()
                val notifications = if (successful) changes.mapValues { it.value.toList() } else emptyMap()
                changes.clear()
                notifications.forEach { (name, keys) -> preferences[name]?.notifyChanges(keys) }
            } finally {
                if (committed) commitActions.forEach { finish -> runCatching(finish) }
                else rollbackActions.asReversed().forEach { undo -> runCatching(undo) }
                commitActions.clear()
                rollbackActions.clear()
                changes.clear(); writtenRecords.clear(); originalPreferenceDocuments.clear(); transactionDocuments.clear(); transactionActive = false
                editTimesReplaced = false
                checkpointSyncSuppressed = false
                markedFields.clear()
            }
        }
    }
    private val googleSyncRecords = setOf("brink-extras", "brink-progress", "progress-rows",
        "playback", "playback-position", BrinkListeningStatsStore.FAMILY, BrinkArchiveStore.FAMILY,
        BrinkShowPreferencesStore.FAMILY, BrinkAutoQueueStore.RULES_FAMILY, "brink-download-automation")
    // Not part of the sync document: which inbox rows were seen and the post-restore feed refill stay on this phone, so
    // writing them must not publish the whole library again.
    private val localOnlyNativeKeys = setOf("lastRefreshAt", "sleepUntil", "sleepTimer", "inboxSeen", "refillFeedsAfterRestore", "releasesRefreshedAt")

    /** Automatic-download bookkeeping: per-show clock baselines and completion receipts stay on this phone. */
    private fun localOnlyDownloadAutomationKey(key: String) =
        key.startsWith("baseline:") || key.startsWith("completed:") || key == "followEvents"

    private fun googleSyncChanges(): Boolean = writtenRecords.any { key ->
        key in googleSyncRecords && !(key == "brink-download-automation" &&
            changes[key].orEmpty().let { keys -> keys.isNotEmpty() && keys.all(::localOnlyDownloadAutomationKey) }) ||
            key.startsWith("collections-v1/") || key.startsWith("archive-v1/") || key.startsWith(BrinkBookmarkFolderStore.PREFIX) ||
            key == BrinkCatalogStore.localFilesRecord
    } || changes["brink-native"].orEmpty().any { it !in localOnlyNativeKeys } ||
        "metered" in changes["brink-downloads"].orEmpty()

    /**
     * The sync document fields this transaction edited, so the newer of two concurrent edits can win when two phones
     * changed the same thing. A write that cannot be placed counts for every field without its own time ("*").
     */
    private fun editedFields(): Set<String> = buildSet {
        for (key in writtenRecords) when {
            key == "brink-native" -> for (name in changes[key].orEmpty()) when (name) {
                in localOnlyNativeKeys -> Unit
                "bookmarksRevision" -> add("bookmarks")
                in BrinkSyncEditTimes.nativeFields -> add(name)
                // A key with no field of its own is not dated: a catch-all time would make every untimed field look
                // newly edited and win conflicts it has nothing to do with.
                else -> Unit
            }
            key == "brink-extras" -> add("extras")
            key == "brink-progress" || key == "progress-rows" -> add("progress")
            key == BrinkListeningStatsStore.FAMILY -> add("listeningStats")
            key == BrinkArchiveStore.FAMILY || key.startsWith("archive-v1/") -> add("archive")
            key == BrinkShowPreferencesStore.FAMILY -> add("showPreferences")
            key == BrinkAutoQueueStore.RULES_FAMILY || key.startsWith("collections-v1/auto-queue") -> add("autoQueue")
            key == "brink-download-automation" -> if (!changes[key].orEmpty().all(::localOnlyDownloadAutomationKey) || changes[key].isNullOrEmpty())
                add("downloadAutomation")
            key.startsWith("collections-v1/show-display") -> add("showDisplay")
            key.startsWith("collections-v1/folder/") -> add("folders")
            key.startsWith("collections-v1/smart/") -> add("smartPlaylists")
            key == "collections-v1/manifest" -> { add("folders"); add("smartPlaylists") }
            key.startsWith(BrinkBookmarkFolderStore.PREFIX) -> add(BrinkBookmarkFolderStore.DOCUMENT_FIELD)
            key == "playback-position" -> add(BrinkSyncEditTimes.PLAYHEAD)
        }
        addAll(markedFields)
        if ("metered" in changes["brink-downloads"].orEmpty()) add("meteredDownloads")
    }

    private fun stampEdits(db: SQLiteDatabase, fields: Set<String>, at: Long) {
        for (field in fields) db.execSQL("INSERT INTO google_sync_edits(field, at) VALUES(?, ?) " +
            "ON CONFLICT(field) DO UPDATE SET at = max(at, excluded.at)", arrayOf<Any>(field, at))
    }

    /** Names a sync document field this transaction edits that its record alone does not identify. */
    internal fun markEdited(field: String) {
        check(transactionActive) { "An edited field needs a transaction" }
        markedFields += field
    }

    /** Suppresses Google Sync revision/edit bumps for a position-only periodic playback checkpoint. */
    internal fun suppressSyncForCheckpoint() {
        check(transactionActive) { "Checkpoint sync suppression needs a transaction" }
        checkpointSyncSuppressed = true
    }

    /**
     * Another phone's change to [field], made at [at], is being written in this transaction. Nothing written in it is
     * dated now; each applied change dates only its own field, so one page of changes cannot give an old follow the
     * time of a newer history entry. Must run inside a transaction.
     */
    internal fun appliedEdit(context: Context, field: String?, at: Long) {
        check(transactionActive) { "An applied edit time needs a transaction" }
        editTimesReplaced = true
        if (field != null) stampEdits(database(context), setOf(field), at.coerceIn(1, System.currentTimeMillis()))
    }

    /** When this phone last edited [field], or null if it has no record of an edit. Must run under the storage lock. */
    internal fun editTime(db: SQLiteDatabase, field: String): Long? =
        db.rawQuery("SELECT at FROM google_sync_edits WHERE field = ?", arrayOf(field)).use { if (it.moveToFirst()) it.getLong(0) else null }

    /** When this phone last edited each sync document field, in epoch milliseconds. */
    internal fun syncEditTimes(context: Context): JSONObject = synchronized(lock) {
        JSONObject().apply {
            database(context).rawQuery("SELECT field, at FROM google_sync_edits", null).use { rows ->
                while (rows.moveToNext()) put(rows.getString(0), rows.getLong(1))
            }
        }
    }

    /**
     * Applying a merged sync version takes its edit times (each field's newest edit on any phone) instead of stamping
     * its writes as edits made now. Must run inside the transaction that applies the version.
     */
    internal fun replaceSyncEditTimes(context: Context, times: JSONObject?) = transaction(context) {
        val db = database(context)
        editTimesReplaced = true
        times?.keys()?.forEach { field -> (times.opt(field) as? Number)?.toLong()?.takeIf { it > 0 }?.let { stampEdits(db, setOf(field), it) } }
    }

    /**
     * For cleanups the app runs on its own (folding duplicate follows or default smart playlists): the current
     * transaction's writes still publish, but keep each field's edit time instead of stamping it as edited now. Stamped,
     * an automatic fold looked like the listener had just edited likes, progress, bookmarks and playlists, and in the
     * next conflict it beat another phone's real, newer edits. Must run inside the transaction that writes.
     */
    internal fun keepSyncEditTimes(context: Context) = replaceSyncEditTimes(context, null)

    internal fun markGoogleSyncDirty(context: Context) = transaction(context) {
        database(context).execSQL("UPDATE google_sync_state SET revision = revision + 1 WHERE id = 1")
    }

    internal data class GoogleSyncState(val revision: Long, val email: String?, val owner: String?,
        val baseline: String?, val synced: Long)

    internal fun googleSyncState(context: Context): GoogleSyncState = transaction(context) {
        val installation = syncInstallation(context, create = false)
        database(context).rawQuery("SELECT revision, email, owner, baseline, synced, installation FROM google_sync_state WHERE id = 1", null).use {
            check(it.moveToFirst())
            val sameInstall = installation != null && installation == it.getString(5)
            GoogleSyncState(it.getLong(0), it.getString(1), it.getString(2).takeIf { sameInstall },
                it.getString(3).takeIf { sameInstall }, if (sameInstall) it.getLong(4) else -1)
        }
    }

    private fun syncInstallation(context: Context, create: Boolean): String? {
        val file = File(context.noBackupFilesDir, "google-sync-installation")
        if (file.isFile && file.length() == 36L) return file.readText()
        if (!create) return null
        return java.util.UUID.randomUUID().toString().also(file::writeText)
    }

    internal fun saveGoogleSyncState(context: Context, email: String, owner: String?, baseline: String?, synced: Long,
        acknowledgeCurrent: Boolean = false) = transaction(context) {
        val revision = if (acknowledgeCurrent) googleSyncState(context).revision + if (googleSyncChanges()) 1 else 0 else synced
        database(context).execSQL("UPDATE google_sync_state SET email = ?, owner = ?, baseline = ?, synced = ?, installation = ? WHERE id = 1",
            arrayOf<Any?>(email, owner, baseline, revision, syncInstallation(context, create = true)))
    }

    internal fun cloudAudio(context: Context, email: String, id: String, file: File): BrinkCloudAudio.Reference? = transaction(context) {
        database(context).rawQuery("SELECT drive_id, sha256 FROM google_sync_audio WHERE account = ? AND episode = ? AND path = ? AND modified = ? AND bytes = ?",
            arrayOf(email, id, file.name, file.lastModified().toString(), file.length().toString())).use { cursor ->
            if (!cursor.moveToFirst()) null else BrinkCloudAudio.Reference(id, cursor.getString(0), file.length(), cursor.getString(1))
        }
    }

    internal fun saveCloudAudio(context: Context, email: String, file: File, audio: BrinkCloudAudio.Reference) = transaction(context) {
        database(context).execSQL("INSERT OR REPLACE INTO google_sync_audio(account, episode, path, modified, bytes, drive_id, sha256) VALUES (?, ?, ?, ?, ?, ?, ?)",
            arrayOf<Any>(email, audio.episodeId, file.name, file.lastModified(), audio.bytes, audio.driveId, audio.sha256))
    }

    /** Compensate platform mutations when the outer SQLite transaction rolls back. */
    internal fun onRollback(action: () -> Unit) {
        check(Thread.holdsLock(lock) && transactionActive)
        rollbackActions += action
    }
    internal fun markHandoff() {
        check(Thread.holdsLock(lock) && transactionActive)
        writtenRecords.add("linked-handoff")
    }
    internal fun onCommit(action: () -> Unit) {
        check(Thread.holdsLock(lock) && transactionActive)
        commitActions += action
    }
    private fun publishRevisions() {
        val catalogChanged = writtenRecords.any(::catalogRecord)
        revision = revision.copy(
            library = revision.library + if (catalogChanged) 1 else 0,
            playback = revision.playback + if ("playback" in writtenRecords) 1 else 0,
            progress = revision.progress + if ("progress-rows" in writtenRecords || "brink-progress" in writtenRecords) 1 else 0,
        )
        val nativeKeys = changes["brink-native"].orEmpty()
        val ui = mutableUiRevision.value
        mutableUiRevision.value = ui.copy(
            catalog = revision.library,
            playback = revision.playback,
            handoff = ui.handoff + if ("linked-handoff" in writtenRecords) 1 else 0,
            progress = ui.progress + if ("progress-visible" in writtenRecords || "completed" in changes["brink-progress"].orEmpty()) 1 else 0,
            bookmarks = ui.bookmarks + if ("bookmarksRevision" in nativeKeys) 1 else 0,
            archive = ui.archive + if (BrinkArchiveStore.FAMILY in writtenRecords) 1 else 0,
            settings = ui.settings + if (nativeKeys.any { it != "bookmarksRevision" && it != "bookmarks" }) 1 else 0,
            downloads = ui.downloads + if ("brink-downloads" in writtenRecords) 1 else 0,
        )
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
    /**
     * Opens families off the main thread. Opening decodes the whole document under the app lock, which
     * a feed publish can hold for seconds; once open, reads use the lock-free committed snapshot.
     */
    fun warmPreferences(context: Context, names: List<String>) {
        for (name in names) if (!preferences.containsKey(name)) runCatching { preferences(context, name) }
    }
    /** Read-only view for internal consumers. Preference commits always replace the set. */
    internal fun stringSet(context: Context, family: String, key: String): Set<String> {
        val stored = preferences[family] ?: preferences(context, family) as StoredPreferences
        return stored.stringSet(key).orEmpty()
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
        writtenRecords.addAll(listOf("catalog", "playback", "brink-progress", "progress-visible"))
        put(db, "pre-restore", "{\"version\":2,\"storage\":\"recovery_records\"}")
        validate()
        preferences.keys.forEach { name ->
            val keys = read(context, name)?.let { JSONObject(it).keys().asSequence().toSet() }.orEmpty()
            changes.getOrPut(name) { linkedSetOf() }.addAll(keys + previousKeys[name].orEmpty())
        }
    }
    internal fun closeForTests() = synchronized(lock) {
        openDatabase = null; helper?.close(); helper = null; preferences.clear(); changes.clear(); writtenRecords.clear(); originalPreferenceDocuments.clear(); transactionDocuments.clear(); transactionActive = false; restoreGate = RestoreGate(); revision = PlaybackStorageRevision(); mutableUiRevision.value = BrinkLibraryUiRevision(); BrinkCatalogStore.clearMemory(); BrinkProgress.clearMemory()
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
        @Suppress("UNCHECKED_CAST")
        fun stringSet(key: String?): Set<String>? = value(key) as Set<String>?
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            stringSet(key)?.toMutableSet() ?: defValues?.toMutableSet()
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

/** Keep the success result for durable writes. The KTX edit helper returns Unit even when committing. */
internal inline fun SharedPreferences.commitChanges(change: SharedPreferences.Editor.() -> Unit): Boolean =
    edit().apply(change).commit()

// Cache and backup reserves must exclude bytes obtainable only by evicting other cached files.
@android.annotation.SuppressLint("UsableSpace")
internal fun File.brinkFreeBytes(): Long = usableSpace
