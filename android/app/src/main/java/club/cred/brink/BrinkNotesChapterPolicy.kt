package club.cred.brink

/** Notes are parsed once by the repository off-main, never during playback-position updates. */
internal object BrinkNotesChapterPolicy {
    private val chapterLine = Regex("^\\s*(?:[-*•–—]\\s*|[0-9]+[.)]\\s*)?[\\[(]?([0-9]{1,4}:[0-9]{2}(?::[0-9]{2})?)[\\])]?(?:\\s+|\\s*[-–—|]\\s*)(.+?)\\s*$")
    private val entities = mapOf("nbsp" to " ", "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "colon" to ":", "ndash" to "–", "mdash" to "—")
    fun parse(raw: String, durationMs: Long = 0): List<Chapter> {
        val text = raw.replace(Regex("(?is)<(?:script|style)\\b[^>]*>.*?</(?:script|style)\\s*>"), "")
            .replace(Regex("(?i)</?(?:p|div|li|h[1-6]|section|article|tr)\\b[^>]*>|<br\\b[^>]*>"), "\n")
            .replace(Regex("<[^>]+>"), " ")
            .replace(Regex("&(#x[0-9a-fA-F]+|#[0-9]+|[A-Za-z]+);")) { match ->
                val code = match.groupValues[1]
                if (!code.startsWith('#')) entities[code.lowercase()] ?: match.value
                else {
                    val cp = if (code.startsWith("#x", true)) code.drop(2).toIntOrNull(16) else code.drop(1).toIntOrNull()
                    if (cp != null && Character.isValidCodePoint(cp) && cp !in 0xD800..0xDFFF) String(Character.toChars(cp)) else " "
                }
            }
        val chapters = text.lineSequence().mapNotNull { line ->
            val match = chapterLine.matchEntire(line) ?: return@mapNotNull null
            val parts = match.groupValues[1].split(':').map { it.toLongOrNull() ?: return@mapNotNull null }
            if (parts.last() !in 0L..59L || (parts.size == 3 && parts[1] !in 0L..59L)) return@mapNotNull null
            val seconds = parts.fold(0L) { total, value -> total * 60 + value }
            val title = match.groupValues[2].trim().trimStart('-', '–', '—', '|', ':', ' ').trim()
            if (title.isBlank()) return@mapNotNull null
            Chapter(seconds * 1000, title)
        }.toList()
        return BrinkChapterTimeline(chapters, durationMs).chapters
    }
    fun resolve(publisher: List<Chapter>, notesHtml: String, description: String, durationMs: Long): List<Chapter> =
        BrinkChapterTimeline(publisher, durationMs).chapters.takeIf { it.isNotEmpty() }
            ?: parse(notesHtml.ifBlank { description }, durationMs)
}
