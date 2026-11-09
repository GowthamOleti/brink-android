package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Service and UI share transactional progress, independently of the bounded recent history. */
class BrinkProgress(context: Context) {
    private val app = context.applicationContext
    private val prefs = BrinkStorage.preferences(app, "brink-progress")

    fun revision(): Long = prefs.getLong("revision", 0)

    fun snapshot(): ListeningSnapshot = BrinkStorage.transaction(app) {
        val document = JSONObject().put("history", JSONArray(prefs.getString("history", "[]")))
            .put("completed", JSONArray(prefs.getStringSet("completed", emptySet()).orEmpty().toList()))
            .put("total", prefs.getLong("total", 0))
        // Absence identifies the legacy store. A malformed new field must never silently fall back.
        if (prefs.contains("resumes")) document.put("resumes", JSONArray(prefs.getString("resumes", null)))
        BrinkProgressPolicy.decode(document)
    }

    fun position(id: String): Long = BrinkProgressPolicy.position(snapshot(), id)

    fun record(id: String, position: Long, elapsed: Long, completed: Boolean = false) {
        if (id.isBlank()) return
        update { BrinkProgressPolicy.record(it, id, position, elapsed, completed, System.currentTimeMillis()) }
    }

    fun markCompleted(id: String, completed: Boolean) {
        if (id.isBlank()) return
        update { if (completed) it.copy(completed = it.completed + id)
            else BrinkProgressPolicy.replay(it, id, System.currentTimeMillis()) }
    }

    fun markManyCompleted(ids: Collection<String>, completed: Boolean) {
        val selected = ids.asSequence().filter { it.isNotBlank() }.distinct().take(100).toSet()
        if (selected.isEmpty()) return
        update { BrinkProgressPolicy.markManyCompleted(it, selected, completed) }
    }

    /** Whole-show status action. The catalogue streams IDs; only the final completed set grows.
     * One snapshot and one durable revision, with no write when every ID was already completed. */
    fun markAllCompleted(ids: Sequence<String>): Int = BrinkStorage.transaction(app) {
        val previous = snapshot()
        val completed = previous.completed.toMutableSet()
        var added = 0
        for (id in ids) if (id.isNotBlank() && completed.add(id)) added++
        if (added > 0) write(previous.copy(completed = completed))
        added
    }

    /** A new play of a finished item starts from zero and becomes eligible for future resume. */
    fun replay(id: String) {
        if (id.isBlank()) return
        update { BrinkProgressPolicy.replay(it, id, System.currentTimeMillis()) }
    }

    /** Clearing the recent-history display must not erase independent saved positions. */
    fun clearHistory() { update { it.copy(history = emptyList(), totalMs = 0) } }

    fun export(): JSONObject = BrinkProgressPolicy.encode(snapshot())

    fun restore(json: JSONObject) {
        val snapshot = BrinkProgressPolicy.decode(json)
        BrinkStorage.transaction(app) { write(snapshot) }
    }

    /** One decode/write for compound playback operations; caller transforms an immutable snapshot. */
    internal fun update(transform: (ListeningSnapshot) -> ListeningSnapshot) = BrinkStorage.transaction(app) {
        write(transform(snapshot()))
    }

    private fun write(snapshot: ListeningSnapshot) {
        val document = BrinkProgressPolicy.encode(snapshot)
        check(prefs.edit().putString("history", document.getJSONArray("history").toString())
            .putString("resumes", document.getJSONArray("resumes").toString())
            .putStringSet("completed", snapshot.completed).putLong("total", snapshot.totalMs)
            .putLong("revision", revision() + 1).commit()) { "Listening progress could not be saved" }
    }
}
