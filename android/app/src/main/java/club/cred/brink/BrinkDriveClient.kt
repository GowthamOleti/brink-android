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

internal data class DriveBackup(val id: String, val createdAt: String, val bytes: Long, val checksum: String,
    val cohort: String? = null)

internal data class DriveBackupPage(val backups: List<DriveBackup>, val nextPageToken: String?)
internal class DriveFailure(val status: Int) : Exception(when (status) {
    401 -> "Google Drive access expired. Reconnect your account."
    403 -> "Google Drive denied access. Check Drive API setup, permissions, or storage."
    429 -> "Google Drive is busy. Please try again later."
    else -> "Google Drive could not complete the request (HTTP $status). Please retry."
})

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
        const val COHORT_PROPERTY = "brinkBackupCohort"
        private const val BACKUP_FIELDS = "id,name,createdTime,size,md5Checksum,appProperties"
        private const val RETAINED_BACKUPS = 3
        const val MAX_BYTES = 20 * 1024 * 1024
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
            require(size in 1..MAX_BYTES.toLong()) { "Drive backup is empty or too large" }
            val checksum = json.getString("md5Checksum")
            require(checksum.matches(Regex("[a-f0-9]{32}"))) { "Invalid Drive checksum" }
            val cohort = if (json.optString("name") == MANAGED_NAME) {
                validCohort(json.optJSONObject("appProperties")?.optString(COHORT_PROPERTY))
            } else null
            return DriveBackup(id, created, size, checksum, cohort)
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
        return user.getString("emailAddress").also { require(it.contains('@')) { "Google account could not be identified" } }
    }
    suspend fun backups(pageToken: String? = null): DriveBackupPage =
        listBackups("(name = '$NAME' or name = '$MANAGED_NAME') and trashed = false", pageToken)

    private suspend fun listBackups(query: String, pageToken: String? = null): DriveBackupPage {
        val encodedQuery = URLEncoder.encode(query, "UTF-8")
        val fields = "files($BACKUP_FIELDS),nextPageToken,incompleteSearch"
        val page = pageToken?.let { "&pageToken=${URLEncoder.encode(it, "UTF-8")}" }.orEmpty()
        val json = JSONObject(request("files?spaces=appDataFolder&q=$encodedQuery&orderBy=createdTime%20desc&pageSize=100&fields=$fields$page")
            .toString(Charsets.UTF_8))
        check(!json.optBoolean("incompleteSearch")) { "Drive could not finish listing backups. Refresh and try again." }
        val rows = json.getJSONArray("files")
        return DriveBackupPage(List(rows.length()) { metadata(rows.getJSONObject(it)) },
            json.optString("nextPageToken").takeIf { it.isNotBlank() && !json.isNull("nextPageToken") })
    }

    private fun uploadMetadata(): JSONObject =
        JSONObject().put("name", MANAGED_NAME).put("parents", JSONArray().put("appDataFolder")).put("mimeType", "application/json")
            .apply { validCohort(backupCohort)?.let { put("appProperties", JSONObject().put(COHORT_PROPERTY, it)) } }

    /** Only an installation's own verified generations can enter automatic retention. */
    private suspend fun pruneVerifiedBackups(saved: DriveBackup) {
        val cohort = validCohort(backupCohort) ?: return
        if (saved.cohort != cohort) return
        val listing = try {
            listBackups("name = '$MANAGED_NAME' and trashed = false and appProperties has { key='$COHORT_PROPERTY' and value='$cohort' }")
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (_: Exception) { return }
        val owned = listing.backups.filter { it.cohort == cohort }.distinctBy { it.id }
        // Wait for the published generation to be visible. The cloud listing can lag file creation.
        if (owned.none { it == saved }) return
        owned.sortedWith(compareByDescending<DriveBackup> { Instant.parse(it.createdAt) }.thenBy { it.id })
            .drop(RETAINED_BACKUPS)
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
        require(bytes.size <= MAX_BYTES) { "Your library exceeds the 20 MB backup limit" }
        val boundary = "brink-${UUID.randomUUID()}"
        val meta = uploadMetadata()
        val body = ByteArrayOutputStream().apply {
            write("--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: application/json\r\n\r\n".toByteArray())
            write(bytes); write("\r\n--$boundary--\r\n".toByteArray())
        }.toByteArray()
        val saved = metadata(JSONObject(request("files?uploadType=multipart&fields=$BACKUP_FIELDS", "POST", body, "multipart/related; boundary=$boundary", upload = true).toString(Charsets.UTF_8)))
        check(saved.bytes == bytes.size.toLong() && saved.checksum == digest(bytes)) { "Drive could not verify the saved backup. Retry before leaving this device." }
        pruneVerifiedBackups(saved)
        return saved
    }
    /** Bounded compatibility entry point; production downloads are staged to an owned file. */
    suspend fun download(backup: DriveBackup): JSONObject {
        require(backup.bytes <= 1024 * 1024) { "Use the streaming backup API for large documents" }
        require(backup.bytes in 1..MAX_BYTES.toLong()) { "Drive backup is empty or too large" }
        require(backup.id.matches(Regex("[a-zA-Z0-9_-]+")))
        val bytes = request("files/${backup.id}?alt=media")
        check(bytes.size.toLong() == backup.bytes && digest(bytes) == backup.checksum) { "Drive backup is incomplete or changed. Refresh and retry." }
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }
    suspend fun upload(prepared: BrinkPreparedBackup): DriveBackup = withContext(Dispatchers.IO) {
        prepared.verify()
        val context = currentCoroutineContext()
        val boundary = "brink-${UUID.randomUUID()}"
        val meta = uploadMetadata()
        val prefix = "--$boundary\r\nContent-Type: application/json; charset=UTF-8\r\n\r\n$meta\r\n--$boundary\r\nContent-Type: application/json\r\n\r\n".toByteArray()
        val suffix = "\r\n--$boundary--\r\n".toByteArray()
        val response = ByteArrayOutputStream()
        exchange("files?uploadType=multipart&fields=$BACKUP_FIELDS", "POST",
            prefix.size + prepared.bytes + suffix.size, { output ->
                output.write(prefix)
                prepared.file.inputStream().use { BrinkBackupJson.copy(it, output, checkActive = { context.ensureActive() }) }
                output.write(suffix)
            }, "multipart/related; boundary=$boundary", true,
            BrinkBackupJson.ByteLimitOutputStream(response, 512 * 1024))
        val saved = metadata(JSONObject(response.toString("UTF-8")))
        check(saved.bytes == prepared.bytes && saved.checksum == prepared.checksum) { "Drive could not verify the saved backup. Retry before leaving this device." }
        pruneVerifiedBackups(saved)
        saved
    }

    suspend fun downloadPrepared(context: Context, backup: DriveBackup): BrinkPreparedBackup {
        var prepared: BrinkPreparedBackup? = null
        try { return withContext(Dispatchers.IO) {
            require(backup.bytes in 1..MAX_BYTES.toLong() && backup.id.matches(Regex("[a-zA-Z0-9_-]+"))) { "Invalid Drive backup" }
            val incoming = File.createTempFile("brink-drive-download-", ".json", context.cacheDir)
            try {
                incoming.outputStream().use { raw ->
                    BrinkBackupJson.ByteLimitOutputStream(raw).use { output ->
                        exchange("files/${backup.id}?alt=media", "GET", null, null, "application/json", false, output)
                    }
                }
                check(incoming.length() == backup.bytes && BrinkBackupJson.md5(incoming) == backup.checksum) { "Drive backup is incomplete or changed. Refresh and retry." }
                val coroutine = currentCoroutineContext()
                incoming.inputStream().use { BrinkPreparedBackup.fromInput(context, it) { coroutine.ensureActive() } }.also { prepared = it }
            } finally { incoming.delete() }
        } } catch (failure: Throwable) {
            withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) { prepared?.close() }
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
