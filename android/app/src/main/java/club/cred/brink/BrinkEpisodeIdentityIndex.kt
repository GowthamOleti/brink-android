package club.cred.brink

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.os.Looper
import java.io.Closeable
import java.io.File
import java.security.MessageDigest

/** Short-lived disk index of saved identities. No episode bodies or whole-show graph is retained. */
internal class BrinkEpisodeIdentityIndex private constructor(
    private val database: SQLiteDatabase, private val file: File, val original: Show,
    private val checkActive: () -> Unit, private val checkSource: () -> Unit,
    private val maxDiskBytes: Long, private val maxMetadataChars: Int,
) : Closeable {
    private var metadataChars = 0L
    private var closed = false
    private fun check() {
        check(!closed) { "Episode identity index is closed" }
        checkActive(); checkSource()
    }
    fun ensureCurrent() = check()
    private fun account(characters: Int) {
        metadataChars += characters
        require(metadataChars <= maxMetadataChars) { "Saved episode identity metadata is too large to refresh safely" }
    }
    private fun budget() {
        require(file.length() <= maxDiskBytes) { "Saved episode identity index exceeded its disk budget" }
        check()
    }
    private fun addId(id: String) {
        require(id.isNotBlank() && id.length <= 4096) { "Saved episode ID is invalid" }
        val row = ContentValues().apply {
            put("sort_key", sortKey(id)); put("digest_bytes", id.toByteArray(Charsets.UTF_8))
        }
        if (database.insertWithOnConflict("ids", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1L) account(id.length)
    }
    private fun addKey(kind: Int, key: String, ordinal: Long, id: String) {
        if (key.isBlank()) return
        require(key.length <= 20_000) { "Saved episode identity is too long" }
        val row = ContentValues().apply { put("kind", kind); put("identity_key", key); put("ordinal", ordinal); put("episode_id", id) }
        if (database.insertWithOnConflict("identities", null, row, SQLiteDatabase.CONFLICT_IGNORE) != -1L) account(key.length + id.length)
    }
    private data class Identity(val id: String, val audio: String, val guid: String)

    private fun append(page: List<Identity>, startOrdinal: Long) {
        require(page.size <= 128) { "Episode identities must be read in bounded pages" }
        check()
        database.beginTransaction()
        try {
            page.forEachIndexed { index, episode ->
                check()
                val ordinal = startOrdinal + index
                addId(episode.id)
                addKey(0, episode.audio, ordinal, episode.id)
                val upgraded = upgrade(episode.audio)
                if (upgraded != episode.audio) addKey(0, upgraded, ordinal, episode.id)
                addKey(1, episode.guid, ordinal, episode.id)
            }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        budget()
    }
    /** A global earliest match outranks any local-window match, whether by audio or GUID. */
    fun existingId(rawAudio: String, normalizedAudio: String, guid: String): String? {
        check()
        require(rawAudio.length <= 20_000 && normalizedAudio.length <= 20_000 && guid.length <= 20_000)
        val audio = listOf(rawAudio, normalizedAudio).filter { it.isNotBlank() }.distinct()
        val clauses = ArrayList<String>(); val args = ArrayList<String>()
        audio.forEach { clauses += "(kind = 0 AND identity_key = ?)"; args += it }
        if (guid.isNotBlank()) { clauses += "(kind = 1 AND identity_key = ?)"; args += guid }
        if (clauses.isEmpty()) return null
        return database.rawQuery("SELECT episode_id FROM identities WHERE ${clauses.joinToString(" OR ")} ORDER BY ordinal LIMIT 1", args.toTypedArray()).use {
            if (it.moveToFirst()) it.getString(0) else null
        }
    }
    fun fingerprint(): String {
        check()
        val digest = MessageDigest.getInstance("SHA-256")
        database.rawQuery("SELECT digest_bytes FROM ids ORDER BY sort_key", null).use { rows ->
            while (rows.moveToNext()) { check(); digest.update(rows.getBlob(0)); digest.update(0) }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    fun fingerprintIncluding(ids: Sequence<String>): String {
        check()
        var count = 0
        database.beginTransaction()
        try {
            ids.forEach { id -> check(); addId(id); if (++count % 128 == 0) budget() }
            database.setTransactionSuccessful()
        } finally { database.endTransaction() }
        budget()
        return fingerprint()
    }
    override fun close() {
        if (closed) return
        closed = true
        try { database.close() } finally { deleteFiles(file) }
    }

    companion object {
        private const val DISK_BYTES = 32L * 1024 * 1024
        private const val METADATA_CHARS = 8 * 1024 * 1024
        private val processOwner = java.util.UUID.randomUUID().toString()
        private val activeDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val workspaceLock = Any()
        private val workspaceName = Regex("brink-feed-identities-[a-f0-9-]{36}")
        private fun workspace(parent: File): File = synchronized(workspaceLock) {
            // Only this private namespace is eligible. Leases preserve concurrent refreshes;
            // a random owner distinguishes a prior process even when Android reuses its PID.
            parent.listFiles().orEmpty().asSequence()
                .filter { it.isDirectory && workspaceName.matches(it.name) && it.absolutePath !in activeDirectories }
                .filter { runCatching { File(it, ".owner").readText() }.getOrNull() != processOwner }
                .take(8).forEach { it.deleteRecursively() }
            val directory = File(parent, "brink-feed-identities-${java.util.UUID.randomUUID()}")
            check(directory.mkdirs())
            activeDirectories.add(directory.absolutePath)
            try { File(directory, ".owner").writeText(processOwner) }
            catch (failure: Throwable) {
                activeDirectories.remove(directory.absolutePath); directory.deleteRecursively(); throw failure
            }
            directory
        }
        private fun upgrade(value: String) = if (value.startsWith("http://")) "https://" + value.removePrefix("http://") else value
        private fun sortKey(id: String): ByteArray = ByteArray(id.length * 2).also { bytes ->
            id.forEachIndexed { index, char -> bytes[index * 2] = (char.code ushr 8).toByte(); bytes[index * 2 + 1] = char.code.toByte() }
        }
        private fun deleteFiles(file: File) {
            val directory = file.parentFile
            try {
                listOf("", "-journal", "-wal", "-shm").forEach { suffix -> File(file.path + suffix).delete() }
                if (directory != null && workspaceName.matches(directory.name)) directory.deleteRecursively()
            } finally { directory?.let { activeDirectories.remove(it.absolutePath) } }
        }
        fun buildSaved(context: Context, showId: String, includeRecent: Boolean = true,
            checkActive: () -> Unit = {}): BrinkEpisodeIdentityIndex {
            check(Looper.myLooper() != Looper.getMainLooper()) { "Episode identity indexing must run off main" }
            val app = context.applicationContext
            val epoch = BrinkStorage.restoreEpoch()
            val revision = BrinkStorage.playbackRevision().library
            fun current() {
                checkActive()
                check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && revision == BrinkStorage.playbackRevision().library) {
                    "The saved library changed during podcast refresh"
                }
            }
            current()
            val header = BrinkCatalogStore.header(app, showId)
            val recent = if (includeRecent) BrinkCatalogStore.showPreviewPage(app, showId, 0, 128).episodes else emptyList()
            current()
            val original = BrinkCatalogCodec.show(header, recent)
            val pages = BrinkCatalogStore.browseKeys(app, showId, ::current).map { Identity(it.id, it.audio, it.guid) }.chunked(128)
            return buildIdentities(app.cacheDir, original, pages, checkActive, ::current, DISK_BYTES, METADATA_CHARS)
        }
        internal fun build(directory: File, original: Show, pages: Sequence<List<Episode>>, checkActive: () -> Unit = {},
            checkSource: () -> Unit = {}, maxDiskBytes: Long = DISK_BYTES, maxMetadataChars: Int = METADATA_CHARS): BrinkEpisodeIdentityIndex =
            buildIdentities(directory, original, pages.map { page -> page.map {
                require(it.showId == original.id) { "Identity belongs to another podcast" }
                Identity(it.id, it.audio, it.guid)
            } }, checkActive, checkSource, maxDiskBytes, maxMetadataChars)

        private fun buildIdentities(directory: File, original: Show, pages: Sequence<List<Identity>>, checkActive: () -> Unit,
            checkSource: () -> Unit, maxDiskBytes: Long, maxMetadataChars: Int): BrinkEpisodeIdentityIndex {
            require(maxDiskBytes in 8192..DISK_BYTES && maxMetadataChars in 1..METADATA_CHARS)
            checkActive(); checkSource()
            val file = File(workspace(directory), "identities.db")
            var database: SQLiteDatabase? = null
            var index: BrinkEpisodeIdentityIndex? = null
            try {
                val opened = SQLiteDatabase.openOrCreateDatabase(file, null)
                database = opened
                listOf("page_size = 4096", "journal_mode = OFF", "synchronous = OFF", "temp_store = FILE",
                    "cache_size = -512", "max_page_count = ${maxDiskBytes / 4096}").forEach { pragma ->
                    opened.rawQuery("PRAGMA $pragma", null).use { it.moveToFirst() }
                }
                opened.execSQL("CREATE TABLE identities(kind INTEGER NOT NULL, identity_key TEXT NOT NULL, ordinal INTEGER NOT NULL, episode_id TEXT NOT NULL, PRIMARY KEY(kind, identity_key)) WITHOUT ROWID")
                opened.execSQL("CREATE TABLE ids(sort_key BLOB PRIMARY KEY NOT NULL, digest_bytes BLOB NOT NULL) WITHOUT ROWID")
                val built = BrinkEpisodeIdentityIndex(opened, file, original, checkActive, checkSource, maxDiskBytes, maxMetadataChars)
                index = built
                var ordinal = 0L
                pages.forEach { page -> built.append(page, ordinal); ordinal += page.size }
                built.ensureCurrent()
                return built
            } catch (failure: Throwable) {
                if (index != null) index.close() else try { database?.close() } finally { deleteFiles(file) }
                throw failure
            }
        }
    }
}
