package club.cred.brink

/** Off-main search offsets refer to the exact prose rendered in a paragraph, never rewritten cues. */
internal data class BrinkTranscriptMatch(
    val paragraph: Int, val start: Int, val endExclusive: Int, val cueIndex: Int, val startMs: Long?,
)
internal data class BrinkTranscriptSearchResult(
    val document: BrinkTranscriptDocument, val query: String,
    val matches: List<BrinkTranscriptMatch>, val hasMore: Boolean,
)
internal object BrinkTranscriptSearch {
    const val MAX_MATCHES = 1000
    const val MAX_QUERY_LENGTH = 120

    fun query(raw: String): String = raw.take(MAX_QUERY_LENGTH).trim()

    fun find(document: BrinkTranscriptDocument, rawQuery: String, checkActive: () -> Unit = {}): BrinkTranscriptSearchResult {
        val query = query(rawQuery)
        if (query.isEmpty()) return BrinkTranscriptSearchResult(document, query, emptyList(), false)
        val matches = ArrayList<BrinkTranscriptMatch>()
        for (paragraph in document.paragraphs) {
            checkActive()
            val text = paragraph.phrases.joinToString(" ") { it.text }
            var offset = 0
            while (offset <= text.length - query.length) {
                checkActive()
                val start = text.indexOf(query, offset, ignoreCase = true)
                if (start < 0) break
                if (matches.size == MAX_MATCHES) return BrinkTranscriptSearchResult(document, query, matches, true)
                var phraseStart = 0
                val phrase = paragraph.phrases.firstOrNull {
                    val end = phraseStart + it.text.length
                    val contains = start < end
                    if (!contains) phraseStart = end + 1
                    contains
                }
                matches += BrinkTranscriptMatch(paragraph.index, start, start + query.length,
                    phrase?.cueIndex ?: -1, phrase?.startMs)
                // Non-overlapping results keep navigation predictable and the cap useful.
                offset = start + query.length
            }
        }
        return BrinkTranscriptSearchResult(document, query, matches, false)
    }

    fun next(index: Int, count: Int, direction: Int): Int =
        if (count <= 0) 0 else Math.floorMod(index + direction, count)
}
