package club.cred.brink

import java.text.Normalizer
import java.util.Locale

/** Literal local matching over queue metadata, with no index or retention of episode data. */
internal class BrinkQueueSearch(query: String) {
    private val terms = whitespace.split(fold(query)).filter(String::isNotEmpty).distinct()
    val isActive: Boolean get() = terms.isNotEmpty()

    fun canSort(queueSize: Int): Boolean = queueSize > 1 && !isActive

    /** Each result for this query must also satisfy the previous query's literal terms. */
    fun refines(previous: BrinkQueueSearch): Boolean = previous.terms.all { prior -> terms.any { prior in it } }

    fun matches(episode: Episode): Boolean = matches(episode.title, episode.showTitle, episode.description)

    fun matches(title: String, show: String?, description: String): Boolean {
        if (!isActive) return true
        val foldedTitle = fold(title)
        val foldedShow = fold(show.orEmpty())
        var notes: String? = null
        for (term in terms) {
            if (foldedTitle.contains(term) || foldedShow.contains(term)) continue
            val text = notes ?: fold(plainDescription(description)).also { notes = it }
            if (!text.contains(term)) return false
        }
        return true
    }

    private companion object {
        val whitespace = Regex("[\\s\\p{Z}]+")
        // Treat markup as a separator, including a tag cut short in a bounded preview.
        val tags = Regex("<[a-zA-Z/!?][^>]*(?:>|$)")
        val entities = Regex("&(?:nbsp|amp|quot|#39);", RegexOption.IGNORE_CASE)

        fun plainDescription(raw: String): String = entities.replace(tags.replace(raw, " ")) { match ->
            when (match.value.lowercase(Locale.ROOT)) {
                "&nbsp;" -> " "
                "&amp;" -> "&"
                "&quot;" -> "\""
                else -> "'"
            }
        }

        // Like directory search, fold Latin accents while preserving marks that carry meaning
        // in other scripts. Queue search keeps punctuation because each term is literal.
        fun fold(text: String): String = buildString {
            var latinBase = false
            Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).codePoints().forEach { codePoint ->
                when (Character.getType(codePoint)) {
                    Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(),
                    Character.ENCLOSING_MARK.toInt() -> if (!latinBase) appendCodePoint(codePoint)
                    else -> {
                        latinBase = if (codePoint <= 0x7F) codePoint in 'a'.code..'z'.code
                            else Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.LATIN
                        appendCodePoint(codePoint)
                    }
                }
            }
        }
    }
}
