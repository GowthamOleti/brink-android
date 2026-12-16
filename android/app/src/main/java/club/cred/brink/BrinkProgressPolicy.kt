package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId

data class ListeningEntry(val episodeId: String, val positionMs: Long, val listenedMs: Long, val lastPlayedAt: Long)

data class ListeningSnapshot(
    val history: List<ListeningEntry>,
    val completed: Set<String>,
    val totalMs: Long,
    val resumes: Map<String, ListeningEntry> = history.associateBy { it.episodeId },
)

/** Pure progress rules and portable codec; history retention never controls resume retention. */
internal object BrinkProgressPolicy {
    const val HISTORY_LIMIT = 500

    fun historyThisWeekCount(history: List<ListeningEntry>, today: LocalDate, zone: ZoneId): Int {
        val start = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return history.count { it.lastPlayedAt > 0 && it.lastPlayedAt >= start && it.lastPlayedAt < end }
    }

    fun position(snapshot: ListeningSnapshot, id: String): Long =
        if (id in snapshot.completed) 0 else snapshot.resumes[id]?.positionMs ?: 0

    fun record(snapshot: ListeningSnapshot, id: String, position: Long, elapsed: Long,
               completed: Boolean, now: Long): ListeningSnapshot {
        require(id.isNotBlank()) { "An episode ID is required" }
        val item = recordedEntry(id, snapshot.resumes[id], position, elapsed, now)
        return snapshot.copy(
            history = (listOf(item) + snapshot.history.filter { it.episodeId != id }).take(HISTORY_LIMIT),
            resumes = snapshot.resumes + (id to item),
            completed = if (completed) snapshot.completed + id else snapshot.completed,
            totalMs = plus(snapshot.totalMs, elapsed.coerceAtLeast(0)),
        )
    }

    internal fun recordedEntry(id: String, previous: ListeningEntry?, position: Long, elapsed: Long, now: Long) =
        ListeningEntry(id, position.coerceAtLeast(0), plus(previous?.listenedMs ?: 0, elapsed.coerceAtLeast(0)), now.coerceAtLeast(0))

    /** Listening again never revokes completion (iPhone 12-12): only Mark unplayed does. The playhead restarts at zero. */
    fun replay(snapshot: ListeningSnapshot, id: String, now: Long): ListeningSnapshot {
        val item = ListeningEntry(id, 0, snapshot.resumes[id]?.listenedMs ?: 0, now.coerceAtLeast(0))
        return snapshot.copy(
            history = (listOf(item) + snapshot.history.filter { it.episodeId != id }).take(HISTORY_LIMIT),
            resumes = snapshot.resumes + (id to item),
        )
    }

    /** Undo of [forgetPosition]: puts [position] back unless the episode has been played from somewhere since. */
    fun restorePosition(snapshot: ListeningSnapshot, id: String, position: Long): ListeningSnapshot {
        val entry = snapshot.resumes[id]?.takeIf { it.positionMs == 0L && position > 0 && id !in snapshot.completed } ?: return snapshot
        return snapshot.copy(resumes = snapshot.resumes + (id to entry.copy(positionMs = position)),
            history = snapshot.history.map { if (it.episodeId == id) it.copy(positionMs = position) else it })
    }

    /** Clear only the playhead. History, listened time and played status survive. */
    fun forgetPosition(snapshot: ListeningSnapshot, id: String): ListeningSnapshot {
        val entry = snapshot.resumes[id]?.takeIf { it.positionMs > 0 } ?: return snapshot
        return snapshot.copy(resumes = snapshot.resumes + (id to entry.copy(positionMs = 0)),
            history = snapshot.history.map { if (it.episodeId == id) it.copy(positionMs = 0) else it })
    }

    /** A paired device's status edit must not fabricate a listening session or wall-clock time. */
    fun paired(snapshot: ListeningSnapshot, id: String, position: Long, elapsed: Long, completed: Boolean, now: Long): ListeningSnapshot {
        val base = snapshot.copy(completed = snapshot.completed - id)
        if (elapsed > 0) return record(base, id, position, elapsed, completed, now)
        val old = snapshot.resumes[id]
        val entry = ListeningEntry(id, position.coerceAtLeast(0), old?.listenedMs ?: 0, old?.lastPlayedAt ?: 0)
        return base.copy(resumes = base.resumes + (id to entry),
            history = base.history.map { if (it.episodeId == id) entry else it },
            completed = if (completed) base.completed + id else base.completed)
    }

    /** Bulk status edits never fabricate listening sessions or add unplayed items to history. */
    fun markManyCompleted(snapshot: ListeningSnapshot, ids: Set<String>, completed: Boolean): ListeningSnapshot {
        if (completed) return snapshot.copy(completed = snapshot.completed + ids)
        val resumes = snapshot.resumes.toMutableMap()
        ids.forEach { id -> resumes[id]?.let { resumes[id] = it.copy(positionMs = 0) } }
        return snapshot.copy(completed = snapshot.completed - ids, resumes = resumes,
            history = snapshot.history.map { if (it.episodeId in ids) it.copy(positionMs = 0) else it })
    }

    fun encode(snapshot: ListeningSnapshot): JSONObject = JSONObject()
        .put("history", entries(snapshot.history))
        .put("resumes", entries(snapshot.resumes.values.toList()))
        .put("completed", JSONArray(snapshot.completed.toList()))
        .put("total", snapshot.totalMs)

    fun decode(document: JSONObject): ListeningSnapshot {
        val history = readEntries(document.getJSONArray("history"))
        val completed = document.getJSONArray("completed").let { rows ->
            List(rows.length()) { index -> id(rows.get(index)) }.also {
                require(it.distinct().size == it.size) { "Duplicate completed episode IDs" }
            }.toSet()
        }
        val resumes = if (document.has("resumes")) readEntries(document.getJSONArray("resumes")) else history
        return ListeningSnapshot(history.take(HISTORY_LIMIT), completed, number(document, "total"),
            resumes.associateBy { it.episodeId })
    }

    internal fun entries(items: List<ListeningEntry>) = JSONArray().apply {
        items.forEach { put(JSONObject().put("id", it.episodeId).put("position", it.positionMs)
            .put("listened", it.listenedMs).put("at", it.lastPlayedAt)) }
    }

    private fun readEntries(rows: JSONArray): List<ListeningEntry> {
        val seen = mutableSetOf<String>()
        return List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val id = id(row.get("id"))
            require(seen.add(id)) { "Duplicate progress episode ID" }
            ListeningEntry(id, number(row, "position"), number(row, "listened"), number(row, "at"))
        }
    }

    private fun id(value: Any): String {
        require(value is String && value.isNotBlank()) { "Invalid progress episode ID" }
        return value
    }

    private fun number(row: JSONObject, key: String): Long {
        val value = row.get(key)
        require(value is Number && value.toDouble().isFinite() && value.toDouble() >= 0 &&
            value.toDouble() <= Long.MAX_VALUE.toDouble() && value.toDouble() == value.toLong().toDouble()) {
            "Invalid progress $key"
        }
        return value.toLong()
    }

    internal fun plus(a: Long, b: Long): Long = if (Long.MAX_VALUE - a < b) Long.MAX_VALUE else a + b
}
