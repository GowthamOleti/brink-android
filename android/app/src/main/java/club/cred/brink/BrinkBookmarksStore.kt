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
    fun containsMoment(bookmark: Bookmark): Boolean =
        android.util.JsonReader(prefs.getString("bookmarks", "[]").orEmpty().reader()).use { reader ->
            reader.beginArray()
            while (reader.hasNext()) {
                reader.beginObject()
                var episode: String? = null
                var position: Long? = null
                while (reader.hasNext()) when (reader.nextName()) {
                    "episode" -> episode = reader.nextString()
                    "position" -> position = reader.nextLong()
                    else -> reader.skipValue()
                }
                reader.endObject()
                if (episode == bookmark.episodeId && position == bookmark.positionMs) return@use true
            }
            false
        }

    fun add(bookmark: Bookmark): Boolean = BrinkStorage.transaction(app) {
        require(bookmark.episodeId.isNotBlank() && bookmark.positionMs >= 0 && bookmark.note.length <= 20_000 && bookmark.excerpt.length <= 20_000)
        val rows = snapshot()
        if (rows.any { it.matchesCapture(bookmark) }) return@transaction false
        save(rows + bookmark)
        true
    }
    fun edit(original: Bookmark, note: String, excerpt: String = original.excerpt) = BrinkStorage.transaction(app) {
        require(note.length <= 20_000 && excerpt.length <= 20_000)
        val rows = snapshot()
        val at = rows.indexOf(original)
        if (at >= 0) save(rows.toMutableList().apply { set(at, original.copy(note = note.trim(), excerpt = excerpt.trim())) })
    }
    /** Bookmarks on episodes that no longer exist (deleted imported files). */
    fun removeEpisodes(ids: Set<String>) = BrinkStorage.transaction(app) {
        val rows = snapshot()
        val kept = rows.filterNot { it.episodeId in ids }
        if (kept.size != rows.size) {
            val folders = BrinkBookmarkFolderStore(app)
            rows.forEach { if (it.episodeId in ids) folders.removeMembership(it) }
            save(kept)
        }
    }
    fun remove(original: Bookmark) = BrinkStorage.transaction(app) {
        val rows = snapshot()
        val at = rows.indexOf(original)
        if (at >= 0) {
            val kept = rows.toMutableList().apply { removeAt(at) }
            clearFolderIfRemoved(original, kept)
            save(kept)
        }
    }
    internal fun applyLinked(bookmark: Bookmark, present: Boolean) = BrinkStorage.transaction(app) {
        require(bookmark.positionMs in 0..31_536_000_000L && bookmark.note.length <= 20_000 && bookmark.excerpt.length <= 20_000)
        val old = snapshot()
        val index = old.indexOfFirst { it.episodeId == bookmark.episodeId && it.positionMs == bookmark.positionMs }
        if (present && index < 0) save(old + bookmark)
        else if (index >= 0 && (!present || old[index] != bookmark)) {
            val updated = old.toMutableList().apply { if (present) set(index, bookmark) else removeAt(index) }
            if (!present) clearFolderIfRemoved(bookmark, updated)
            save(updated)
        }
    }

    /** Bookmarks re-keyed onto the kept copy of a feed followed twice; folder memberships follow each bookmark. */
    internal fun applyMoves(plan: BrinkDuplicateFollowMerge.BookmarkPlan) = BrinkStorage.transaction(app) {
        val folders = BrinkBookmarkFolderStore(app)
        val live = folders.folders().mapTo(HashSet()) { it.id }
        for (move in plan.moved) {
            val folder = folders.folderFor(move.from.episodeId, move.from.positionMs) ?: continue
            if (folder in live && folders.folderFor(move.to.episodeId, move.to.positionMs) == null) folders.move(move.to, folder)
            folders.removeMembership(move.from)
        }
        save(plan.rows)
    }

    private fun clearFolderIfRemoved(bookmark: Bookmark, remaining: List<Bookmark>) {
        if (remaining.none { it.episodeId == bookmark.episodeId && it.positionMs == bookmark.positionMs })
            BrinkBookmarkFolderStore(app).removeMembership(bookmark)
    }

    private fun save(rows: List<Bookmark>) {
        val json = JSONArray().apply { rows.forEach { put(JSONObject().put("episode", it.episodeId).put("position", it.positionMs).put("note", it.note)
            .apply { if (it.excerpt.isNotEmpty()) put("excerpt", it.excerpt) }) } }
        check(prefs.edit().putString("bookmarks", json.toString()).putLong("bookmarksRevision", revision() + 1).commit())
    }
}

internal fun Bookmark.matchesCapture(capture: Bookmark): Boolean =
    episodeId == capture.episodeId && kotlin.math.abs(positionMs - capture.positionMs) < 1000
