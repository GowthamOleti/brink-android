package club.cred.brink

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.io.OutputStream

/** Private immutable source file plus separately validated catalog rows. Never a whole-catalog DOM. */
internal class BrinkPreparedBackup private constructor(val file: File, private val directory: File,
    private val staged: SQLiteDatabase, val metadata: JSONObject, val preview: RestorePreview, val checksum: String) : Closeable {
    val bytes: Long get() = file.length()
    fun verify() { brinkCheck(file.length() > 0 && BrinkBackupJson.md5(file) == checksum, R.string.brink_ui2_backup_prepared_changed) }

    /** The gzip copy Brink uploads to Google Drive; built once and deleted with this backup. */
    data class Compressed(val file: File, val bytes: Long, val checksum: String)
    @Volatile private var compressedCopy: Compressed? = null

    fun compressed(checkActive: () -> Unit = {}): Compressed = synchronized(this) {
        compressedCopy?.takeIf { it.file.length() == it.bytes }?.let { return it }
        val target = File(directory, "library.json.gz")
        try {
            belowUi {
                val bytes = BrinkBackupJson.gzip(file, target, checkActive = checkActive)
                Compressed(target, bytes, BrinkBackupJson.md5(target)).also { compressedCopy = it }
            }
        } catch (failure: Throwable) { target.delete(); throw failure }
    }
    fun copyTo(output: OutputStream) { file.inputStream().use { BrinkBackupJson.copy(it, output) } }
    fun containsShow(id: String): Boolean = exists("shows", id)
    fun containsEpisode(id: String): Boolean = exists("episodes", id)
    private fun exists(table: String, id: String): Boolean = staged.rawQuery("SELECT 1 FROM $table WHERE id = ? LIMIT 1", arrayOf(id)).use { it.moveToFirst() }

    fun showIds(): Sequence<String> = sequence {
        staged.rawQuery("SELECT id FROM shows ORDER BY slot", null).use { cursor ->
            while (cursor.moveToNext()) yield(cursor.getString(0))
        }
    }

    fun episodeIds(show: String): Sequence<String> = sequence {
        staged.rawQuery("SELECT episodes.id FROM episodes JOIN shows USING(slot) WHERE shows.id = ? ORDER BY ordinal", arrayOf(show)).use { cursor ->
            while (cursor.moveToNext()) yield(cursor.getString(0))
        }
    }

    fun show(id: String): JSONObject? = readRecord(staged, "shows", "id", id)?.let(::JSONObject)
    fun episode(id: String): JSONObject? = readRecord(staged, "episodes", "id", id)?.let(::JSONObject)

    fun cloudAudio(): Sequence<BrinkCloudAudio.Reference> = sequence {
        staged.rawQuery("SELECT episodes.id FROM episodes JOIN shows USING(slot) WHERE shows.id = 'local-files' ORDER BY ordinal", null).use { rows ->
            while (rows.moveToNext()) {
                val row = JSONObject(checkNotNull(readRecord(staged, "episodes", "id", rows.getString(0))))
                if (row.has(BrinkCloudAudio.FIELD)) yield(BrinkCloudAudio.reference(row))
            }
        }
    }

    fun audioStaging(reference: BrinkCloudAudio.Reference): File = File(directory, reference.fileName)

    /** Called inside the active library's restore transaction. The old local-audio rows remain
     * readable until CatalogStore publishes the new manifest at the end of replace(). */
    fun replaceCatalog(context: Context) {
        BrinkCatalogStore.replace(context) { writer ->
            staged.rawQuery("SELECT slot FROM shows ORDER BY slot", null).use { rows ->
                while (rows.moveToNext()) {
                    val slot = rows.getLong(0).toString()
                    val header = JSONObject(checkNotNull(readRecord(staged, "shows", "slot", slot)))
                    // A show this phone already saves keeps its slot: unchanged rows then compare equal and are not
                    // rewritten or swept, and episode notes the portable copy left out are kept. Files reads its old
                    // rows back below, so it always moves to a new slot.
                    val savedSlot = header.getString("id").takeIf { it != "local-files" }
                        ?.let { BrinkCatalogStore.savedSlot(context, it) }
                    val showId = header.getString("id")
                    // Read before this show's ID pages are rewritten below.
                    val savedIds = if (savedSlot == null) emptyList() else BrinkCatalogStore.episodeIds(context, showId).toList()
                    val version = savedSlot?.let { BrinkCatalogStore.savedIdVersion(context, showId) }
                    if (savedSlot != null && version != null && unchangedShow(context, slot, savedSlot, version, showId, savedIds)) {
                        // Nothing this document says about the show differs from what this phone saved: keep its rows,
                        // previews and index as they are. Only a changed header is written.
                        writer.keepShow(showId, BrinkCatalogCodec.header(BrinkCatalogCodec.show(header, emptyList())))
                    } else {
                        val written = HashSet<String>()
                        val show = writer.beginShow(savedSlot)
                        staged.rawQuery("SELECT id FROM episodes WHERE slot = ? ORDER BY ordinal", arrayOf(slot)).use { entries ->
                            while (entries.moveToNext()) {
                                var row = JSONObject(checkNotNull(readRecord(staged, "episodes", "id", entries.getString(0))))
                                if (row.has(BrinkCloudAudio.FIELD)) {
                                    val reference = BrinkCloudAudio.reference(row)
                                    reference.install(context, audioStaging(reference), row)
                                }
                                if (savedSlot != null) row = BrinkCatalogStore.withSavedText(context, savedSlot, row)
                                show.episode(row)
                                written += row.getString("id")
                            }
                        }
                        // Episode rows are feed data each phone fetches for itself. A document from another phone, or an
                        // older backup, lists only what was saved there; keep this phone's other rows for the same show
                        // instead of dropping them until a full refresh. A copy that another show in this document owns
                        // (the same feed followed twice) stays, but its index stays with that show.
                        for (id in savedIds) {
                            if (id in written) continue
                            val indexed = BrinkCatalogStore.indexedShow(context, id)
                            show.keepSavedEpisode(id, ownsIndex = indexed == null || indexed == showId || !containsShow(indexed))
                        }
                        if (header.getString("id") == "local-files" && BrinkCatalogStore.containsShow(context, "local-files")) {
                            BrinkCatalogStore.forEachEpisode(context, "local-files") {
                                if (!containsEpisode(it.getString("id"))) show.episode(it)
                            }
                        }
                        show.finish(header)
                    }
                }
            }
            if (!containsShow("local-files") && BrinkCatalogStore.containsShow(context, "local-files")) {
                val local = writer.beginShow()
                BrinkCatalogStore.forEachEpisode(context, "local-files") { local.episode(it) }
                local.finish(BrinkCatalogStore.header(context, "local-files"))
            }
        }
    }
    /**
     * True when writing staged show [slot] in place would leave the saved show exactly as it is: the same episode list
     * in the same order (so the same ID version), every row equal once left-out text is filled from the saved row, and
     * every index already naming this show, as the full rewrite below would leave it.
     */
    private fun unchangedShow(context: Context, slot: String, savedSlot: String, version: String, showId: String,
        savedIds: List<String>): Boolean {
        var at = 0
        staged.rawQuery("SELECT id FROM episodes WHERE slot = ? ORDER BY ordinal", arrayOf(slot)).use { entries ->
            while (entries.moveToNext()) {
                val id = entries.getString(0)
                if (at >= savedIds.size || savedIds[at] != id) return false
                at++
                val row = JSONObject(checkNotNull(readRecord(staged, "episodes", "id", id)))
                if (row.has(BrinkCloudAudio.FIELD) || !BrinkCatalogStore.matchesSaved(context, savedSlot, row)) return false
                if (!BrinkCatalogStore.indexMatches(context, id, showId, savedSlot, version)) return false
            }
        }
        // Rows the document leaves out are kept either way; the rewrite would only move an index whose owner is gone.
        for (i in at until savedIds.size) {
            val id = savedIds[i]
            val owner = BrinkCatalogStore.indexedShow(context, id)
            if (owner == showId) { if (!BrinkCatalogStore.indexMatches(context, id, showId, savedSlot, version)) return false }
            else if (owner == null || !containsShow(owner)) return false
        }
        return true
    }

    override fun close() {
        try { runCatching { staged.close() }; directory.deleteRecursively() }
        finally { activeDirectories.remove(directory.absolutePath) }
    }

    companion object {
        private val processOwner = java.util.UUID.randomUUID().toString()
        private val activeDirectories = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        private val workspaceLock = Any()
        private val workspaceName = Regex("prepared-backup-[a-f0-9-]{36}")
        private fun workspace(context: Context): File = synchronized(workspaceLock) {
            // A process-local lease protects live previews/exports. A different random owner
            // identifies artifacts from a dead process even when Android later reuses its PID.
            // Bound each sweep; only this helper's private cache namespace is eligible.
            context.cacheDir.listFiles().orEmpty().asSequence()
                .filter { it.isDirectory && workspaceName.matches(it.name) && it.absolutePath !in activeDirectories }
                .filter { runCatching { File(it, ".owner").readText() }.getOrNull() != processOwner }
                .take(8).forEach { it.deleteRecursively() }
            val directory = File(context.cacheDir, "prepared-backup-${java.util.UUID.randomUUID()}")
            check(directory.mkdirs())
            activeDirectories.add(directory.absolutePath)
            try { File(directory, ".owner").writeText(processOwner) }
            catch (failure: Throwable) { activeDirectories.remove(directory.absolutePath); directory.deleteRecursively(); throw failure }
            directory
        }
        fun fromInput(context: Context, input: InputStream, cloudAudio: Boolean = false, checkActive: () -> Unit = {}): BrinkPreparedBackup = create(context, checkActive, cloudAudio) { output ->
            BrinkBackupJson.copy(BrinkBackupJson.decoded(input), output, checkActive = checkActive)
        }
        /**
         * Staging a library copy (a download, a merge, a snapshot to upload) is background work that can take a minute on
         * a large library. It runs below the UI thread and renderer so scrolling stays smooth meanwhile; the calling
         * thread's priority is restored afterwards. A restore's apply step holds the storage lock and is not lowered.
         */
        internal inline fun <T> belowUi(block: () -> T): T {
            val thread = android.os.Process.myTid()
            // Never lower the UI thread itself.
            val previous = if (android.os.Looper.getMainLooper().isCurrentThread) null
                else runCatching { android.os.Process.getThreadPriority(thread) }.getOrNull()
            if (previous != null && previous < android.os.Process.THREAD_PRIORITY_BACKGROUND)
                runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            try { return block() }
            finally { if (previous != null) runCatching { android.os.Process.setThreadPriority(previous) } }
        }
        fun create(context: Context, checkActive: () -> Unit = {}, cloudAudio: Boolean = false, write: (OutputStream) -> Unit): BrinkPreparedBackup =
            belowUi { stage(context, checkActive, cloudAudio, write) }
        private fun stage(context: Context, checkActive: () -> Unit, cloudAudio: Boolean, write: (OutputStream) -> Unit): BrinkPreparedBackup {
            val directory = workspace(context)
            val file = File(directory, "library.json")
            var database: SQLiteDatabase? = null
            try {
                BrinkBackupJson.SpaceGuardOutputStream(file.outputStream(), directory).buffered().use(write)
                brinkRequire(file.length() > 0, R.string.brink_ui2_backup_selected_empty)
                val staged = SQLiteDatabase.openOrCreateDatabase(File(directory, "catalog.db"), null)
                database = staged
                staged.execSQL("CREATE TABLE shows (slot INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, payload TEXT NOT NULL)")
                staged.execSQL("CREATE TABLE episodes (id TEXT PRIMARY KEY NOT NULL, slot INTEGER NOT NULL, ordinal INTEGER NOT NULL, payload TEXT NOT NULL)")
                staged.execSQL("CREATE INDEX episode_show ON episodes(slot, ordinal)")
                val metadata = JSONObject()
                val audioDirectory = File(context.filesDir, "audio")
                var shows = 0; var episodeCount = 0
                staged.beginTransaction()
                try {
                    file.inputStream().use { input -> BrinkBackupJson.reader(input).use { reader ->
                        reader.beginObject()
                        val seen = HashSet<String>()
                        var metadataBudget = BrinkBackupJson.MAX_METADATA_CHARS
                        while (reader.hasNext()) {
                            checkActive()
                            val key = reader.nextName()
                            require(seen.size < 256) { "Backup has too many top-level fields" }
                            require(seen.add(key)) { "Backup contains duplicate top-level fields" }
                            if (key != "catalog") {
                                metadataBudget -= key.length
                                brinkRequire(metadataBudget >= 0, R.string.brink_ui2_backup_preferences_too_large)
                                val budget = BrinkBackupJson.Budget(minOf(BrinkBackupJson.MAX_ENTITY_CHARS, metadataBudget))
                                val before = budget.remaining
                                metadata.put(key, BrinkBackupJson.readValue(reader, budget))
                                metadataBudget -= before - budget.remaining
                                brinkRequire(metadataBudget >= 0, R.string.brink_ui2_backup_preferences_too_large)
                                continue
                            }
                            reader.beginArray()
                            while (reader.hasNext()) {
                                checkActive()
                                require(++shows <= 10_000) { "Backup has too many shows" }
                                val header = JSONObject(); val fields = HashSet<String>(); var count = 0
                                val headerBudget = BrinkBackupJson.Budget()
                                // Brink writes a show's ID before its episodes, so each row is checked as it streams in. A
                                // document that lists episodes first is checked from the staged rows once the ID is known.
                                var checkedInline = false
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    val name = reader.nextName()
                                    require(fields.size < 128) { "Backup show has too many fields" }
                                    headerBudget.take(name.length)
                                    require(fields.add(name)) { "Backup contains duplicate show fields" }
                                    if (name != "episodes") { header.put(name, BrinkBackupJson.readValue(reader, headerBudget)); continue }
                                    val showId = header.opt("id") as? String
                                    checkedInline = showId != null
                                    reader.beginArray()
                                    while (reader.hasNext()) {
                                        checkActive()
                                        require(++count <= 100_000) { "A backup show has too many episodes" }
                                        val episode = BrinkBackupJson.readValue(reader) as? JSONObject ?: error("Backup episode must be an object")
                                        val id = episode.opt("id") as? String ?: error("Backup episode ID is missing")
                                        require(id.isNotBlank() && id.length <= 4096) { "Backup episode ID is invalid" }
                                        if (showId != null) BrinkBackup.validateEpisode(episode, showId, audioDirectory, cloudAudio)
                                        val values = ContentValues().apply {
                                            put("id", id); put("slot", shows); put("ordinal", count); put("payload", BrinkBackupJson.record(episode))
                                        }
                                        check(staged.insertWithOnConflict("episodes", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) { "Backup contains duplicate episode IDs" }
                                        episodeCount++
                                    }
                                    reader.endArray()
                                }
                                reader.endObject()
                                require("episodes" in fields) { "Backup show has no episode list" }
                                BrinkBackup.validateCatalogRow(header, null, audioDirectory)
                                val values = ContentValues().apply { put("slot", shows); put("id", header.getString("id")); put("payload", BrinkBackupJson.record(header)) }
                                check(staged.insertWithOnConflict("shows", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) { "Backup contains duplicate show IDs" }
                                if (!checkedInline) staged.rawQuery("SELECT id FROM episodes WHERE slot = ? ORDER BY ordinal", arrayOf(shows.toString())).use { rows ->
                                    while (rows.moveToNext()) BrinkBackup.validateEpisode(JSONObject(checkNotNull(readRecord(staged, "episodes", "id", rows.getString(0)))),
                                        header.getString("id"), audioDirectory, cloudAudio)
                                }
                            }
                            reader.endArray()
                        }
                        reader.endObject()
                        require(reader.peek() == JsonToken.END_DOCUMENT) { "Backup contains trailing JSON data" }
                        brinkRequire("catalog" in seen, R.string.brink_ui2_backup_catalog_missing)
                    } }
                    metadata.put("catalog", JSONArray())
                    fun exists(table: String, id: String) = staged.rawQuery("SELECT 1 FROM $table WHERE id = ? LIMIT 1", arrayOf(id)).use { it.moveToFirst() }
                    BrinkBackup.validateDocument(metadata, File(context.filesDir, "audio"), { exists("shows", it) }, { exists("episodes", it) })
                    BrinkExtrasBackup.validate(metadata.optJSONObject("extras") ?: JSONObject())
                    metadata.remove("catalog")
                    staged.setTransactionSuccessful()
                } finally { staged.endTransaction() }
                return BrinkPreparedBackup(file, directory, staged, metadata,
                    // Smart playlists are kept apart from saved ones; the summary counted only the saved ones.
                    RestorePreview(shows, episodeCount, metadata.getJSONArray("bookmarks").length(),
                        metadata.getJSONArray("playlists").length() + (metadata.optJSONArray("smartPlaylists")?.length() ?: 0), metadata.optLong("createdAt"),
                        followed = metadata.optJSONArray("followed")?.length() ?: -1),
                    BrinkBackupJson.md5(file))
            } catch (failure: Throwable) {
                runCatching { database?.close() }; directory.deleteRecursively(); activeDirectories.remove(directory.absolutePath); throw failure
            }
        }

        /** One query for the usual row; a row past one chunk is read in bounded pieces to stay inside the CursorWindow. */
        private fun readRecord(database: SQLiteDatabase, table: String, key: String, value: String): String? {
            val (size, first) = database.rawQuery("SELECT length(payload), substr(payload, 1, 100000) FROM $table WHERE $key = ?", arrayOf(value)).use {
                if (!it.moveToFirst()) return null
                it.getInt(0) to it.getString(1)
            }
            if (size <= 100000) return first
            val text = StringBuilder(minOf(size, BrinkBackupJson.MAX_ENTITY_CHARS)).append(first)
            var offset = 100001
            while (offset <= size) {
                database.rawQuery("SELECT substr(payload, ?, 100000) FROM $table WHERE $key = ?", arrayOf(offset.toString(), value)).use {
                    check(it.moveToFirst()); text.append(it.getString(0))
                }
                offset += 100000
            }
            return text.toString()
        }
    }
}
