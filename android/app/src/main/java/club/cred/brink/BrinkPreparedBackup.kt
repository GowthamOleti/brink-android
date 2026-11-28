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
    fun verify() { check(file.length() in 1..BrinkBackupJson.MAX_PREPARED_BYTES.toLong() && BrinkBackupJson.md5(file) == checksum) { "The prepared backup changed. Select it again before restoring." } }

    /** The gzip copy Brink uploads to Google Drive; built once and deleted with this backup. */
    data class Compressed(val file: File, val bytes: Long, val checksum: String)
    @Volatile private var compressedCopy: Compressed? = null

    fun compressed(checkActive: () -> Unit = {}): Compressed = synchronized(this) {
        compressedCopy?.takeIf { it.file.length() == it.bytes }?.let { return it }
        val target = File(directory, "library.json.gz")
        try {
            val bytes = BrinkBackupJson.gzip(file, target, checkActive = checkActive)
            Compressed(target, bytes, BrinkBackupJson.md5(target)).also { compressedCopy = it }
        } catch (failure: IllegalArgumentException) {
            target.delete()
            throw IllegalArgumentException("Even compressed, your library is over the 20 MiB Google Drive backup limit. " +
                "Your saved library has not changed.", failure)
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

    fun show(id: String): JSONObject? = if (containsShow(id)) JSONObject(readRecord(staged, "shows", "id", id)) else null
    fun episode(id: String): JSONObject? = if (containsEpisode(id)) JSONObject(readRecord(staged, "episodes", "id", id)) else null

    fun cloudAudio(): Sequence<BrinkCloudAudio.Reference> = sequence {
        staged.rawQuery("SELECT episodes.id FROM episodes JOIN shows USING(slot) WHERE shows.id = 'local-files' ORDER BY ordinal", null).use { rows ->
            while (rows.moveToNext()) {
                val row = JSONObject(readRecord(staged, "episodes", "id", rows.getString(0)))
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
                    val show = writer.beginShow()
                    staged.rawQuery("SELECT id FROM episodes WHERE slot = ? ORDER BY ordinal", arrayOf(slot)).use { entries ->
                        while (entries.moveToNext()) {
                            val row = JSONObject(readRecord(staged, "episodes", "id", entries.getString(0)))
                            if (row.has(BrinkCloudAudio.FIELD)) {
                                val reference = BrinkCloudAudio.reference(row)
                                reference.install(context, audioStaging(reference), row)
                            }
                            show.episode(row)
                        }
                    }
                    val header = JSONObject(readRecord(staged, "shows", "slot", slot))
                    if (header.getString("id") == "local-files" && BrinkCatalogStore.containsShow(context, "local-files")) {
                        BrinkCatalogStore.forEachEpisode(context, "local-files") {
                            if (!containsEpisode(it.getString("id"))) show.episode(it)
                        }
                    }
                    show.finish(header)
                }
            }
            if (!containsShow("local-files") && BrinkCatalogStore.containsShow(context, "local-files")) {
                val local = writer.beginShow()
                BrinkCatalogStore.forEachEpisode(context, "local-files") { local.episode(it) }
                local.finish(BrinkCatalogStore.header(context, "local-files"))
            }
        }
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
        fun create(context: Context, checkActive: () -> Unit = {}, cloudAudio: Boolean = false, write: (OutputStream) -> Unit): BrinkPreparedBackup {
            val directory = workspace(context)
            val file = File(directory, "library.json")
            var database: SQLiteDatabase? = null
            try {
                BrinkBackupJson.ByteLimitOutputStream(file.outputStream()).buffered().use(write)
                require(file.length() > 0) { "The selected backup is empty" }
                val staged = SQLiteDatabase.openOrCreateDatabase(File(directory, "catalog.db"), null)
                database = staged
                staged.execSQL("CREATE TABLE shows (slot INTEGER PRIMARY KEY, id TEXT UNIQUE NOT NULL, payload TEXT NOT NULL)")
                staged.execSQL("CREATE TABLE episodes (id TEXT PRIMARY KEY NOT NULL, slot INTEGER NOT NULL, ordinal INTEGER NOT NULL, payload TEXT NOT NULL)")
                staged.execSQL("CREATE INDEX episode_show ON episodes(slot, ordinal)")
                val metadata = JSONObject()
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
                                require(metadataBudget >= 0) { "Backup preferences are too large to restore safely" }
                                val budget = BrinkBackupJson.Budget(minOf(BrinkBackupJson.MAX_ENTITY_CHARS, metadataBudget))
                                val before = budget.remaining
                                metadata.put(key, BrinkBackupJson.readValue(reader, budget))
                                metadataBudget -= before - budget.remaining
                                require(metadataBudget >= 0) { "Backup preferences are too large to restore safely" }
                                continue
                            }
                            reader.beginArray()
                            while (reader.hasNext()) {
                                checkActive()
                                require(++shows <= 10_000) { "Backup has too many shows" }
                                val header = JSONObject(); val fields = HashSet<String>(); var count = 0
                                val headerBudget = BrinkBackupJson.Budget()
                                reader.beginObject()
                                while (reader.hasNext()) {
                                    val name = reader.nextName()
                                    require(fields.size < 128) { "Backup show has too many fields" }
                                    headerBudget.take(name.length)
                                    require(fields.add(name)) { "Backup contains duplicate show fields" }
                                    if (name != "episodes") { header.put(name, BrinkBackupJson.readValue(reader, headerBudget)); continue }
                                    reader.beginArray()
                                    while (reader.hasNext()) {
                                        checkActive()
                                        require(++count <= 100_000) { "A backup show has too many episodes" }
                                        val episode = BrinkBackupJson.readValue(reader) as? JSONObject ?: error("Backup episode must be an object")
                                        val id = episode.opt("id") as? String ?: error("Backup episode ID is missing")
                                        require(id.isNotBlank() && id.length <= 4096) { "Backup episode ID is invalid" }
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
                                BrinkBackup.validateCatalogRow(header, null, File(context.filesDir, "audio"))
                                val values = ContentValues().apply { put("slot", shows); put("id", header.getString("id")); put("payload", BrinkBackupJson.record(header)) }
                                check(staged.insertWithOnConflict("shows", null, values, SQLiteDatabase.CONFLICT_IGNORE) != -1L) { "Backup contains duplicate show IDs" }
                                staged.rawQuery("SELECT id FROM episodes WHERE slot = ? ORDER BY ordinal", arrayOf(shows.toString())).use { rows ->
                                    while (rows.moveToNext()) BrinkBackup.validateCatalogRow(header,
                                        JSONObject(readRecord(staged, "episodes", "id", rows.getString(0))), File(context.filesDir, "audio"), cloudAudio)
                                }
                            }
                            reader.endArray()
                        }
                        reader.endObject()
                        require(reader.peek() == JsonToken.END_DOCUMENT) { "Backup contains trailing JSON data" }
                        require("catalog" in seen) { "Backup catalog is missing" }
                    } }
                    metadata.put("catalog", JSONArray())
                    fun exists(table: String, id: String) = staged.rawQuery("SELECT 1 FROM $table WHERE id = ? LIMIT 1", arrayOf(id)).use { it.moveToFirst() }
                    BrinkBackup.validateDocument(metadata, File(context.filesDir, "audio"), { exists("shows", it) }, { exists("episodes", it) })
                    BrinkExtrasBackup.validate(metadata.optJSONObject("extras") ?: JSONObject())
                    metadata.remove("catalog")
                    staged.setTransactionSuccessful()
                } finally { staged.endTransaction() }
                return BrinkPreparedBackup(file, directory, staged, metadata,
                    RestorePreview(shows, episodeCount, metadata.getJSONArray("bookmarks").length(), metadata.getJSONArray("playlists").length(), metadata.optLong("createdAt")),
                    BrinkBackupJson.md5(file))
            } catch (failure: Throwable) {
                runCatching { database?.close() }; directory.deleteRecursively(); activeDirectories.remove(directory.absolutePath); throw failure
            }
        }

        private fun readRecord(database: SQLiteDatabase, table: String, key: String, value: String): String {
            val size = database.rawQuery("SELECT length(payload) FROM $table WHERE $key = ?", arrayOf(value)).use {
                check(it.moveToFirst()); it.getInt(0)
            }
            val text = StringBuilder(minOf(size, BrinkBackupJson.MAX_ENTITY_CHARS))
            var offset = 1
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
