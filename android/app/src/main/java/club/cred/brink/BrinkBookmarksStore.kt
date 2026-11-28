package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Shared by UI and headphone commands: every edit merges against the latest durable bank. */
internal class BrinkBookmarksStore(context: Context) {
    private val app = context.applicationContext
    private val prefs by lazy { BrinkStorage.preferences(app, "brink-native") }
    fun revision(): Long = prefs.getLong("bookmarksRevision", 0)
    fun snapshot(): List<Bookmark> {
        val rows = JSONArray(prefs.getString("bookmarks", "[]"))
        return List(rows.length()) { index -> rows.getJSONObject(index).let {
            Bookmark(it.getString("episode"), it.getLong("position"), it.optString("note"), it.optString("excerpt"))
        } }
    }
    fun add(bookmark: Bookmark): Boolean = BrinkStorage.transaction(app) {
        require(bookmark.episodeId.isNotBlank() && bookmark.positionMs >= 0 && bookmark.note.length <= 20_000 && bookmark.excerpt.length <= 20_000)
        val rows = snapshot()
        if (rows.any { it.episodeId == bookmark.episodeId && kotlin.math.abs(it.positionMs - bookmark.positionMs) < 1000 }) return@transaction false
        save(rows + bookmark)
        true
    }
    fun edit(original: Bookmark, note: String, excerpt: String = original.excerpt) = BrinkStorage.transaction(app) {
        require(note.length <= 20_000 && excerpt.length <= 20_000)
        val rows = snapshot()
        val at = rows.indexOf(original)
        if (at >= 0) save(rows.toMutableList().apply { set(at, original.copy(note = note.trim(), excerpt = excerpt.trim())) })
    }
    fun remove(original: Bookmark) = BrinkStorage.transaction(app) {
        val rows = snapshot()
        val at = rows.indexOf(original)
        if (at >= 0) save(rows.toMutableList().apply { removeAt(at) })
    }
    internal fun applyLinked(bookmark: Bookmark, present: Boolean) = BrinkStorage.transaction(app) {
        require(bookmark.positionMs in 0..31_536_000_000L && bookmark.note.length <= 20_000 && bookmark.excerpt.length <= 20_000)
        val old = snapshot()
        val index = old.indexOfFirst { it.episodeId == bookmark.episodeId && it.positionMs == bookmark.positionMs }
        if (present && index < 0) save(old + bookmark)
        else if (index >= 0 && (!present || old[index] != bookmark)) {
            save(old.toMutableList().apply { if (present) set(index, bookmark) else removeAt(index) })
        }
    }

    private fun save(rows: List<Bookmark>) {
        val json = JSONArray().apply { rows.forEach { put(JSONObject().put("episode", it.episodeId).put("position", it.positionMs).put("note", it.note)
            .apply { if (it.excerpt.isNotEmpty()) put("excerpt", it.excerpt) }) } }
        check(prefs.edit().putString("bookmarks", json.toString()).putLong("bookmarksRevision", revision() + 1).commit())
    }
}
