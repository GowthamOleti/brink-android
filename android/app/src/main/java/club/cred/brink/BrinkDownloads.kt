package club.cred.brink

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import org.json.JSONObject
import java.security.MessageDigest

/** Downloads are owned by Android and continue after the activity is closed. */
data class OfflineDownload(
    val episodeId: String, val downloadId: Long, val status: Int,
    val progress: Float = 0f, val localUri: String? = null, val bytes: Long = 0,
    val reason: Int = 0, val totalBytes: Long = -1,
)

class BrinkDownloads(private val context: Context) {
    companion object {
        internal val operationLock = Any()
        private val OWNED_PHASES = setOf(DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING,
            DownloadManager.STATUS_PAUSED, DownloadManager.STATUS_SUCCESSFUL)
    }
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val prefs = BrinkStorage.preferences(context, "brink-downloads")

    init {
        // System backup transfers the library database, but DownloadManager IDs belong to one
        // installation. The owner token lives in the already-excluded device-only preferences.
        val device = context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE)
        val owner = device.getString("installation", null) ?: java.util.UUID.randomUUID().toString().also {
            check(device.edit().putString("installation", it).commit()) { "Download ownership could not be saved" }
        }
        BrinkStorage.transaction(context) {
            val previous = BrinkStorage.read(context, "download-owner")
            if (previous != null && previous != owner) prefs.edit().remove("ids").remove("automatic").commit()
            BrinkStorage.write(context, "download-owner", owner)
        }
    }

    private fun ids(): Map<String, Long> = runCatching {
        val json = JSONObject(prefs.getString("ids", "{}")!!)
        json.keys().asSequence().associateWith { json.getLong(it) }
    }.getOrDefault(emptyMap())

    fun snapshot(): Map<String, OfflineDownload> = snapshot(ids())

    /** Playback needs one current copy, not a status/file scan of the entire download library. */
    fun lookup(episodeId: String): OfflineDownload? {
        val id = ids()[episodeId] ?: return null
        return snapshot(mapOf(episodeId to id))[episodeId]
    }

    private fun snapshot(requested: Map<String, Long>): Map<String, OfflineDownload> {
        if (requested.isEmpty()) return emptyMap()
        val found = mutableMapOf<Long, OfflineDownload>()
        val episodeById = requested.entries.associate { it.value to it.key }
        // One DownloadManager query per poll, not one query for every queued item.
        manager.query(DownloadManager.Query().setFilterById(*requested.values.toLongArray()))?.use { cursor ->
            while (cursor.moveToNext()) {
                val id = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                val episode = episodeById[id] ?: continue
                var status = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                val done = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)).coerceAtLeast(0)
                val total = cursor.getLong(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                var reason = cursor.getInt(cursor.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                var uri = if (status == DownloadManager.STATUS_SUCCESSFUL) manager.getUriForDownloadedFile(id)?.toString() else null
                val localColumn = cursor.getColumnIndex(DownloadManager.COLUMN_LOCAL_URI)
                // Only successful rows have a meaningful completed-file location. getString
                // already returns null for SQL NULL; no separate cursor null probe is needed.
                val localPath = if (status == DownloadManager.STATUS_SUCCESSFUL && localColumn >= 0) cursor.getString(localColumn) else null
                val local = localPath?.takeIf { it.isNotBlank() }?.let(Uri::parse)
                val missingFile = local?.scheme == "file" && local.path?.let { !java.io.File(it).isFile } == true
                if (status == DownloadManager.STATUS_SUCCESSFUL && (uri == null || missingFile)) {
                    // Retain the record so the user can explicitly retry or remove it.
                    status = DownloadManager.STATUS_FAILED
                    reason = DownloadManager.ERROR_FILE_ERROR
                    uri = null
                }
                found[id] = OfflineDownload(episode, id, status,
                    if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f, uri, done, reason, total)
            }
        }
        return requested.mapValues { (episode, id) -> found[id]
            ?: OfflineDownload(episode, id, DownloadManager.STATUS_FAILED, reason = DownloadManager.ERROR_UNKNOWN) }
    }

    fun request(episode: Episode, automatic: Boolean = false, unmeteredOnly: Boolean = false, expectedBytes: Long = 0) = BrinkStorage.transaction(context) { synchronized(operationLock) {
        require(Uri.parse(episode.audio).scheme == "https") { "Only HTTPS publisher audio can be downloaded." }
        val ownedId = ids()[episode.id]
        val existing = ownedId?.let { snapshot(mapOf(episode.id to it))[episode.id] }
        if (existing != null && existing.status != DownloadManager.STATUS_FAILED) {
            if (!automatic) promoteManual(episode.id)
            return@synchronized
        }
        if (automatic && isAutoSuppressed(episode.id)) return@synchronized
        existing?.let { manager.remove(it.downloadId) }
        val filename = MessageDigest.getInstance("SHA-256").digest(episode.id.toByteArray())
            .joinToString("") { "%02x".format(it) } + ".audio"
        val id = manager.enqueue(DownloadManager.Request(Uri.parse(episode.audio))
            .setTitle(episode.title).setDescription(episode.showTitle)
            .setAllowedOverMetered(if (automatic) !unmeteredOnly else prefs.getBoolean("metered", true)).setAllowedOverRoaming(false)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_PODCASTS, filename))
        val ownership = automaticRecords()
        if (automatic) ownership.put(episode.id, JSONObject().put("downloadId", id).put("showId", episode.showId).put("expectedBytes", expectedBytes.coerceAtLeast(0)).put("requestedAt", System.currentTimeMillis()))
        else ownership.remove(episode.id)
        try {
            check(prefs.edit().putString("ids", JSONObject(ids() + (episode.id to id)).toString())
                .putString("automatic", ownership.toString()).commit())
        } catch (failure: Throwable) { manager.remove(id); throw failure }
    } }

    fun remove(episodeId: String) = BrinkStorage.transaction(context) { synchronized(operationLock) {
        // A deliberate removal must not be undone by the next automatic queue scan.
        suppressAutomatic(episodeId)
        removeOwned(episodeId)
    } }
    private fun removeOwned(episodeId: String) {
        ids()[episodeId]?.let { manager.remove(it) }
        val automatic = automaticRecords().apply { remove(episodeId) }
        check(prefs.edit().putString("ids", JSONObject(ids() - episodeId).toString())
            .putString("automatic", automatic.toString()).commit())
    }
    internal fun automaticRecords(): JSONObject = JSONObject(prefs.getString("automatic", "{}")!!)
    internal fun automaticIds(): Set<String> {
        val ids = ids()
        val records = automaticRecords()
        return records.keys().asSequence().filter { records.getJSONObject(it).optLong("downloadId") == ids[it] }.toSet()
    }
    internal fun automaticCount(showId: String, snapshot: Map<String, OfflineDownload> = snapshot()): Int {
        val records = automaticRecords()
        return automaticIds().count { records.getJSONObject(it).optString("showId") == showId &&
            snapshot[it]?.status in OWNED_PHASES }
    }
    internal fun automaticReservedBytes(snapshot: Map<String, OfflineDownload>): Long {
        val records = automaticRecords()
        return automaticIds().fold(0L) { total, id ->
            if (snapshot[id]?.status !in OWNED_PHASES) return@fold total
            val size = maxOf(snapshot[id]?.bytes ?: 0, records.getJSONObject(id).optLong("expectedBytes", 0))
            if (size > Long.MAX_VALUE - total) Long.MAX_VALUE else total + size
        }
    }
    internal fun removeAutomatic(episodeId: String, protected: () -> Boolean): Boolean = BrinkStorage.transaction(context) { synchronized(operationLock) {
        if (episodeId !in automaticIds() || protected()) return@synchronized false
        suppressAutomatic(episodeId)
        removeOwned(episodeId)
        true
    } }
    internal fun resetAutomaticOwnership() = BrinkStorage.transaction(context) { synchronized(operationLock) {
        check(prefs.edit().remove("automatic").putString("autoGeneration", java.util.UUID.randomUUID().toString()).commit())
    } }
    private fun promoteManual(episodeId: String) {
        val records = automaticRecords().apply { remove(episodeId) }
        check(prefs.edit().putString("automatic", records.toString()).commit())
    }
    private fun suppressionKey(episodeId: String): String = "download-auto-suppressed/" +
        context.getSharedPreferences("brink-downloads", Context.MODE_PRIVATE).getString("installation", "") + "/" +
        prefs.getString("autoGeneration", "initial") + "/" + MessageDigest.getInstance("SHA-256")
        .digest(episodeId.toByteArray()).joinToString("") { "%02x".format(it) }
    internal fun isAutoSuppressed(episodeId: String): Boolean = BrinkStorage.read(context, suppressionKey(episodeId)) != null
    private fun suppressAutomatic(episodeId: String) { BrinkStorage.write(context, suppressionKey(episodeId), "1") }
    fun setMetered(enabled: Boolean) { prefs.edit().putBoolean("metered", enabled).apply() }
    fun metered(): Boolean = prefs.getBoolean("metered", true)
}
