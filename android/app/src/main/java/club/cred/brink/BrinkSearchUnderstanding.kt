package club.cred.brink

/**
 * Reads what a listener meant, not only what they typed: filler phrases ("that podcast about…"),
 * typos ("joe rogen"), squashed words ("hardcorehistory"), initials ("tal") and stretched letters.
 * Pure and bounded: every comparison caps its edit distance, and vocabularies are capped in size.
 * Works on [BrinkSearchPolicy.normalizedText] output (lowercase, accent-folded, single spaces).
 */
internal object BrinkSearchUnderstanding {
    private val articles = setOf("the", "a", "an")
    private val connectors = setOf("and", "or", "to", "for", "of", "in", "on", "with", "by", "about", "from", "at")
    /** Words that describe the request, not the show. Removed only from the ends of the query. */
    private val leadingFillers = listOf(
        "can you find", "can you play", "find me", "find", "search for", "search", "look for", "looking for", "i want",
        "i want to listen to", "listen to", "play", "show me", "is there a", "is there", "something about",
        "anything about", "that podcast about", "that podcast with", "that show about", "a podcast about", "a podcast on",
        "the podcast about", "podcast about", "podcasts about", "podcast on", "podcasts on", "show about", "shows about", "episode about",
        "episodes about", "episode with", "episodes with", "episode where", "podcast with", "the one with", "one with",
        "podcast called", "show called", "podcast named", "show named", "the podcast", "podcast",
    ).sortedByDescending { it.length }
    private val trailingFillers = listOf(
        "podcast", "podcasts", "pod", "pods", "podcst", "podcats", "podacst", "podcasr", "episode", "episodes", "ep",
        "eps", "full episode", "full episodes", "latest episode", "new episode", "new episodes", "rss feed",
        "on spotify", "on apple podcasts", "on apple", "on youtube", "please", "pls",
    ).sortedByDescending { it.length }

    /** Common podcast topics, so "histroy" or "phycology" can be fixed even with an empty library. */
    internal val topicWords: List<String> = """
        history science comedy crime true news politics business technology tech sports football soccer cricket
        basketball baseball tennis golf formula racing philosophy psychology economics finance money investing
        stocks crypto bitcoin meditation mindfulness health fitness nutrition diet wellness medicine mental parenting
        relationships dating marriage startup startups entrepreneur entrepreneurship marketing design programming
        software coding engineering artificial intelligence machine learning space astronomy physics biology chemistry
        climate environment nature travel food cooking wine coffee music film movies television books reading writing
        poetry art culture society religion spirituality faith christian buddhism education learning language english
        spanish french hindi japanese korean german kids children family stories storytelling fiction drama horror
        mystery scary paranormal conspiracy documentary interview interviews conversation conversations daily weekly
        morning tonight today world global international india america american british australia gaming games video
        anime fantasy career leadership management productivity habits motivation self improvement success sleep
        relaxation yoga running cycling hiking outdoors cars automotive aviation military war geography architecture
        fashion beauty lifestyle law legal justice murder detective investigation journalism media marvel podcast
        """.trim().split(Regex("\\s+"))

    private val stretched = Regex("(\\p{L})\\1{2,}")

    /** The query with request filler and stretched letters removed; the normalized query when nothing is left. */
    fun cleaned(query: String): String {
        val normalized = BrinkSearchPolicy.normalizedText(query)
        var text = normalized.replace(stretched, "$1$1")
        repeat(4) {
            val before = text
            leadingFillers.firstOrNull { text.startsWith("$it ") }?.let { text = text.removePrefix("$it ") }
            trailingFillers.firstOrNull { text.endsWith(" $it") }?.let { text = text.removeSuffix(" $it") }
            if (text == before) return@repeat
        }
        return text.trim().ifBlank { normalized }
    }

    fun allowedTypos(length: Int): Int = when { length <= 3 -> 0; length <= 5 -> 1; else -> 2 }

    /** Optimal string alignment distance (adjacent swaps count once), or [max] + 1 once it is exceeded. */
    fun distance(a: String, b: String, max: Int): Int {
        if (a == b) return 0
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        var twoBack = IntArray(b.length + 1)
        var previous = IntArray(b.length + 1) { it }
        var current = IntArray(b.length + 1)
        var previousMin = 0
        for (i in 1..a.length) {
            current[0] = i
            var rowMin = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = minOf(previous[j] + 1, current[j - 1] + 1, previous[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) value = minOf(value, twoBack[j - 2] + 1)
                current[j] = value
                if (value < rowMin) rowMin = value
            }
            // An adjacent swap reaches back two rows, so stop only when both recent rows are over budget.
            if (rowMin > max && previousMin > max) return max + 1
            previousMin = rowMin
            val recycled = twoBack; twoBack = previous; previous = current; current = recycled
        }
        return previous[b.length].coerceAtMost(max + 1)
    }

