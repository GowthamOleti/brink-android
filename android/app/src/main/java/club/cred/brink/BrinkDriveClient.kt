package club.cred.brink

import android.content.Context
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.util.UUID

internal enum class DriveBackupSource(val tag: String? = null) {
    GoogleDrive, Manual("manual"), Scheduled("scheduled"), LibrarySync
}

internal data class DriveBackup(val id: String, val createdAt: String, val bytes: Long, val checksum: String,
    val cohort: String? = null, val source: DriveBackupSource = DriveBackupSource.GoogleDrive)

internal data class DriveBackupPage(val backups: List<DriveBackup>, val nextPageToken: String?)
internal class DriveFailure(val status: Int) : Exception("Google Drive returned HTTP $status"), BrinkLocalizedFailure {
    override val notice: BrinkNotice get() = when (status) {
        401 -> BrinkNotice.text(R.string.brink_ui2_drive_access_expired)
        403 -> BrinkNotice.text(R.string.brink_ui2_drive_access_denied)
        429 -> BrinkNotice.text(R.string.brink_ui2_drive_busy)
        else -> BrinkNotice.text(R.string.brink_ui2_drive_request_failed, status)
    }
}

/** Drive REST v3, limited to Brink's private app-data folder. Tokens never go to disk. */
internal fun interface DriveStreamTransport {
    suspend fun exchange(path: String, method: String, bodyLength: Long?, body: ((OutputStream) -> Unit)?,
        contentType: String, upload: Boolean, response: OutputStream)
}
internal class BrinkDriveClient(private val token: String,
    private val backupCohort: String? = null,
    private val streamTransport: DriveStreamTransport? = null,
    private val transport: (suspend (String, String, ByteArray?, String, Boolean) -> ByteArray)? = null,
) {
    companion object {
        const val SCOPE = "https://www.googleapis.com/auth/drive.appdata"
        const val NAME = "brink-library-v1.json"
        // Older app versions recognize only NAME and prune its files account-wide.
        const val MANAGED_NAME = "brink-library-v2.json"
        const val SYNC_NAME = "brink-google-sync-v1.json"
        const val AUDIO_BACKUP_NAME = "brink-library-with-audio-v1.json"
        const val COHORT_PROPERTY = "brinkBackupCohort"
        internal const val SOURCE_PROPERTY = "brinkBackupSource"
        private const val BACKUP_FIELDS = "id,name,createdTime,size,md5Checksum,appProperties"
        private const val RETAINED_BACKUPS = 3
        /** Besides the newest [RETAINED_BACKUPS], the newest version of each of the last 7 days stays restorable. */
        private const val RETAINED_DAYS = 7
        /**
         * Versions to delete from one installation's generations, newest first by creation time. Keeps the [newest]
         * most recent and the newest of each UTC day within [days] days of the latest version.
         */
        internal fun prunable(owned: List<DriveBackup>, newest: Int = RETAINED_BACKUPS, days: Int = RETAINED_DAYS): List<DriveBackup> {
            val sorted = owned.distinctBy { it.id }.sortedWith(compareByDescending<DriveBackup> { Instant.parse(it.createdAt) }.thenBy { it.id })
            fun day(backup: DriveBackup) = Instant.parse(backup.createdAt).atZone(java.time.ZoneOffset.UTC).toLocalDate()
            val latest = sorted.firstOrNull()?.let(::day) ?: return emptyList()
            val keep = sorted.take(newest).map { it.id }.toMutableSet()
            if (days > 0) sorted.groupBy(::day)
                .filterKeys { !it.isBefore(latest.minusDays(days - 1L)) }
                .values.forEach { keep += it.first().id }
            return sorted.filterNot { it.id in keep }
        }
        internal fun digest(bytes: ByteArray): String = MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
        internal fun validCohort(value: String?): String? = value?.takeIf {
            runCatching { UUID.fromString(it).toString() }.getOrNull() == it
        }

        internal fun metadata(json: JSONObject): DriveBackup {
            val id = json.getString("id")
            require(id.matches(Regex("[a-zA-Z0-9_-]+"))) { "Invalid Drive backup ID" }
            val created = json.getString("createdTime")
            Instant.parse(created)
            val size = json.getLong("size")
            brinkRequire(size >= 1, R.string.brink_ui2_drive_backup_empty)
            val checksum = json.getString("md5Checksum")
            require(checksum.matches(Regex("[a-f0-9]{32}"))) { "Invalid Drive checksum" }
            val name = json.optString("name")
            val properties = json.optJSONObject("appProperties")
            val cohort = if (name in setOf(MANAGED_NAME, SYNC_NAME, AUDIO_BACKUP_NAME)) {
                validCohort(properties?.optString(COHORT_PROPERTY))
            } else null
            val source = when {
                name == SYNC_NAME -> DriveBackupSource.LibrarySync
                properties?.optString(SOURCE_PROPERTY) == DriveBackupSource.Manual.tag -> DriveBackupSource.Manual
                properties?.optString(SOURCE_PROPERTY) == DriveBackupSource.Scheduled.tag -> DriveBackupSource.Scheduled
                else -> DriveBackupSource.GoogleDrive
            }
            return DriveBackup(id, created, size, checksum, cohort, source)
        }
    }
    private suspend fun request(path: String, method: String = "GET", body: ByteArray? = null, type: String = "application/json", upload: Boolean = false): ByteArray = withContext(Dispatchers.IO) {
        transport?.let { return@withContext it(path, method, body, type, upload) }
        val base = if (upload) "https://www.googleapis.com/upload/drive/v3/" else "https://www.googleapis.com/drive/v3/"
        val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.connectTimeout = 20_000; connection.readTimeout = 45_000
        connection.instanceFollowRedirects = false
        connection.setRequestProperty("Authorization", "Bearer $token")
        connection.setRequestProperty("Accept", "application/json")
        try {
            if (body != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", type)
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            if (connection.responseCode !in 200..299) throw DriveFailure(connection.responseCode)
            connection.inputStream.use { input ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    val limit = if (path.contains("alt=media")) 1024 * 1024 else 512 * 1024
                    require(output.size() + count <= limit) { "Drive response exceeds its safe size limit" }
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        } finally { connection.disconnect() }
    }
    suspend fun accountEmail(): String {
        val user = JSONObject(request("about?fields=user(emailAddress)").toString(Charsets.UTF_8)).getJSONObject("user")
        return user.getString("emailAddress").also { brinkRequire(it.contains('@'), R.string.brink_ui2_drive_account_unidentified) }
    }
    suspend fun backups(pageToken: String? = null): DriveBackupPage =
        listBackups("(name = '$NAME' or name = '$MANAGED_NAME' or name = '$AUDIO_BACKUP_NAME' or name = '$SYNC_NAME') and trashed = false", pageToken)

    suspend fun latestRecovery(): DriveBackup? = listBackups("(name = '$NAME' or name = '$MANAGED_NAME' or name = '$AUDIO_BACKUP_NAME') and trashed = false")
        .let { page ->
            brinkCheck(page.backups.isNotEmpty() || page.nextPageToken == null, R.string.brink_ui2_drive_newest_backup_unknown)
            page.backups.firstOrNull()
        }

    suspend fun pruneSyncBackups(saved: DriveBackup) = pruneVerifiedBackups(saved, SYNC_NAME, retention = 6, days = 0)

    private suspend fun listBackups(query: String, pageToken: String? = null): DriveBackupPage {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val fields = "files($BACKUP_FIELDS),nextPageToken,incompleteSearch"
        val page = pageToken?.let { "&pageToken=${URLEncoder.encode(it, "UTF-8")}" }.orEmpty()
        val json = JSONObject(request("files?spaces=appDataFolder&q=$encodedQuery&orderBy=createdTime%20desc&pageSize=100&fields=$fields$page")
            .toString(Charsets.UTF_8))
        brinkCheck(!json.optBoolean("incompleteSearch"), R.string.brink_ui2_drive_listing_incomplete)
        val rows = json.getJSONArray("files")
        return DriveBackupPage(List(rows.length()) { metadata(rows.getJSONObject(it)) },
            json.optString("nextPageToken").takeIf { it.isNotBlank() && !json.isNull("nextPageToken") })
    }

    private fun uploadMetadata(name: String = MANAGED_NAME, mimeType: String = "application/json", source: DriveBackupSource? = null): JSONObject =
        JSONObject().put("name", name).put("parents", JSONArray().put("appDataFolder")).put("mimeType", mimeType)
            .apply {
                val properties = JSONObject()
                validCohort(backupCohort)?.let { properties.put(COHORT_PROPERTY, it) }
                source?.tag?.let { properties.put(SOURCE_PROPERTY, it) }
                if (properties.length() > 0) put("appProperties", properties)
            }

    /** Only an installation's own verified generations can enter automatic retention. */
    private suspend fun pruneVerifiedBackups(saved: DriveBackup, name: String = MANAGED_NAME, retention: Int = RETAINED_BACKUPS,
        days: Int = RETAINED_DAYS) {
        val cohort = validCohort(backupCohort) ?: return
        if (saved.cohort != cohort) return
        val listing = try {
            listBackups("name = '$name' and trashed = false and appProperties has { key='$COHORT_PROPERTY' and value='$cohort' }")
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { return }
        val owned = listing.backups.filter { it.cohort == cohort }.distinctBy { it.id }
        // Wait for the published generation to be visible. The cloud listing can lag file creation.
        if (owned.none { it == saved }) return
        prunable(owned, retention, days)
            .filterNot { it.id == saved.id }
            .forEach { old ->
                currentCoroutineContext().ensureActive()
                try { request("files/${old.id}", "DELETE") }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (_: Exception) { /* A retained extra snapshot is safer than failing a verified save. */ }
            }
    }

    /** Bounded compatibility entry point for small host fixtures. Production uses prepared files. */
    suspend fun upload(document: JSONObject): DriveBackup {
        require(smallDocument(document) <= 1024 * 1024) { "Use the streaming backup API for large documents" }
        val bytes = document.toString().toByteArray(Charsets.UTF_8)
        val boundary = "brink-${UUID.randomUUID()}"
        val meta = uploadMetadata()
        val body = ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: application/json\r\n\r\n".toByteArray())
            write(bytes); write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val saved = metadata(JSONObject(request("files?uploadType=multipart&fields=$BACKUP_FIELDS", "POST", body, "multipart/related; boundary=$boundary", upload = true).toString(Charsets.UTF_8)))
        brinkCheck(saved.bytes == bytes.size.toLong() && saved.checksum == digest(bytes), R.string.brink_ui2_drive_backup_unverified)
        pruneVerifiedBackups(saved)
        return saved
    }
    /** Bounded compatibility entry point; production downloads are staged to an owned file. */
    suspend fun download(backup: DriveBackup): JSONObject {
        require(backup.bytes <= 1024 * 1024) { "Use the streaming backup API for large documents" }
        brinkRequire(backup.bytes >= 1, R.string.brink_ui2_drive_backup_empty)
        require(backup.id.matches(Regex("[a-zA-Z0-9_-]+")))
        val bytes = request("files/${backup.id}?alt=media")
        brinkCheck(bytes.size.toLong() == backup.bytes && digest(bytes) == backup.checksum, R.string.brink_ui2_drive_backup_changed)
        val text = ByteArrayOutputStream().also { BrinkBackupJson.copy(BrinkBackupJson.decoded(bytes.inputStream()), it, 4L * 1024 * 1024) }
        return JSONObject(text.toString("UTF-8"))
    }
    suspend fun upload(prepared: BrinkPreparedBackup, sync: Boolean = false,
        source: DriveBackupSource = DriveBackupSource.Manual): DriveBackup = withContext(Dispatchers.IO) {
        prepared.verify()
        val context = currentCoroutineContext()
        // Library JSON compresses about 6x; Drive stores and verifies the compressed bytes.
        val payload = prepared.compressed { context.ensureActive() }
        val boundary = "brink-${UUID.randomUUID()}"
        val name = when {
            sync -> SYNC_NAME
            prepared.containsShow("local-files") -> AUDIO_BACKUP_NAME
            else -> MANAGED_NAME
        }
        val meta = uploadMetadata(name, "application/gzip", source.takeUnless { sync })
        val prefix = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: application/gzip\r\n\r\n".toByteArray()
        val suffix = "\r\n--$boundary--\r\n".toByteArray()
        val response = ByteArrayOutputStream()
        exchange("files?uploadType=multipart&fields=$BACKUP_FIELDS", "POST",
            prefix.size + payload.bytes + suffix.size, { output ->
                output.write(prefix)
                payload.file.inputStream().use { BrinkBackupJson.copy(it, output, payload.bytes, checkActive = { context.ensureActive() }) }
                output.write(suffix)
            }, "multipart/related; boundary=$boundary", true,
            BrinkBackupJson.ByteLimitOutputStream(response, 512 * 1024))
        val saved = metadata(JSONObject(response.toString("UTF-8")))
        brinkCheck(saved.bytes == payload.bytes && saved.checksum == payload.checksum, R.string.brink_ui2_drive_backup_unverified)
        if (!sync) pruneVerifiedBackups(saved, name)
        saved
    }

    suspend fun downloadPrepared(context: Context, backup: DriveBackup): BrinkPreparedBackup {
        var prepared: BrinkPreparedBackup? = null
        try { return withContext(Dispatchers.IO) {
            require(backup.bytes >= 1 && backup.id.matches(Regex("[a-zA-Z0-9_-]+"))) { "Invalid Drive backup" }
            // The download, then its uncompressed copy, both land in cache before the old file is deleted.
            BrinkBackupJson.requireSpace(context.cacheDir, backup.bytes)
            val incoming = File.createTempFile("brink-drive-download-", ".json", context.cacheDir)
            try {
                incoming.outputStream().use { raw ->
                    BrinkBackupJson.ByteLimitOutputStream(raw, backup.bytes).use { output ->
                        exchange("files/${backup.id}?alt=media", "GET", null, null, "application/json", false, output)
                    }
                }
                brinkCheck(incoming.length() == backup.bytes && BrinkBackupJson.md5(incoming) == backup.checksum, R.string.brink_ui2_drive_backup_changed)
                val coroutine = currentCoroutineContext()
                incoming.inputStream().use { BrinkPreparedBackup.fromInput(context, it, cloudAudio = true) { coroutine.ensureActive() } }.also { prepared = it }
            } finally { incoming.delete() }
        } } catch (failure: Throwable) {
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { prepared?.close() }
            throw failure
        }
    }

    suspend fun audioExists(audio: BrinkCloudAudio.Reference): Boolean = try {
        val fields = "id,name,size"
        val row = JSONObject(request("files/${audio.driveId}?fields=$fields").toString(Charsets.UTF_8))
        row.optString("id") == audio.driveId && row.optString("name") == "brink-audio-${audio.sha256}" &&
            row.optLong("size") == audio.bytes
    } catch (failure: DriveFailure) {
        if (failure.status != 404) throw failure
        false
    }

    /** Drive indexes the SHA-256 in the filename; Drive's transfer checksum verifies the bytes. */
    suspend fun uploadAudio(episodeId: String, file: File, allowed: () -> Boolean): BrinkCloudAudio.Reference = withContext(Dispatchers.IO) {
        val coroutine = currentCoroutineContext()
        val bytes = file.length()
        brinkRequire(bytes in 1..BrinkCloudAudio.MAX_FILE_BYTES, R.string.brink_ui2_drive_audio_too_large)
        val sha = BrinkBackupJson.digest(file, "SHA-256") { coroutine.ensureActive() }
        val md5 = BrinkBackupJson.digest(file, "MD5") { coroutine.ensureActive() }
        val name = "brink-audio-$sha"
        val fields = "id,size,md5Checksum"
        val query = URLEncoder.encode("name = '$name' and trashed = false", "UTF-8")
        val listing = JSONObject(request("files?spaces=appDataFolder&q=$query&pageSize=20&fields=files($fields),incompleteSearch")
            .toString(Charsets.UTF_8))
        brinkCheck(!listing.optBoolean("incompleteSearch"), R.string.brink_ui2_drive_audio_unverified)
        fun verified(row: JSONObject): String? = row.optString("id").takeIf {
            it.matches(Regex("[A-Za-z0-9_-]{1,256}")) && row.optLong("size") == bytes && row.optString("md5Checksum") == md5
        }
        val files = listing.getJSONArray("files")
        for (index in 0 until files.length()) {
            verified(files.getJSONObject(index))?.let { return@withContext BrinkCloudAudio.Reference(episodeId, it, bytes, sha) }
        }
        val boundary = "brink-${UUID.randomUUID()}"
        val metadata = JSONObject().put("name", name).put("parents", JSONArray().put("appDataFolder"))
        val prefix = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$metadata\r\n--$boundary\r\nContent-Type: application/octet-stream\r\n\r\n".toByteArray()
        val suffix = "\r\n--$boundary--\r\n".toByteArray()
        val response = ByteArrayOutputStream()
        exchange("files?uploadType=multipart&fields=$fields", "POST", prefix.size + bytes + suffix.size,
            { output ->
                brinkCheck(allowed(), R.string.brink_ui2_drive_audio_backup_off)
                output.write(prefix)
                val written = file.inputStream().use { input ->
                    BrinkBackupJson.copy(input, output, bytes) {
                        coroutine.ensureActive()
                        brinkCheck(allowed(), R.string.brink_ui2_drive_audio_backup_off)
                    }
                }
                brinkCheck(written == bytes, R.string.brink_ui2_drive_audio_changed)
                output.write(suffix)
            }, "multipart/related; boundary=$boundary", true, BrinkBackupJson.ByteLimitOutputStream(response, 32 * 1024))
        val id = verified(JSONObject(response.toString("UTF-8"))) ?: brinkFail(R.string.brink_ui2_drive_audio_unverified)
        BrinkCloudAudio.Reference(episodeId, id, bytes, sha)
    }

    suspend fun downloadAudio(audio: BrinkCloudAudio.Reference, target: File) = withContext(Dispatchers.IO) {
        val coroutine = currentCoroutineContext()
        try {
            target.outputStream().use { raw ->
                val output = BrinkBackupJson.ByteLimitOutputStream(raw, audio.bytes)
                exchange("files/${audio.driveId}?alt=media", "GET", null, null, "application/octet-stream", false, output)
            }
            brinkCheck(target.length() == audio.bytes && BrinkBackupJson.digest(target, "SHA-256") { coroutine.ensureActive() } == audio.sha256,
                R.string.brink_ui2_drive_audio_damaged)
        } catch (failure: Throwable) {
            target.delete()
            throw failure
        }
    }

    private suspend fun exchange(path: String, method: String, bodyLength: Long?, body: ((OutputStream) -> Unit)?,
        type: String, upload: Boolean, response: OutputStream) {
        streamTransport?.let { it.exchange(path, method, bodyLength, body, type, upload, response); return }
        transport?.let { fake ->
            require((bodyLength ?: 0) <= 1024 * 1024) { "Large fake transfers require the streaming transport" }
            val payload = body?.let { write -> ByteArrayOutputStream().apply { write(this) }.toByteArray() }
            response.write(fake(path, method, payload, type, upload)); return
        }
        val coroutine = currentCoroutineContext()
        cancellablePublisherRequest { register ->
            val base = if (upload) "https://www.googleapis.com/upload/drive/v3/" else "https://www.googleapis.com/drive/v3/"
            val connection = URI(base + path).toURL().openConnection() as HttpURLConnection
            connection.requestMethod = method
            connection.connectTimeout = 20_000; connection.readTimeout = 45_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Authorization", "Bearer $token")
            connection.setRequestProperty("Accept", "application/json")
            try {
                register(connection)
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", type)
                    connection.setFixedLengthStreamingMode(requireNotNull(bodyLength))
                    connection.outputStream.use(body)
                }
                if (connection.responseCode !in 200..299) throw DriveFailure(connection.responseCode)
                connection.inputStream.use { input ->
                    val buffer = ByteArray(8192)
                    while (true) {
                        coroutine.ensureActive()
                        val count = input.read(buffer); if (count < 0) break
                        response.write(buffer, 0, count)
                    }
                }
            } finally { connection.disconnect() }
        }
    }

    private fun smallDocument(value: Any?, depth: Int = 0): Int {
        require(depth <= 32) { "Backup JSON is nested too deeply" }
        var size = 1L
        when (value) {
            is JSONObject -> value.keys().forEach { key -> size += key.length + smallDocument(value.get(key), depth + 1) }
            is JSONArray -> for (index in 0 until value.length()) size += smallDocument(value.get(index), depth + 1)
            is String -> size += value.length
        }
        require(size <= 1024 * 1024) { "Use the streaming backup API for large documents" }
        return size.toInt()
    }

}
