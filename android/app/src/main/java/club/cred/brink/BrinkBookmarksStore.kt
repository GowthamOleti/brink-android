package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Shared by UI and headphone commands: every edit merges against the latest durable bank. */
internal class BrinkBookmarksStore(
    context: Context,
    private val canAuthor: () -> Boolean = { BrinkPlusAccess.unlocked.value },
) {
    private val app = context.applicationContext
    private val prefs by lazy { BrinkStorage.preferences(app, "brink-native") }
    fun revision(): Long = prefs.getLong("bookmarksRevision", 0)
    fun snapshot(): List<Bookmark> {
        val rows = JSONArray(prefs.getString("bookmarks", "[]"))
        return List(rows.length()) { index -> Bookmark.fromJson(rows.getJSONObject(index)) }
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
        if (!canAuthor()) return@transaction false
        require(bookmark.episodeId.isNotBlank() && bookmark.positionMs >= 0 && bookmark.note.length <= 20_000 && bookmark.excerpt.length <= 20_000 &&
            bookmark.title.length <= Bookmark.TITLE_MAX)
        val rows = snapshot()
        if (rows.any { it.matchesCapture(bookmark) }) return@transaction false
        save(rows + bookmark.copy(createdAt = bookmark.createdAt.takeIf { it > 0 } ?: System.currentTimeMillis()))
        true
    }
    fun edit(original: Bookmark, note: String, excerpt: String = original.excerpt, title: String = original.title) = BrinkStorage.transaction(app) {
        if (!canAuthor()) return@transaction
        require(note.length <= 20_000 && excerpt.length <= 20_000 && title.length <= Bookmark.TITLE_MAX)
        val rows = snapshot()
        val at = rows.indexOfFirst { it.sameRow(original) }
        if (at >= 0) save(rows.toMutableList().apply { set(at, rows[at].copy(note = note.trim(), excerpt = excerpt.trim(), title = title.trim())) })
    }
    /** Applies a Smart Bookmark title only while the row still has no title, so a rename made meanwhile wins. */
    fun suggestTitle(episodeId: String, positionMs: Long, title: String): Boolean = BrinkStorage.transaction(app) {
        if (!canAuthor()) return@transaction false
        val clean = title.trim().take(Bookmark.TITLE_MAX)
        val rows = snapshot()
        val at = rows.indexOfFirst { it.episodeId == episodeId && it.positionMs == positionMs }
        if (clean.isEmpty() || at < 0 || rows[at].title.isNotEmpty()) false
        else { save(rows.toMutableList().apply { set(at, rows[at].copy(title = clean)) }); true }
    }
    fun removeAll(originals: Collection<Bookmark>) = BrinkStorage.transaction(app) {
        val doomed = originals.mapTo(HashSet()) { it.episodeId to it.positionMs }
        val rows = snapshot()
        val kept = rows.filterNot { (it.episodeId to it.positionMs) in doomed }
        if (kept.size != rows.size) {
            rows.forEach { if ((it.episodeId to it.positionMs) in doomed) clearFolderIfRemoved(it, kept) }
            save(kept)
        }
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
        val at = rows.indexOfFirst { it.sameRow(original) }
        if (at >= 0) {
            val kept = rows.toMutableList().apply { removeAt(at) }
            clearFolderIfRemoved(rows[at], kept)
            save(kept)
        }
    }
    internal fun applyLinked(bookmark: Bookmark, present: Boolean, clipSeconds: Int?) = BrinkStorage.transaction(app) {
        require(bookmark.positionMs in 0..31_536_000_000L && bookmark.note.length <= 20_000 && bookmark.excerpt.length <= 20_000)
        val old = snapshot()
        val index = old.indexOfFirst { it.episodeId == bookmark.episodeId && it.positionMs == bookmark.positionMs }
        // Older clients omit clip length. Preserve explicit local choices, including Off (0).
        val previous = old.getOrNull(index)
        val bookmark = bookmark.copy(
            createdAt = previous?.createdAt ?: bookmark.createdAt,
            clipSeconds = clipSeconds ?: previous?.clipSeconds ?: bookmark.clipSeconds,
        )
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
        val json = JSONArray().apply { rows.forEach { put(it.toJson()) } }
        check(prefs.commitChanges { putString("bookmarks", json.toString()).putLong("bookmarksRevision", revision() + 1) })
    }
}

/**
 * The row a UI or headphone target names. A target without a creation time (captured before the store stamped it, or
 * from an older build) still matches its stamped row; every other field must agree, so a stale note never overwrites.
 */
internal fun Bookmark.sameRow(target: Bookmark): Boolean =
    this == target || (target.createdAt <= 0 && copy(createdAt = 0) == target)

internal fun Bookmark.matchesCapture(capture: Bookmark): Boolean =
    episodeId == capture.episodeId && kotlin.math.abs(positionMs - capture.positionMs) < 1000