    /** How well one typed word matches one title word, 0 (no match) to 1 (same word). */
    fun wordStrength(typed: String, word: String): Float {
        if (typed == word) return 1f
        if (typed.length >= 2 && word.startsWith(typed)) return .8f
        val allowed = allowedTypos(typed.length)
        if (allowed == 0) return 0f
        if (distance(typed, word, allowed) <= allowed) return .65f
        // A typo inside a word still being typed: "podcas" → "podcast", "histo" → "historical".
        if (typed.length >= 4 && word.length > typed.length && distance(typed, word.take(typed.length), 1) <= 1) return .55f
        return 0f
    }

    private fun meaningful(words: List<String>): List<String> =
        words.filter { it !in articles && it !in connectors }.ifEmpty { words }

    /**
     * 0..1 for how well [query] names [text]; both normalized. Handles squashed words, initials and typos.
     * Every typed word must find a match for a full score; partial matches are halved.
     */
    fun match(query: String, text: String): Float {
        if (query.isBlank() || text.isBlank()) return 0f
        if (query == text) return 1f
        val words = text.split(' ')
        val typed = query.split(' ')
        val compactQuery = query.replace(" ", "")
        val compactText = words.filter { it !in articles }.joinToString("")
        if (compactQuery == compactText || compactQuery == text.replace(" ", "")) return .97f
        if (typed.size == 1 && compactQuery.length in 2..6) {
            val initials = meaningful(words).joinToString("") { it.take(1) }
            val allInitials = words.joinToString("") { it.take(1) }
            if (initials.length >= 2 && (compactQuery == initials || compactQuery == allInitials)) return .9f
        }
        if (compactQuery.length >= 5 && compactText.contains(compactQuery)) return .85f
        if (compactQuery.length >= 7 && distance(compactQuery, compactText, allowedTypos(compactQuery.length)) <=
            allowedTypos(compactQuery.length)) return .8f
        val wanted = meaningful(typed)
        var total = 0f
        var missed = 0
        for (word in wanted) {
            var best = 0f
            for (candidate in words) {
                val strength = wordStrength(word, candidate)
                if (strength > best) best = strength
                if (best == 1f) break
            }
            if (best == 0f) missed++
            total += best
        }
        val average = total / wanted.size
        return if (missed == 0) average else average * .5f * (wanted.size - missed) / wanted.size
    }

    /** A title the listener plainly meant, typos and articles aside: worth a top-result card. */
    fun namesTitle(query: String, title: String): Boolean {
        val q = query.removePrefix("the ").trim()
        val t = title.removePrefix("the ").trim()
        if (q.isEmpty() || t.isEmpty()) return false
        if (q == t || q.replace(" ", "") == t.replace(" ", "")) return true
        val budget = maxOf(1, q.length / 6).coerceAtMost(3)
        if (q.length >= 4 && distance(q, t, budget) <= budget) return true
        if (q.length < 2 || match(q, t) < .9f) return false
        // Initials name the whole title; otherwise the title's own words must all be in the query too.
        val words = title.trim().split(' ')
        val initials = setOf(words.joinToString("") { it.take(1) }, meaningful(words).joinToString("") { it.take(1) })
        return words.size >= 2 && q in initials || match(t, q) >= .6f
    }

    /**
     * Whether the first result earns the Top result card: the listener named it, or every typed word is
     * clearly in its title ("joe rogan" → The Joe Rogan Experience, "huberman" → Huberman Lab). Looser than
     * [namesTitle], which reorders results; the card only ever goes to the result already ranked first.
     */
    fun leads(query: String, title: String): Boolean {
        val q = cleaned(query)
        if (q.length < 2 || title.isBlank()) return false
        return namesTitle(q, title) || match(q, title) >= .8f
    }

