package club.cred.brink

import android.content.Context
import android.net.Uri
import java.io.File
import java.net.URI
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Immutable private Drive blobs shared by every backup version that references the same bytes. */
internal object BrinkCloudAudio {
    const val FIELD = "brinkDriveAudio"
    const val SCHEME = "brink-drive-audio"
    const val MAX_FILE_BYTES = 2L * 1024 * 1024 * 1024
    private val driveId = Regex("[A-Za-z0-9_-]{1,256}")
    private val hash = Regex("[a-f0-9]{64}")

    data class Reference(val episodeId: String, val driveId: String, val bytes: Long, val sha256: String) {
        val fileName: String get() = "${episodeId.removePrefix("file-")}-$sha256.audio"
        fun target(context: Context): File = File(File(context.filesDir, "audio").canonicalFile, fileName)

        fun portable(episode: JSONObject): JSONObject = episode
            .put("audio", "$SCHEME:$sha256")
            .put(FIELD, JSONObject().put("id", driveId).put("bytes", bytes).put("sha256", sha256))
            .apply { remove("artworkUrl") } // Imported cover art may be an installation-specific file URI.

        fun install(context: Context, staged: File, episode: JSONObject) {
            val destination = target(context)
            check(destination.canonicalFile == destination.absoluteFile) { "Invalid imported audio destination" }
            if (staged.isFile) {
                check(staged.length() == bytes) { "Imported audio is incomplete" }
                if (!destination.exists()) {
                    check(destination.parentFile?.let { it.isDirectory || it.mkdirs() } == true)
                    check(staged.renameTo(destination)) { "Could not save imported audio on this phone" }
                    BrinkStorage.onRollback { if (!destination.renameTo(staged)) destination.delete() }
                }
            }
            check(destination.isFile && destination.length() == bytes) { "Restore the imported audio before applying this backup" }
            episode.put("audio", Uri.fromFile(destination).toString()).remove(FIELD)
            BrinkDriveBackup.prefs(context).getString("account", null)?.let { email ->
                BrinkStorage.saveCloudAudio(context, email, destination, this)
            }
        }
    }

    fun reference(episode: JSONObject): Reference {
        val id = episode.getString("id")
        val uuid = id.removePrefix("file-")
        require(id.startsWith("file-") && runCatching { UUID.fromString(uuid).toString() }.getOrNull() == uuid)
        val metadata = episode.getJSONObject(FIELD)
        val cloudId = metadata.getString("id")
        val bytes = metadata.getLong("bytes")
        val sha256 = metadata.getString("sha256")
        require(driveId.matches(cloudId) && bytes in 1..MAX_FILE_BYTES && hash.matches(sha256) &&
            episode.getString("audio") == "$SCHEME:$sha256") { "Invalid imported audio backup reference" }
        return Reference(id, cloudId, bytes, sha256)
    }

    /** Take only paths and IDs from the catalog. Hash and transfer one file at a time off main. */
    suspend fun references(context: Context, drive: BrinkDriveClient, uploadNew: Boolean): Map<String, Reference> = withContext(Dispatchers.IO) {
        val prefs = BrinkDriveBackup.prefs(context)
        val email = checkNotNull(prefs.getString("account", null))
        fun uploadsAllowed(): Boolean = email.equals(prefs.getString("account", null), ignoreCase = true) &&
            prefs.getBoolean("importedAudio", false)
        val coroutine = currentCoroutineContext()
        val files = BrinkPersistenceExecutor.submit {
            BrinkStorage.transaction(context) {
                if (!BrinkCatalogStore.containsShow(context, "local-files")) return@transaction emptyList()
                val root = File(context.filesDir, "audio").canonicalFile
                buildList {
                    BrinkCatalogStore.forEachEpisode(context, "local-files") { row ->
                        val file = File(URI(row.getString("audio"))).canonicalFile
                        check(file.parentFile == root) { "An imported audio file has an invalid path" }
                        if (uploadNew) check(file.isFile) { "An imported audio file is missing" }
                        if (file.isFile) add(row.getString("id") to file)
                    }
                }
            }
        }.get()
        buildMap {
            for ((id, file) in files) {
                coroutine.ensureActive()
                val known = BrinkStorage.cloudAudio(context, email, id, file)
                if (known != null && drive.audioExists(known)) {
                    put(id, known)
                } else if (uploadNew && uploadsAllowed()) {
                    val modified = file.lastModified()
                    val uploaded = drive.uploadAudio(id, file, ::uploadsAllowed)
                    check(file.isFile && file.lastModified() == modified && file.length() == uploaded.bytes) {
                        "Imported audio changed during backup"
                    }
                    BrinkStorage.saveCloudAudio(context, email, file, uploaded)
                    put(id, uploaded)
                } else if (known != null) {
                    error("A previously backed up audio file is missing in Drive. Enable audio backups to repair it.")
                }
            }
        }
    }

    suspend fun download(context: Context, drive: BrinkDriveClient, prepared: BrinkPreparedBackup) = withContext(Dispatchers.IO) {
        val coroutine = currentCoroutineContext()
        for (audio in prepared.cloudAudio()) {
            coroutine.ensureActive()
            val target = audio.target(context)
            check(target.canonicalFile == target.absoluteFile) { "Invalid imported audio destination" }
            if (target.isFile) {
                check(target.length() == audio.bytes && BrinkBackupJson.digest(target, "SHA-256") { coroutine.ensureActive() } == audio.sha256) {
                    "An existing imported audio file differs from the backup"
                }
                continue
            }
            drive.downloadAudio(audio, prepared.audioStaging(audio))
        }
    }
}
