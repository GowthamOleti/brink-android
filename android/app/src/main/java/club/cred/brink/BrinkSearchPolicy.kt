package club.cred.brink

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** Port of BrinkSearchQueryPolicy.swift and SearchViewModel's local followed-show scoring.
 * Display/provider queries keep their spelling. Only local lexical matching folds Latin accents.
 */
internal object BrinkSearchPolicy {
    private val stopWords = setOf("a", "an", "the", "and", "or", "to", "for", "of", "in", "on", "with", "by", "podcast", "podcasts", "episode", "episodes")

    fun requestKey(query: String): String = query.trim().replace(Regex("\\s+"), " ").lowercase(Locale.ROOT)

    fun normalizedText(value: String): String {
        val folded = StringBuilder()
        var latinBase = false
        Normalizer.normalize(value, Normalizer.Form.NFKC).codePoints().forEach { cp ->
            if (isMark(cp)) {
                if (!latinBase) folded.appendCodePoint(cp)
                return@forEach
            }
            latinBase = isLatinLetter(cp)
            if (cp <= 127) folded.appendCodePoint(cp)
            else if (latinBase) {
                Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFD).codePoints().filter { !isMark(it) }.forEach { folded.appendCodePoint(it) }
            } else folded.appendCodePoint(cp)
        }
        val words = ArrayList<String>()
        val word = StringBuilder()
        fun finish() {
            if (word.isNotEmpty()) {
                words += Normalizer.normalize(word.toString(), Normalizer.Form.NFC)
                word.setLength(0)
            }
        }
        folded.toString().lowercase(Locale.ROOT).codePoints().forEach { cp ->
            if (Character.isLetterOrDigit(cp) || (isMark(cp) && word.isNotEmpty())) word.appendCodePoint(cp) else finish()
        }
        finish()
        return words.joinToString(" ")
    }

    fun keywordTokens(query: String): Set<String> = normalizedTokens(normalizedText(query))
    private fun normalizedTokens(text: String): Set<String> = text.split(' ').filter {
        it.isNotEmpty() && it !in stopWords && (it.codePointCount(0, it.length) >= 2 || it.codePoints().anyMatch { cp -> cp > 127 })
    }.toSet()

    private fun isMark(cp: Int): Boolean = when (Character.getType(cp)) {
        Character.NON_SPACING_MARK.toInt(), Character.COMBINING_SPACING_MARK.toInt(), Character.ENCLOSING_MARK.toInt() -> true
        else -> false
    }
    private fun isLatinLetter(cp: Int): Boolean = Character.isLetter(cp) &&
        (cp in 65..90 || cp in 97..122 || cp in 0x00C0..0x024F || cp in 0x1E00..0x1EFF)

    internal data class ShowEntry(val show: Show, val title: String, val author: String, val category: String, val tokens: Set<String>)
    internal data class EpisodeEntry(val episode: Episode, val title: String, val showTitle: String, val description: String, val category: String, val tokens: Set<String>)
    internal data class Index(val source: List<Show>, val shows: List<ShowEntry>, val episodes: List<EpisodeEntry>, val includesEpisodes: Boolean)
    private val cachedIndex = AtomicReference<Index?>()

    private fun index(catalog: List<Show>, includeEpisodes: Boolean, checkActive: () -> Unit): Index {
        cachedIndex.get()?.takeIf { it.source === catalog && (!includeEpisodes || it.includesEpisodes) }?.let { return it }
        val shows = catalog.map { show ->
            checkActive()
            val title = normalizedText(show.title)
            val author = normalizedText(show.publisher)
            val category = normalizedText(show.category)
            ShowEntry(show, title, author, category, normalizedTokens("$title $author $category"))
        }
        val episodes = if (!includeEpisodes) emptyList() else catalog.flatMap { show ->
            val category = normalizedText(show.category)
            show.episodes.map { episode ->
                checkActive()
                val title = normalizedText(episode.title)
                val showTitle = normalizedText(episode.showTitle)
                val description = normalizedText(episode.description)
                EpisodeEntry(episode, title, showTitle, description, category, normalizedTokens("$title $showTitle $description"))
            }
        }
        checkActive()
        return Index(catalog, shows, episodes, includeEpisodes).also(cachedIndex::set)
    }

    private fun showScore(entry: ShowEntry, query: String, tokens: Set<String>): Int {
        var score = 0
        if (entry.title == query) score += 1000
        if (entry.title.startsWith(query)) score += 650
        if (entry.title.contains(query)) score += 400
        if (entry.author == query) score += 300
        if (entry.author.contains(query)) score += 180
        if (entry.category.contains(query)) score += 100
        score += tokens.count { it in entry.tokens } * 55
        return score
    }

    fun results(query: String, category: String, catalog: List<Show>, followed: Set<String>,
        remote: List<Show>, discoveries: List<Show>, checkActive: () -> Unit = {}): BrinkSearchResults {
        val normalized = normalizedText(query)
        val genre = normalizedText(category)
        fun accepts(value: String) = category == "All" || value.contains(genre)
        fun identity(show: Show) = show.feedUrl.trim().ifBlank { show.id }
        val savedByFeed = catalog.associateBy(::identity)
        if (normalized.isBlank()) {
            val rows = (discoveries.map { savedByFeed[identity(it)] ?: it } + catalog.filter { it.id in followed })
                .distinctBy(::identity).filter { accepts(normalizedText(it.category)) }
            return BrinkSearchResults(rows, emptyList())
        }
        val includeEpisodes = normalized.codePointCount(0, normalized.length) >= 2 || normalized.codePoints().anyMatch { it > 127 }
        val local = index(catalog, includeEpisodes, checkActive)
        val tokens = normalizedTokens(normalized)
        val ranked = local.shows.asSequence().filter { accepts(it.category) }
            .map { checkActive(); it to showScore(it, normalized, tokens) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<ShowEntry, Int>> { it.second }.thenBy { it.first.title }).map { it.first.show }.toList()
        val personal = ranked.filter { it.id in followed }.take(2)
        // Preserve the provider's relevance order instead of the durable catalog's insertion order.
        val provider = remote.map { savedByFeed[identity(it)] ?: it }.filter { accepts(normalizedText(it.category)) }
        val shows = (personal + provider + ranked).distinctBy(::identity)
        val episodes = (if (includeEpisodes) local.episodes.asSequence() else emptySequence()).filter { accepts(it.category) }.mapNotNull { entry ->
            checkActive()
            val titlePhrase = entry.title.contains(normalized)
            val showPhrase = entry.showTitle.contains(normalized)
            val descriptionPhrase = entry.description.contains(normalized)
            val allTokens = tokens.isNotEmpty() && entry.tokens.containsAll(tokens)
            if (!titlePhrase && !showPhrase && !descriptionPhrase && !allTokens) return@mapNotNull null
            val score = (if (entry.title == normalized) 1000 else 0) + (if (entry.title.startsWith(normalized)) 650 else 0) +
                (if (titlePhrase) 400 else 0) + (if (showPhrase) 180 else 0) + (if (descriptionPhrase) 60 else 0)
            entry.episode to score
        }.sortedWith(compareByDescending<Pair<Episode, Int>> { it.second }.thenByDescending { it.first.publishedAt })
            .map { it.first }.distinctBy { it.id }.toList()
        return BrinkSearchResults(shows, episodes)
    }
}

