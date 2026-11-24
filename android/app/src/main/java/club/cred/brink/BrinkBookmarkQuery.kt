package club.cred.brink

import club.cred.brink.thirdparty.PocketBookmarkEntry
import java.util.Locale
import java.util.PriorityQueue

internal data class BrinkBookmarkQuery(
    val showId: String? = null, val text: String = "", val notesOnly: Boolean = false,
    val sort: BrinkBookmarkSort = BrinkBookmarkSort.Newest,
)
internal data class BrinkBookmarkKey(val index: Int, val positionMs: Long, val show: String, val episode: String)
internal data class BrinkBookmarkPage(
    val entries: List<PocketBookmarkEntry> = emptyList(), val total: Int = 0, val next: BrinkBookmarkKey? = null,
)

/** Scan lightweight previews on IO; retain at most one page plus a 32-preview read cache. */
internal object BrinkBookmarkQueries {
    const val PAGE_SIZE = 40
    private data class Candidate(val entry: PocketBookmarkEntry, val key: BrinkBookmarkKey)

    fun page(bookmarks: List<Bookmark>, query: BrinkBookmarkQuery, after: BrinkBookmarkKey? = null,
        readPreview: (String) -> Episode?, checkActive: () -> Unit = {}): BrinkBookmarkPage {
        fun compare(a: BrinkBookmarkKey, b: BrinkBookmarkKey): Int = when (query.sort) {
            BrinkBookmarkSort.Newest -> b.index.compareTo(a.index)
            BrinkBookmarkSort.Oldest -> a.index.compareTo(b.index)
            BrinkBookmarkSort.Timestamp -> compareValuesBy(a, b, { it.show }, { it.episode }, { it.positionMs }, { it.index })
        }
        val order = Comparator<Candidate> { a, b -> compare(a.key, b.key) }
        val retained = PriorityQueue(PAGE_SIZE, order.reversed())
        val cache = object : LinkedHashMap<String, Episode?>(32, .75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Episode?>?): Boolean = size > 32
        }
        val term = query.text.trim()
        var total = 0; var remaining = 0
        bookmarks.forEachIndexed { index, bookmark ->
            checkActive()
            if (query.notesOnly && bookmark.note.isBlank()) return@forEachIndexed
            val episode = if (cache.containsKey(bookmark.episodeId)) cache[bookmark.episodeId]
                else readPreview(bookmark.episodeId).also { cache[bookmark.episodeId] = it }
            check(episode == null || episode.id == bookmark.episodeId && !episode.detailsLoaded &&
                episode.notesHtml.isEmpty() && episode.chapters.isEmpty()) { "Bookmarks require lightweight matching previews" }
            if (query.showId != null && episode?.showId != query.showId) return@forEachIndexed
            if (term.isNotEmpty() && sequenceOf(bookmark.note, bookmark.excerpt, episode?.title.orEmpty(), episode?.showTitle.orEmpty())
                    .none { it.contains(term, ignoreCase = true) }) return@forEachIndexed
            total++
            val key = BrinkBookmarkKey(index, bookmark.positionMs, episode?.showTitle.orEmpty().lowercase(Locale.ROOT),
                episode?.title.orEmpty().lowercase(Locale.ROOT))
            if (after != null && compare(key, after) <= 0) return@forEachIndexed
            remaining++
            val candidate = Candidate(PocketBookmarkEntry(index, bookmark, episode), key)
            if (retained.size < PAGE_SIZE) retained.add(candidate)
            else if (order.compare(candidate, retained.peek()) < 0) { retained.poll(); retained.add(candidate) }
        }
        val sorted = retained.sortedWith(order)
        return BrinkBookmarkPage(sorted.map { it.entry }, total, sorted.lastOrNull()?.key?.takeIf { remaining > sorted.size })
    }
}
