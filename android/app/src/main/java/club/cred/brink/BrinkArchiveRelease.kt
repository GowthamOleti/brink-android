package club.cred.brink

import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Archives from the Inbox, Continue Listening and episode rows keep their offline copies while Undo is offered,
 * then release them. The list of archives still waiting lives here, so an archive whose Undo was showing when the
 * app was killed still lets go of its copies at the next launch instead of keeping them hidden indefinitely.
 * Each entry is keyed by its archive time (the archive entries' interaction time). Bounded: Undo covers one batch.
 */
internal object BrinkArchiveRelease {
    private const val KEY = "archiveReleasePending"
    private const val LIMIT = 16
    /** Longer than the Undo message stays up. */
    const val UNDO_WINDOW_MS = 60_000L

    fun read(preferences: SharedPreferences): List<Pair<Long, List<String>>> = runCatching {
        val rows = JSONArray(preferences.getString(KEY, "[]") ?: "[]")
        List(rows.length()) { index ->
            val row = rows.getJSONObject(index)
            val ids = row.getJSONArray("ids")
            row.getLong("at") to List(ids.length()) { ids.getString(it) }
        }
    }.getOrDefault(emptyList())

    fun add(preferences: SharedPreferences, at: Long, ids: List<String>) {
        if (ids.isEmpty()) return
        write(preferences, (read(preferences).filter { it.first != at } + (at to ids.distinct().take(512))).takeLast(LIMIT))
    }

    fun remove(preferences: SharedPreferences, at: Long) {
        val rows = read(preferences)
        if (rows.any { it.first == at }) write(preferences, rows.filter { it.first != at })
    }

    private fun write(preferences: SharedPreferences, rows: List<Pair<Long, List<String>>>) {
        val json = JSONArray().apply { rows.forEach { (at, ids) -> put(JSONObject().put("at", at).put("ids", JSONArray(ids))) } }
        check(preferences.commitChanges { putString(KEY, json.toString()) })
    }
}