    /** Distinct words worth correcting towards, capped so a large library stays cheap. */
    fun vocabulary(texts: Sequence<String>, limit: Int = 6_000): Set<String> {
        val words = LinkedHashSet<String>()
        words += topicWords
        for (text in texts) {
            for (word in BrinkSearchPolicy.normalizedText(text).split(' ')) {
                if (word.length >= 3 && word.none(Char::isDigit)) words += word
                if (words.size >= limit) return words
            }
        }
        return words
    }

    /** Splits a squashed word into known words ("joerogan" → "joe rogan"), fewest pieces first. */
    fun segment(word: String, vocabulary: Set<String>): String? {
        if (word.length < 6 || word.length > 40 || word in vocabulary) return null
        val best = arrayOfNulls<List<String>>(word.length + 1)
        best[0] = emptyList()
        for (end in 1..word.length) for (start in maxOf(0, end - 20) until end) {
            val prefix = best[start] ?: continue
            val piece = word.substring(start, end)
            if (piece.length >= 3 && piece in vocabulary || piece in shortWords) {
                val next = prefix + piece
                if (best[end] == null || next.size < best[end]!!.size) best[end] = next
            }
        }
        return best[word.length]?.takeIf { it.size >= 2 }?.joinToString(" ")
    }
    private val shortWords = setOf("a", "i", "an", "the", "of", "in", "on", "my", "me", "we", "us", "up", "go", "do", "no", "tv", "ai")

    /** The closest known word within the typo budget, or null when [word] is fine or nothing is close. */
    fun closest(word: String, vocabulary: Set<String>): String? {
        if (word in vocabulary || word.length < 4 || word.any(Char::isDigit)) return null
        val allowed = allowedTypos(word.length)
        var best: String? = null
        var bestDistance = allowed + 1
        for (candidate in vocabulary) {
            if (kotlin.math.abs(candidate.length - word.length) > allowed || candidate[0] != word[0] && bestDistance <= 1) continue
            val d = distance(word, candidate, bestDistance - 1)
            if (d < bestDistance) { best = candidate; bestDistance = d; if (d == 1 && candidate[0] == word[0]) break }
        }
        return best
    }

    /** "Did you mean" for the whole query: each unknown word fixed or split, or null when nothing changed. */
    fun correction(query: String, vocabulary: Set<String>): String? {
        val words = cleaned(query).split(' ').filter(String::isNotBlank)
        if (words.isEmpty()) return null
        val fixed = words.map { word -> segment(word, vocabulary) ?: closest(word, vocabulary) ?: word }
        return fixed.joinToString(" ").takeIf { it != words.joinToString(" ") }
    }

    /**
     * Directory queries to try after [query] came back thin, best first, without repeats:
     * the cleaned query, its spelling correction, then its leading words (often the show in "show + guest").
     */
    fun alternatives(query: String, vocabulary: Set<String>): List<String> {
        val raw = BrinkSearchPolicy.normalizedText(query)
        val cleaned = cleaned(query)
        val corrected = correction(query, vocabulary)
        val words = (corrected ?: cleaned).split(' ')
        val head = if (words.size >= 3) words.take(2).joinToString(" ") else null
        return listOfNotNull(corrected, cleaned, head).filter { it.length >= 2 && it != raw }.distinct()
    }

    /** True when the directory's answer to [query] already looks right: enough rows and a strong top match. */
    fun satisfied(query: String, titles: List<String>, minimum: Int = 3): Boolean {
        if (titles.isEmpty()) return false
        val normalized = cleaned(query)
        val best = titles.take(5).maxOf { match(normalized, BrinkSearchPolicy.normalizedText(it)) }
        return titles.size >= minimum && best >= .6f || best >= .9f
    }

    /** Character ranges in [text] whose words match the typed words, for highlighting a result title. */
    fun highlights(text: String, query: String): List<IntRange> {
        val typed = meaningful(cleaned(query).split(' ').filter(String::isNotBlank))
        if (typed.isEmpty()) return emptyList()
        val ranges = ArrayList<IntRange>()
        var index = 0
        while (index < text.length) {
            if (!Character.isLetterOrDigit(text.codePointAt(index))) { index += Character.charCount(text.codePointAt(index)); continue }
            var end = index
            while (end < text.length && Character.isLetterOrDigit(text.codePointAt(end))) end += Character.charCount(text.codePointAt(end))
            val word = BrinkSearchPolicy.normalizedText(text.substring(index, end))
            if (word.isNotEmpty() && word !in articles && word !in connectors && typed.any { wordStrength(it, word) >= .55f }) ranges += index until end
            index = end
        }
        return ranges
    }
}