internal data class BrinkSearchResults(val shows: List<Show> = emptyList(), val episodes: List<Episode> = emptyList())

/** Invoke from produceState/LaunchedEffect, keyed by inputs rather than playback-position ticks. */
internal suspend fun deriveBrinkSearchResults(query: String, category: String, catalog: List<Show>, followed: Set<String>,
    remote: List<Show>, discoveries: List<Show>): BrinkSearchResults = withContext(Dispatchers.Default) {
    val context = currentCoroutineContext()
    BrinkSearchPolicy.results(query, category, catalog, followed, remote, discoveries) { context.ensureActive() }
}

/** Same-query retries cannot accept an old A→B→A response. Main-thread callers own this gate. */
internal class BrinkSearchRequestGate {
    private var generation = 0L
    fun advance(): Long = ++generation
    fun accepts(ticket: Long): Boolean = ticket == generation
    fun acceptsFailure(ticket: Long, failure: Throwable): Boolean = accepts(ticket) && failure !is kotlinx.coroutines.CancellationException
}

/** Bounded session-only directory cache; failed/cancelled requests are never inserted. */
internal class BrinkDirectoryCache<T>(private val capacity: Int = 40, private val ttlMs: Long = 180_000,
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }) {
    private data class Entry<T>(val insertedAt: Long, val value: T)
    private val rows = LinkedHashMap<String, Entry<T>>(capacity, .75f, true)
    @Synchronized fun get(key: String): T? {
        val entry = rows[key] ?: return null
        if (now() - entry.insertedAt >= ttlMs) { rows.remove(key); return null }
        return entry.value
    }
    @Synchronized fun put(key: String, value: T) {
        rows[key] = Entry(now(), value)
        while (rows.size > capacity) rows.remove(rows.keys.first())
    }
    @Synchronized fun clear() = rows.clear()
}
