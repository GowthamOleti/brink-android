package club.cred.brink

import java.util.Locale

/** iPhone "All bookmarks / With saved text / Without saved text". Saved text is the note or the transcript excerpt. */
enum class BrinkSavedTextFilter { All, WithText, WithoutText;
    fun matches(bookmark: Bookmark): Boolean {
        val hasText = bookmark.note.isNotBlank() || bookmark.excerpt.isNotBlank()
        return when (this) { All -> true; WithText -> hasText; WithoutText -> !hasText }
    }
}

internal data class BrinkBookmarkQuery(
    val showId: String? = null, val text: String = "", val savedText: BrinkSavedTextFilter = BrinkSavedTextFilter.All,
    val sort: BrinkBookmarkSort = BrinkBookmarkSort.Newest, val folderId: String? = null,
)

/** An ordered index into the saved bookmarks. Neither episode previews nor notes are copied into it. */
internal object BrinkBookmarkQueries {
    private data class OrderKey(val index: Int, val positionMs: Long, val show: String, val publishedAt: Long, val episode: String)

    /** Every word must appear in the title, note, excerpt, episode or show; case and accents are ignored. */
    fun terms(text: String): List<String> = BrinkSettingsSearch.fold(text.trim()).split(Regex("\\s+")).filter(String::isNotEmpty)

    fun matches(terms: List<String>, bookmark: Bookmark, episode: Episode?): Boolean {
        if (terms.isEmpty()) return true
        val fields = listOf(bookmark.title, bookmark.note, bookmark.excerpt, episode?.title.orEmpty(), episode?.showTitle.orEmpty())
            .map(BrinkSettingsSearch::fold)
        return terms.all { term -> fields.any { it.contains(term) } }
    }

    fun index(bookmarks: List<Bookmark>, query: BrinkBookmarkQuery,
        readPreview: (String) -> Episode?, checkActive: () -> Unit = {},
        folderFor: (Bookmark) -> String? = { null }): IntArray {
        val terms = terms(query.text)
        val keyed = query.sort == BrinkBookmarkSort.Timestamp || query.sort == BrinkBookmarkSort.Episode
        val needsPreviews = query.sort == BrinkBookmarkSort.Episode || query.showId != null || terms.isNotEmpty()
        val cache = object : LinkedHashMap<String, Episode?>(32, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Episode?>?): Boolean = size > 32
        }
        val orderKeys = if (keyed) ArrayList<OrderKey>() else null
        val indices = if (keyed) null else IntArray(bookmarks.size)
        var count = 0
        for (order in bookmarks.indices) {
            checkActive()
            val index = if (query.sort == BrinkBookmarkSort.Newest) bookmarks.lastIndex - order else order
            val bookmark = bookmarks[index]
            if (!query.savedText.matches(bookmark)) continue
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
            if (!matches(terms, bookmark, episode)) continue
            if (indices != null) indices[count++] = index
            else orderKeys?.add(OrderKey(index, bookmark.positionMs,
                episode?.showTitle.orEmpty().lowercase(Locale.ROOT), episode?.publishedAt ?: 0L, bookmark.episodeId))
        }
        if (indices != null) return if (count == indices.size) indices else indices.copyOf(count)
        val keys = requireNotNull(orderKeys)
        if (query.sort == BrinkBookmarkSort.Timestamp) keys.sortWith(compareBy(OrderKey::positionMs, OrderKey::index))
        // Episode: show A–Z, then that show's newest episode first, then each moment in listening order.
        else keys.sortWith(compareBy<OrderKey> { it.show }.thenByDescending { it.publishedAt }
            .thenBy { it.episode }.thenBy { it.positionMs }.thenBy { it.index })
        checkActive()
        return IntArray(keys.size) { keys[it].index }
    }
}
