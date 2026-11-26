package club.cred.brink

import android.app.DownloadManager
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.net.Uri
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.security.MessageDigest
import java.util.concurrent.CancellationException

/** Rebuildable, device-local OS index. It never grants ownership of a file. */
internal object BrinkDownloadRepairInventory {
    const val CHUNK_SIZE = 32
    const val MAX_CACHE_BYTES = 32L * 1024 * 1024
    private const val MAX_TEXT = 8192
    private const val DIRECTORY = "download-repair-inventory"
    private val lock = Any()
    private val handles = mutableMapOf<String, Int>()
    private val audioName = Regex("[0-9a-f]{64}\\.audio")

    data class Row(val id: Long, val status: Int, val localUri: String?, val done: Long,
        val total: Long, val modified: Long, val hasActive: Boolean = false, val sourceUri: String? = null,
        val title: String? = null, val description: String? = null)

    /** Only Brink's DownloadManager rows are visible to this query. Reuse the repair status decoding. */
    fun visitLegacyRows(manager: DownloadManager, claimed: Set<Long>, only: Set<Long>? = null, visit: (Row) -> Unit): Long {
        val query = DownloadManager.Query().apply { if (only != null) setFilterById(*only.toLongArray()) }
        val cursor = manager.query(query) ?: throw IOException("Android download status is unavailable")
        return cursor.use {
            val idColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val statusColumn = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val columns by lazy(LazyThreadSafetyMode.NONE) { Columns(cursor) }
            var latest = 0L
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                latest = maxOf(latest, id)
                if (id <= 0 || id in claimed || only != null && id !in only) continue
                val status = cursor.getInt(statusColumn)
                if (isActive(status) || status == DownloadManager.STATUS_SUCCESSFUL) {
                    val row = readRow(cursor, columns, includeLabels = true)
                    if (row.hasActive || row.status == DownloadManager.STATUS_SUCCESSFUL) visit(row)
                }
            }
            latest
        }
    }

    class Inventory internal constructor(private val database: SQLiteDatabase, private val file: File) : AutoCloseable {
        private var closed = false
        fun lookup(paths: List<String>): Map<String, Row> = synchronized(lock) {
            check(!closed) { "The repair inventory is closed" }
            require(paths.size <= CHUNK_SIZE)
            require(paths.all { it.length <= MAX_TEXT })
            if (paths.isEmpty()) return@synchronized emptyMap()
            val found = linkedMapOf<String, Row>()
            val unique = paths.distinct()
            database.rawQuery("SELECT path,id,status,local_uri,done,total,modified,active,source_uri FROM entries WHERE path IN (${unique.joinToString(",") { "?" }})", unique.toTypedArray()).use { cursor ->
                while (cursor.moveToNext()) found[cursor.getString(0)] = storedRow(cursor)
            }
            found
        }
        override fun close() = synchronized(lock) {
            if (!closed) {
                closed = true
                try { database.close() } finally {
                    val key = file.absolutePath
                    val count = (handles[key] ?: 1) - 1
                    if (count == 0) handles.remove(key) else handles[key] = count
                }
            }
        }
    }

    fun loadOrBuild(context: Context, sessionId: String, owner: String, sourceSignature: String,
        checkActive: () -> Boolean): Inventory = loadOrBuild(context, sessionId, owner, sourceSignature,
        checkActive, { context.getSystemService(DownloadManager::class.java).query(DownloadManager.Query()) })

    /** Query injection keeps streaming, interrupted-build and failure behavior testable. */
    internal fun loadOrBuild(context: Context, sessionId: String, owner: String, sourceSignature: String,
        checkActive: () -> Boolean, query: () -> Cursor?): Inventory = synchronized(lock) {
        require(sessionId.isNotBlank() && sessionId.length <= 128)
        require(owner.isNotBlank() && owner.length <= 4096)
        require(sourceSignature.isNotBlank() && sourceSignature.length <= 4096)
        active(checkActive)
        val directory = cacheDirectory(context)
        val digest = MessageDigest.getInstance("SHA-256").digest(sessionId.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
        val file = File(directory, "$digest.db")
        rejectLink(file)
        cleanOrphans(directory, file)
        val roots = BrinkDownloadLocation.roots(context).map { it.absoluteFile to it.canonicalFile }
        if (roots.isEmpty()) throw IOException("Podcast storage is unavailable")
        val inventorySource = sourceSignature + roots.joinToString(separator = "\n", prefix = "\n") { it.second.path }
        var database: SQLiteDatabase? = null
        try {
            val otherBytes = cacheBytes(directory, file)
            if (MAX_CACHE_BYTES - otherBytes < 32 * 1024) throw IOException("The download repair cache is full")
            val db = SQLiteDatabase.openOrCreateDatabase(file, null)
            database = db
            db.rawQuery("PRAGMA journal_mode=OFF", null).use { it.moveToFirst() } // Derived cache; incomplete/corrupt builds are discarded.
            db.execSQL("PRAGMA synchronous=FULL")
            val pageSize = db.rawQuery("PRAGMA page_size", null).use { it.moveToFirst(); it.getLong(0) }
            val pageLimit = (MAX_CACHE_BYTES - otherBytes) / pageSize
            if (pageLimit < 8) throw IOException("The download repair cache is full")
            db.rawQuery("PRAGMA max_page_count=$pageLimit", null).use { it.moveToFirst() }
            db.execSQL("CREATE TABLE IF NOT EXISTS metadata (id INTEGER PRIMARY KEY CHECK(id=1), session TEXT NOT NULL, owner TEXT NOT NULL, source TEXT NOT NULL, complete INTEGER NOT NULL)")
            db.execSQL("CREATE TABLE IF NOT EXISTS entries (path TEXT PRIMARY KEY NOT NULL,id INTEGER NOT NULL,status INTEGER NOT NULL,local_uri TEXT,done INTEGER NOT NULL,total INTEGER NOT NULL,modified INTEGER NOT NULL,active INTEGER NOT NULL,source_uri TEXT)")
            val reusable = db.rawQuery("SELECT session,owner,source,complete FROM metadata WHERE id=1", null).use {
                it.moveToFirst() && it.getString(0) == sessionId && it.getString(1) == owner && it.getString(2) == inventorySource && it.getInt(3) == 1
            }
            if (!reusable) {
                if (handles.containsKey(file.absolutePath)) throw IOException("An older repair inventory is still in use")
                db.execSQL("UPDATE metadata SET complete=0 WHERE id=1")
                db.execSQL("DELETE FROM entries")
                db.execSQL("DELETE FROM metadata")
                db.execSQL("INSERT INTO metadata(id,session,owner,source,complete) VALUES(1,?,?,?,0)", arrayOf(sessionId, owner, inventorySource))
                val cursor = query() ?: throw IOException("Android download status is unavailable")
                cursor.use {
                    val columns = Columns(cursor)
                    var exhausted = false
                    while (!exhausted) {
                        active(checkActive)
                        val chunk = ArrayList<Pair<String, Row>>(CHUNK_SIZE)
                        var read = 0
                        while (read < CHUNK_SIZE) {
                            if (!cursor.moveToNext()) { exhausted = true; break }
                            read++
                            val row = readRow(cursor, columns)
                            val path = row.localUri?.let { candidatePath(roots, it) }
                            if (path != null) chunk += path to row
                        }
                        active(checkActive)
                        db.beginTransaction()
                        try {
                            chunk.forEach { (path, row) -> insert(db, path, row) }
                            db.setTransactionSuccessful()
                        } finally { db.endTransaction() }
                        if (cacheBytes(directory, null) > MAX_CACHE_BYTES) throw IOException("The download repair cache is full")
                        Thread.yield()
                    }
                }
                active(checkActive)
                db.execSQL("UPDATE metadata SET complete=1 WHERE id=1")
            }
            active(checkActive)
            handles[file.absolutePath] = (handles[file.absolutePath] ?: 0) + 1
            Inventory(db, file).also { database = null }
        } catch (failure: Throwable) {
            // Failed derived SQL can be rebuilt; never remove a cache held by another reader.
            if (failure is SQLiteException && !handles.containsKey(file.absolutePath)) {
                database?.close(); database = null
                Files.deleteIfExists(file.toPath())
            }
            // A cancelled build retains complete=0, so process restart always rebuilds it.
            throw failure
        } finally { database?.close() }
    }

    fun queryFresh(context: Context, ids: List<Long>): Map<Long, Row> {
        require(ids.size <= CHUNK_SIZE && ids.all { it > 0 })
        if (ids.isEmpty()) return emptyMap()
        return queryRows(ids) { context.getSystemService(DownloadManager::class.java)
            .query(DownloadManager.Query().setFilterById(*ids.distinct().toLongArray())) }
    }
    internal fun queryRows(ids: List<Long>, query: () -> Cursor?): Map<Long, Row> {
        require(ids.size <= CHUNK_SIZE && ids.all { it > 0 })
        if (ids.isEmpty()) return emptyMap()
        val wanted = ids.toHashSet()
        val found = linkedMapOf<Long, Row>()
        val cursor = query() ?: throw IOException("Android download status is unavailable")
        cursor.use {
            val columns = Columns(cursor)
            var read = 0
            while (cursor.moveToNext()) {
                if (++read > CHUNK_SIZE) throw IOException("Android returned an oversized download batch")
                val row = readRow(cursor, columns, includeLabels = true)
                if (row.id in wanted) found[row.id] = row
            }
        }
        return found
    }
    private fun active(checkActive: () -> Boolean) {
        if (!checkActive() || Thread.currentThread().isInterrupted) throw CancellationException("Download repair was stopped")
    }
    private class Columns(cursor: Cursor) {
        val id = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
        val status = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
        val local = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
        val done = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
        val total = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
        val modified = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_LAST_MODIFIED_TIMESTAMP)
        val source = cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
        val mediaType = cursor.getColumnIndex(DownloadManager.COLUMN_MEDIA_TYPE)
        val title = cursor.getColumnIndex(DownloadManager.COLUMN_TITLE)
        val description = cursor.getColumnIndex(DownloadManager.COLUMN_DESCRIPTION)
    }
    private fun readRow(cursor: Cursor, columns: Columns, includeLabels: Boolean = false): Row {
        fun text(index: Int): String? = cursor.getString(index)?.also { if (it.length > MAX_TEXT) throw IOException("Android download metadata is too large") }
        val reported = cursor.getInt(columns.status)
        val status = if (reported == DownloadManager.STATUS_SUCCESSFUL && columns.mediaType >= 0 &&
            BrinkDownloadRedirects.isErrorPage(cursor.getString(columns.mediaType))) DownloadManager.STATUS_FAILED else reported
        return Row(cursor.getLong(columns.id), status, text(columns.local), cursor.getLong(columns.done).coerceAtLeast(0),
            cursor.getLong(columns.total), cursor.getLong(columns.modified).coerceAtLeast(0), isActive(status), text(columns.source),
            if (includeLabels && columns.title >= 0) cursor.getString(columns.title)?.takeIf { it.length <= MAX_TEXT } else null,
            if (includeLabels && columns.description >= 0) cursor.getString(columns.description)?.takeIf { it.length <= MAX_TEXT } else null)
    }
    private fun isActive(status: Int) = status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_RUNNING || status == DownloadManager.STATUS_PAUSED
    private fun candidatePath(roots: List<Pair<File, File>>, uri: String): String? {
        val parsed = Uri.parse(uri)
        if (parsed.scheme != "file" || !parsed.authority.isNullOrEmpty() || parsed.query != null || parsed.fragment != null) return null
        val path = parsed.path ?: return null
        val file = File(path)
        val parent = file.parentFile ?: return null
        if (!file.isAbsolute || !audioName.matches(file.name) || file.toPath().normalize().toString() != file.path) return null
        // Platform roots can contain /sdcard or /var aliases. Trust only that supplied root
        // and its canonical spelling; never accept another symlink directory or leaf file.
        val (_, canonical) = roots.firstOrNull { (raw, canonical) -> parent.absoluteFile == raw || parent.absoluteFile == canonical } ?: return null
        val expected = File(canonical, file.name)
        if (Files.isSymbolicLink(file.toPath()) || file.canonicalPath != expected.absolutePath) return null
        return expected.absolutePath
    }
    private fun insert(database: SQLiteDatabase, path: String, row: Row) {
        val existing = database.rawQuery("SELECT path,id,status,local_uri,done,total,modified,active,source_uri FROM entries WHERE path=?", arrayOf(path)).use {
            if (it.moveToFirst()) storedRow(it) else null
        }
        val selected = if (existing == null || row.modified > existing.modified || row.modified == existing.modified && row.id > existing.id) row else existing
        val values = ContentValues().apply {
            put("path", path); put("id", selected.id); put("status", selected.status); put("local_uri", selected.localUri)
            put("done", selected.done); put("total", selected.total); put("modified", selected.modified)
            put("active", if (row.hasActive || existing?.hasActive == true) 1 else 0); put("source_uri", selected.sourceUri)
        }
        check(database.insertWithOnConflict("entries", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L) { "Repair inventory could not be saved" }
    }
    private fun storedRow(cursor: Cursor) = Row(cursor.getLong(1), cursor.getInt(2), cursor.getString(3), cursor.getLong(4),
        cursor.getLong(5), cursor.getLong(6), cursor.getInt(7) != 0, cursor.getString(8))
    private fun rejectLink(file: File) {
        if (Files.isSymbolicLink(file.toPath())) throw IOException("Repair cache path is not safe")
    }
    private fun cacheDirectory(context: Context): File {
        val directory = File(context.cacheDir.canonicalFile, DIRECTORY)
        rejectLink(directory)
        if ((!directory.exists() && !directory.mkdir()) || !directory.isDirectory || directory.absoluteFile != directory.canonicalFile)
            throw IOException("Repair cache is unavailable")
        return directory
    }
    /** Cleanup has bounded work and never removes an inventory held by a live reader. */
    private fun cleanOrphans(directory: File, selected: File) {
        var checked = 0
        Files.newDirectoryStream(directory.toPath()).use { paths ->
            for (path in paths) {
                if (++checked > 64) break
                val file = path.toFile()
                if (file == selected || handles.containsKey(file.absolutePath)) continue
                if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.isSymbolicLink(path)) Files.deleteIfExists(path)
            }
        }
    }
    private fun cacheBytes(directory: File, excluded: File?): Long {
        var bytes = 0L; var count = 0
        Files.newDirectoryStream(directory.toPath()).use { paths ->
            for (path in paths) {
                if (++count > 128) throw IOException("Repair cache contains too many files")
                if (path.toFile() != excluded) bytes += Files.size(path).coerceAtLeast(0)
                if (bytes > MAX_CACHE_BYTES) return bytes
            }
        }
        return bytes
    }
}
