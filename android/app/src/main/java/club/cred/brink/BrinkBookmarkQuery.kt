package club.cred.brink

import java.util.Locale

internal data class BrinkBookmarkQuery(
    val showId: String? = null, val text: String = "", val notesOnly: Boolean = false,
    val sort: BrinkBookmarkSort = BrinkBookmarkSort.Newest, val folderId: String? = null,
)

/** An ordered index into the saved bookmarks. Neither episode previews nor notes are copied into it. */
internal object BrinkBookmarkQueries {
    private data class TimestampKey(val index: Int, val positionMs: Long, val show: String, val episode: String)

    fun index(bookmarks: List<Bookmark>, query: BrinkBookmarkQuery,
        readPreview: (String) -> Episode?, checkActive: () -> Unit = {},
        folderFor: (Bookmark) -> String? = { null }): IntArray {
        val term = query.text.trim()
        val sortedByTimestamp = query.sort == BrinkBookmarkSort.Timestamp
        val needsPreviews = sortedByTimestamp || query.showId != null || term.isNotEmpty()
        val cache = object : LinkedHashMap<String, Episode?>(32, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Episode?>?): Boolean = size > 32
        }
        val timestampKeys = if (sortedByTimestamp) ArrayList<TimestampKey>() else null
        val indices = if (sortedByTimestamp) null else IntArray(bookmarks.size)
        var count = 0
        for (order in bookmarks.indices) {
            checkActive()
            val index = if (query.sort == BrinkBookmarkSort.Newest) bookmarks.lastIndex - order else order
            val bookmark = bookmarks[index]
            if (query.notesOnly && bookmark.note.isBlank()) continue
            if (query.folderId != null && folderFor(bookmark) != query.folderId) continue
            val episode = when {
                !needsPreviews -> null
                cache.containsKey(bookmark.episodeId) -> cache[bookmark.episodeId]
                else -> readPreview(bookmark.episodeId).also { preview ->
                    check(preview == null || preview.id == bookmark.episodeId && !preview.detailsLoaded &&
                        preview.notesHtml.isEmpty() && preview.chapters.isEmpty()) { "Bookmarks require lightweight matching previews" }
                    cache[bookmark.episodeId] = preview
                }
            }
            if (query.showId != null && episode?.showId != query.showId) continue
            if (term.isNotEmpty() && sequenceOf(bookmark.note, bookmark.excerpt, episode?.title.orEmpty(), episode?.showTitle.orEmpty())
                    .none { it.contains(term, ignoreCase = true) }) continue
            if (indices != null) indices[count++] = index
            else timestampKeys?.add(TimestampKey(index, bookmark.positionMs,
                episode?.showTitle.orEmpty().lowercase(Locale.ROOT), episode?.title.orEmpty().lowercase(Locale.ROOT)))
        }
        if (indices != null) return if (count == indices.size) indices else indices.copyOf(count)
        val keys = requireNotNull(timestampKeys)
        keys.sortWith(compareBy(TimestampKey::show, TimestampKey::episode, TimestampKey::positionMs, TimestampKey::index))
        checkActive()
        return IntArray(keys.size) { keys[it].index }
    }
}
