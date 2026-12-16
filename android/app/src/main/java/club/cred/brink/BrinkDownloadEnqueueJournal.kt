package club.cred.brink

import android.app.DownloadManager
import android.content.SharedPreferences
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.WeakHashMap

/** Device-only intents cover the gap between DownloadManager insertion and the SQLite commit. */
internal class BrinkDownloadEnqueueJournal(
    private val device: SharedPreferences,
    private val manager: DownloadManager,
) {
    data class Attempt(val token: String, val afterId: Long, val source: JSONObject, val uri: String, val path: String)
    data class Transfer(val id: Long, val status: Int)
    data class Interrupted(val attempt: Attempt, val transfer: Transfer?)

    companion object {
        private const val KEY = "enqueue-journal"
        private const val MAX_ATTEMPTS = 8
        // All accesses except the empty check are serialized by BrinkDownloads.operationLock.
        private val latestIds = WeakHashMap<DownloadManager, Long>()
        private val inTransaction = mutableSetOf<String>()
    }

    fun hasEntries(): Boolean = device.contains(KEY)

    fun begin(source: JSONObject, uri: String, path: String): Attempt {
        val entries = entries()
        check(entries.size < MAX_ATTEMPTS) { "Download recovery is busy. Try again shortly." }
        val afterId = latestIds[manager] ?: manager.query(DownloadManager.Query())?.use { rows ->
            val id = rows.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            var latest = -1L
            while (rows.moveToNext()) latest = maxOf(latest, rows.getLong(id))
            latest
        } ?: throw IOException("Android download status is temporarily unavailable")
        val attempt = Attempt(UUID.randomUUID().toString(), afterId, source, uri, path)
        check(device.commitChanges { writeEntries(entries + attempt) }) { "Could not save the download request" }
        return attempt
    }

    fun accepted(attempt: Attempt, id: Long, rollback: () -> Unit) {
        latestIds[manager] = id
        settle(listOf(attempt), rollback)
    }

    fun settle(attempts: List<Attempt>, rollback: () -> Unit = {}) {
        if (attempts.isEmpty()) return
        val tokens = attempts.mapTo(HashSet()) { it.token }
        inTransaction.addAll(tokens)
        BrinkStorage.onCommit {
            synchronized(BrinkDownloads.operationLock) {
                inTransaction.removeAll(tokens)
                // A lost cleanup write is safe. Recovery recognizes already-committed ownership.
                device.edit { writeEntries(entries().filterNot { it.token in tokens }) }
            }
        }
        BrinkStorage.onRollback {
            synchronized(BrinkDownloads.operationLock) {
                inTransaction.removeAll(tokens)
                rollback()
            }
        }
    }

    /** A fresh cursor is needed only if an earlier transaction left an intent behind. */
    fun interrupted(): List<Interrupted>? {
        val entries = entries()
        val missing = entries.filterNot { it.token in inTransaction }
        if (missing.isEmpty()) return emptyList()
        return manager.query(DownloadManager.Query())?.use { rows ->
            val idColumn = rows.getColumnIndexOrThrow(DownloadManager.COLUMN_ID)
            val status = rows.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS)
            val local = rows.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI)
            val uri = rows.getColumnIndexOrThrow(DownloadManager.COLUMN_URI)
            val title = rows.getColumnIndex(DownloadManager.COLUMN_TITLE)
            val description = rows.getColumnIndex(DownloadManager.COLUMN_DESCRIPTION)
            val transfers = mutableMapOf<String, Transfer>()
            var latest = -1L
            while (rows.moveToNext()) {
                val id = rows.getLong(idColumn)
                latest = maxOf(latest, id)
                // DownloadProvider assigns increasing IDs. Since Brink serializes every insert,
                // the next intent's fence also bounds the previous attempt, even in one DB transaction.
                val attempt = entries.lastOrNull { id > it.afterId } ?: continue
                if (attempt.token in inTransaction) continue
                val localUri = rows.getString(local)
                if (localUri != null && !matchesDestination(localUri, attempt.path)) return null
                val sameSource = rows.getString(uri) == attempt.uri
                val sameLabels = title >= 0 && description >= 0 &&
                    rows.getString(title) == attempt.source.getString("title") &&
                    rows.getString(description) == attempt.source.getString("showTitle")
                // A queued transfer can have no local URI, and a permanent HTTP redirect can
                // update its source. A conflicting row must never authorize another enqueue.
                if (!sameSource && localUri == null && !sameLabels) return null
                if (transfers.put(attempt.token, Transfer(id, rows.getInt(status))) != null) return null
            }
            latestIds[manager] = maxOf(latest, latestIds[manager] ?: -1L)
            missing.map { Interrupted(it, transfers[it.token]) }
        }
    }

    private fun matchesDestination(uri: String, path: String): Boolean {
        val actual = BrinkDownloadReconciliationPolicy.filePath(uri)?.let(::File) ?: return false
        val expected = File(path)
        if (actual == expected) return true
        // DownloadProvider can add a numeric suffix when the requested filename already exists.
        val prefix = expected.nameWithoutExtension + "-"
        val sameName = actual.name == expected.name || actual.extension == expected.extension &&
            actual.nameWithoutExtension.startsWith(prefix) &&
            (actual.nameWithoutExtension.removePrefix(prefix).toIntOrNull() ?: 0) > 0
        return sameName && (actual.parentFile == expected.parentFile || runCatching {
            actual.parentFile?.canonicalFile == expected.parentFile?.canonicalFile
        }.getOrDefault(false))
    }

    private fun entries(): List<Attempt> {
        val rows = JSONArray(device.getString(KEY, "[]"))
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            Attempt(row.getString("token"), row.getLong("afterId"), row.getJSONObject("source"), row.getString("uri"), row.getString("path"))
        }
    }

    private fun SharedPreferences.Editor.writeEntries(entries: List<Attempt>) {
        if (entries.isEmpty()) remove(KEY) else putString(KEY, JSONArray().apply {
            entries.forEach { row -> put(JSONObject().put("token", row.token).put("afterId", row.afterId)
                .put("source", row.source).put("uri", row.uri).put("path", row.path)) }
        }.toString())
    }
}
