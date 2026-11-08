package club.cred.brink

/** Main-thread metadata fallback for an active item outside the library's visible preview window. */
internal class BrinkPlaybackPreviewCache(private val capacity: Int = 8) {
    data class Source(val epoch: Long, val libraryRevision: Long)
    private var source: Source? = null
    private val entries = LinkedHashMap<String, Episode>()
    init { require(capacity in 1..16) }
    private fun align(value: Source) { if (value != source) { entries.clear(); source = value } }
    fun get(id: String, source: Source): Episode? { align(source); return entries[id] }
    fun put(episode: Episode, source: Source) {
        align(source)
        // Detail bodies and inline chapters are fetched separately only when the player needs them.
        val preview = episode.copy(description = episode.description.take(1024), notesHtml = "", chapters = emptyList(), detailsLoaded = false)
        entries.remove(episode.id); entries[episode.id] = preview
        while (entries.size > capacity) entries.remove(entries.keys.first())
    }
}
