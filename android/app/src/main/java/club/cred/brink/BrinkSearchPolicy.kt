package club.cred.brink

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** Port of BrinkSearchQueryPolicy.swift and SearchViewModel's local followed-show scoring.
 * Display/provider queries keep their spelling. Only local lexical matching folds Latin accents.
 */
internal object BrinkSearchPolicy {
    private val stopWords = setOf("a", "an", "the", "and", "or", "to", "for", "of", "in", "on", "with", "by", "podcast", "podcasts", "episode", "episodes")

    private val whitespace = Regex("\\s+")
    fun requestKey(query: String): String = query.trim().replace(whitespace, " ").lowercase(Locale.ROOT)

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
    /** No per-episode word set: query words are matched as whole words in the normalized fields,
     * which is equivalent because [normalizedText] joins words with single spaces. */
    internal class EpisodeEntry(val episode: Episode, val title: String, val showTitle: String, val description: String, val category: String) {
        fun containsWord(word: String): Boolean = hasWord(title, word) || hasWord(showTitle, word) || hasWord(description, word)
    }
    /** Normalized entries for one show; reused while the catalog keeps the same Show instance. */
    internal class ShowSlot(val show: Show, val entry: ShowEntry, val episodes: List<EpisodeEntry>?)
    internal class Index(val source: List<Show>, val shows: List<ShowEntry>, val episodes: List<EpisodeEntry>, val includesEpisodes: Boolean,
        val slots: Map<String, ShowSlot>)
    private val cachedIndex = AtomicReference<Index?>()

    /** Release the library-sized index when Search closes or memory is tight; it rebuilds on demand. */
    fun clearIndex() { cachedIndex.set(null) }

    private fun hasWord(text: String, word: String): Boolean {
        var from = 0
        while (true) {
            val at = text.indexOf(word, from)
            if (at < 0) return false
            val end = at + word.length
            if ((at == 0 || text[at - 1] == ' ') && (end == text.length || text[end] == ' ')) return true
            from = at + 1
        }
    }

    /**
     * Where [needle] (a query with its spaces removed) starts in [text] when the spaces between words are
     * ignored, or -1. "hardfork" is in "hard fork" and "hard fork" is in "hardfork": listeners type a show's
     * name squashed or split, and the plain substring test only matched it as spelled. The match must start and
     * end on word breaks, so "hardfork" does not find "hard for kids". Allocation-free, so it can run over every
     * library episode on a 4 GB phone.
     */
    internal fun compactIndexOf(text: String, needle: String): Int {
        if (needle.isEmpty()) return -1
        var start = 0
        while (start < text.length) {
            if (text[start] == needle[0] && (start == 0 || text[start - 1] == ' ')) {
                var at = start
                var matched = 0
                while (at < text.length && matched < needle.length) {
                    val char = text[at++]
                    if (char == ' ') continue
                    if (char != needle[matched]) break
                    matched++
                }
                if (matched == needle.length && (at == text.length || text[at] == ' ')) return start
            }
            start++
        }
        return -1
    }

    /** The query as one run of letters for [compactIndexOf]; null when it is too short to match across words. */
    internal fun compactQuery(normalized: String): String? =
        normalized.replace(" ", "").takeIf { it.codePointCount(0, it.length) >= COMPACT_MATCH_MIN_LENGTH }

    private fun index(catalog: List<Show>, includeEpisodes: Boolean, checkActive: () -> Unit): Index {
        val previous = cachedIndex.get()
        previous?.takeIf { it.source === catalog && (!includeEpisodes || it.includesEpisodes) }?.let { return it }
        // A catalog update usually changes one show: keep every unchanged show's normalized entries.
        val reusable = previous?.slots.orEmpty()
        val slots = LinkedHashMap<String, ShowSlot>(catalog.size)
        for (show in catalog) {
            checkActive()
            val old = reusable[show.id]?.takeIf { it.show === show }
            val entry = old?.entry ?: run {
                val title = normalizedText(show.title)
                val author = normalizedText(show.publisher)
                val category = normalizedText(show.category)
                ShowEntry(show, title, author, category, normalizedTokens("$title $author $category"))
            }
            val episodes = if (!includeEpisodes) old?.episodes else old?.episodes ?: show.episodes.map { episode ->
                checkActive()
                EpisodeEntry(episode, normalizedText(episode.title), normalizedText(episode.showTitle), normalizedText(episode.description), entry.category)
            }
            slots[show.id] = ShowSlot(show, entry, episodes)
        }
        val built = slots.values
        checkActive()
        return Index(catalog, built.map { it.entry }, if (includeEpisodes) built.flatMap { it.episodes.orEmpty() } else emptyList(),
            includeEpisodes, slots).also(cachedIndex::set)
    }

    private fun showScore(entry: ShowEntry, query: String, tokens: Set<String>, compact: String?): Int {
        var score = 0
        if (entry.title == query) score += 1000
        if (entry.title.startsWith(query)) score += 650
        if (entry.title.contains(query)) score += 400
        else if (compact != null) {
            // "hardfork" names Hard Fork as plainly as "hard fork" does, so it scores as the spelled-out name.
            val at = compactIndexOf(entry.title, compact)
            if (at >= 0) score += 400 + (if (at == 0) 650 else 0) + (if (entry.title.replace(" ", "") == compact) 1000 else 0)
        }
        if (entry.author == query) score += 300
        if (entry.author.contains(query)) score += 180
        if (entry.category.contains(query)) score += 100
        score += tokens.count { it in entry.tokens } * 55
        if (score == 0 && query.length >= 2) {
            // Nothing matched as typed: try typos, squashed words and initials ("joe rogen", "hardcorehistory", "tal").
            val fuzzy = maxOf(BrinkSearchUnderstanding.match(query, entry.title), BrinkSearchUnderstanding.match(query, entry.author) * .7f)
            if (fuzzy >= FUZZY_SHOW_MIN) score = (fuzzy * 300).toInt()
        }
        return score
    }

    private fun withoutArticle(value: String): String = value.removePrefix("the ")

    fun results(query: String, category: String, catalog: List<Show>, followed: Set<String>,
        remote: List<Show>, episodeSource: (() -> Sequence<Episode>)? = null, correction: String? = null,
        includeShows: Boolean = true, checkActive: () -> Unit = {}): BrinkSearchResults {
        val normalized = normalizedText(query)
        val alias = correction?.let(::normalizedText)?.takeIf { it.isNotBlank() && it != normalized }
        if (normalized.isBlank()) return BrinkSearchResults()
        val genre = normalizedText(category)
        fun accepts(value: String) = category == "All" || value.contains(genre)
        val includeEpisodes = normalized.codePointCount(0, normalized.length) >= 2 || normalized.codePoints().anyMatch { it > 127 }
        val local = index(catalog, includeEpisodes && episodeSource == null, checkActive)
        val tokens = normalizedTokens(normalized)
        val aliasTokens = alias?.let(::normalizedTokens).orEmpty()
        // Squashed or split names ("hardfork", "pod save") still find the show and its episodes.
        val compact = compactQuery(normalized)
        val shows = if (includeShows) rankShows(normalized, alias, category, catalog, followed, remote, local, checkActive)
            else emptyList()
        val episodeEntries = when {
            !includeEpisodes -> emptySequence()
            episodeSource == null -> local.episodes.asSequence()
            else -> episodeSource().mapNotNull { episode ->
                checkActive()
                val genreKey = local.slots[episode.showId]?.entry?.category.orEmpty()
                if (!accepts(genreKey)) null else EpisodeEntry(episode, normalizedText(episode.title),
                    normalizedText(episode.showTitle), normalizedText(episode.description), genreKey)
            }
        }
        // Two letters are a substring of nearly every description; only titles match that early.
        val matchDescriptions = normalized.codePointCount(0, normalized.length) >= DESCRIPTION_MATCH_MIN_LENGTH
        // Keep only the best EPISODE_RESULT_LIMIT matches (same order as a stable full sort) so memory
        // stays bounded however large the library or short the query; count every match for the heading.
        val order = compareByDescending<RankedEpisode> { it.score }.thenByDescending { it.episode.publishedAt }.thenBy { it.index }
        val kept = java.util.PriorityQueue(EPISODE_RESULT_LIMIT + 1, order.reversed())
        var matches = 0
        episodeEntries.filter { accepts(it.category) }.forEachIndexed { index, entry ->
            checkActive()
            val titlePhrase = entry.title.contains(normalized) || compact != null && compactIndexOf(entry.title, compact) >= 0
            val showPhrase = entry.showTitle.contains(normalized) || compact != null && compactIndexOf(entry.showTitle, compact) >= 0
            val descriptionPhrase = matchDescriptions && entry.description.contains(normalized)
            val allTokens = tokens.isNotEmpty() && tokens.all(entry::containsWord)
            // The spelling fix only widens the net; it scores below the words as typed.
            val aliasMatch = !titlePhrase && !showPhrase && !descriptionPhrase && !allTokens && alias != null &&
                (entry.title.contains(alias) || entry.showTitle.contains(alias) || aliasTokens.isNotEmpty() && aliasTokens.all(entry::containsWord))
            if (!titlePhrase && !showPhrase && !descriptionPhrase && !allTokens && !aliasMatch) return@forEachIndexed
            val score = (if (aliasMatch && entry.title.contains(alias!!)) 300 else 0) + (if (entry.title == normalized) 1000 else 0) + (if (entry.title.startsWith(normalized)) 650 else 0) +
                (if (titlePhrase) 400 else 0) + (if (showPhrase) 180 else 0) + (if (descriptionPhrase) 60 else 0)
            matches++
            kept.add(RankedEpisode(entry.episode, score, index))
            if (kept.size > EPISODE_RESULT_LIMIT) kept.poll()
        }
        val episodes = kept.sortedWith(order).map { it.episode }.distinctBy { it.id }
        return BrinkSearchResults(shows, episodes, episodeMatches = maxOf(matches, episodes.size))
    }

    fun showResults(query: String, category: String, catalog: List<Show>, followed: Set<String>, remote: List<Show>,
        correction: String?, checkActive: () -> Unit): List<Show> {
        val normalized = normalizedText(query)
        if (normalized.isBlank()) return emptyList()
        val alias = correction?.let(::normalizedText)?.takeIf { it.isNotBlank() && it != normalized }
        return rankShows(normalized, alias, category, catalog, followed, remote, index(catalog, false, checkActive), checkActive)
    }

    private fun rankShows(normalized: String, alias: String?, category: String, catalog: List<Show>, followed: Set<String>,
        remote: List<Show>, local: Index, checkActive: () -> Unit): List<Show> {
        val genre = normalizedText(category)
        fun accepts(value: String) = category == "All" || value.contains(genre)
        fun identity(show: Show) = show.feedUrl.trim().ifBlank { show.id }
        val savedByFeed = catalog.associateBy(::identity)
        val tokens = normalizedTokens(normalized)
        val compact = compactQuery(normalized)
        val aliasCompact = alias?.let(::compactQuery)
        val aliasTokens = alias?.let(::normalizedTokens).orEmpty()
        val ranked = local.shows.asSequence().filter { accepts(it.category) }
            .map { checkActive(); it to maxOf(showScore(it, normalized, tokens, compact),
                alias?.let { fixed -> showScore(it, fixed, aliasTokens, aliasCompact) * 9 / 10 } ?: 0) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<ShowEntry, Int>> { it.second }.thenBy { it.first.title }).map { it.first.show }.toList()
        val personal = ranked.filter { it.id in followed }.take(2)
        // Preserve provider order and saved identity. The provider may have a newer or localized title.
        val provider = remote.map { savedByFeed[identity(it)] ?: it }.filter { accepts(normalizedText(it.category)) }
        val providerTitles = remote.groupBy(::identity) { withoutArticle(normalizedText(it.title)) }
        val fused = (personal + provider + ranked).distinctBy(::identity)
        val exactName = withoutArticle(normalized)
        val exactAlias = alias?.let(::withoutArticle)
        val tiers = fused.groupBy { show ->
            checkActive()
            val titles = listOf(withoutArticle(normalizedText(show.title))) + providerTitles[identity(show)].orEmpty()
            val prefixes = titles.flatMap(::titleParts)
            when {
                exactName in titles -> 0
                prefixes.any { it.startsWith(exactName) } -> 1
                exactAlias in prefixes || titles.any { BrinkSearchUnderstanding.namesTitle(normalized, it) ||
                    exactAlias != null && BrinkSearchUnderstanding.namesTitle(exactAlias, it) } -> 2
                else -> 3
            }
        }
        return (0..3).flatMap { tiers[it].orEmpty() }
    }

    /** Some provider titles list their Latin and Arabic names side by side. Use only the words present. */
    private fun titleParts(title: String): List<String> {
        val first = title.codePoints().filter(Character::isLetter).findFirst().orElse(-1)
        if (first < 0) return listOf(title)
        val initial = Character.UnicodeScript.of(first)
        if (initial != Character.UnicodeScript.LATIN && initial != Character.UnicodeScript.ARABIC) return listOf(title)
        val alternate = if (initial == Character.UnicodeScript.LATIN) Character.UnicodeScript.ARABIC else Character.UnicodeScript.LATIN
        val words = title.split(' ')
        var boundary = -1
        for ((index, word) in words.withIndex()) {
            val letters = word.codePoints().filter(Character::isLetter).toArray()
            if (letters.isEmpty()) continue
            val script = if (boundary >= 0 || Character.UnicodeScript.of(letters.first()) == alternate) alternate else initial
            if (letters.any { Character.UnicodeScript.of(it) != script }) return listOf(title)
            if (script == alternate && boundary < 0) boundary = index
        }
        if (boundary <= 0) return listOf(title)
        return listOf(title, words.take(boundary).joinToString(" "), words.drop(boundary).joinToString(" "))
    }

    private class RankedEpisode(val episode: Episode, val score: Int, val index: Int)
    internal const val EPISODE_RESULT_LIMIT = 200
    internal const val DESCRIPTION_MATCH_MIN_LENGTH = 3
    /** Shorter runs ("abc") would match across the word breaks of nearly any title. */
    internal const val COMPACT_MATCH_MIN_LENGTH = 5
    private const val FUZZY_SHOW_MIN = .6f
}

internal data class BrinkSearchResults(val shows: List<Show> = emptyList(), val episodes: List<Episode> = emptyList(),
    /** Every local match, including those beyond the bounded [episodes] list. */
    val episodeMatches: Int = episodes.size)

internal data class BrinkDirectorySearchKey(val query: String, val storefront: String) {
    val cacheKey get() = "$storefront|$query"

    fun canPublish(gate: BrinkSearchRequestGate, ticket: Long, state: BrinkState): Boolean =
        gate.accepts(ticket) && state.directorySearchKey == this && state.librarySettings.storefront() == storefront &&
            !state.restoring && !state.loadFailed
}

internal val BrinkState.directorySearchKey: BrinkDirectorySearchKey?
    get() = searchStorefront?.let { BrinkDirectorySearchKey(searchQuery, it) }

internal data class BrinkDirectoryShows(val rows: List<Show>, val correction: String? = null)
internal data class BrinkDirectoryAnswer(val shows: BrinkDirectoryShows, val episodes: List<BrinkRemoteEpisode>)

internal suspend fun brinkDirectorySearch(
    query: String,
    loadShows: suspend () -> BrinkDirectoryShows,
    loadEpisodes: suspend (String) -> List<BrinkRemoteEpisode>,
    onShows: (BrinkDirectoryShows) -> Unit,
): BrinkDirectoryAnswer = coroutineScope {
    suspend fun episodesFor(term: String): List<BrinkRemoteEpisode> = try {
        loadEpisodes(term)
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { emptyList() }

    val pendingEpisodes = async { episodesFor(query) }
    val shows = loadShows()
    ensureActive()
    onShows(shows)
    val typedEpisodes = pendingEpisodes.await()
    val episodes = if (typedEpisodes.isEmpty() && shows.correction != null) episodesFor(shows.correction) else typedEpisodes
    BrinkDirectoryAnswer(shows, episodes)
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
        // Expired rows stay (bounded by capacity) so [peek] can still show them; the next put replaces them.
        if (now() - entry.insertedAt >= ttlMs) return null
        return entry.value
    }
    /** The last value for [key] even past its TTL, for showing while a fresh copy loads. */
    @Synchronized fun peek(key: String): T? = rows[key]?.value
    @Synchronized fun put(key: String, value: T) {
        rows[key] = Entry(now(), value)
        while (rows.size > capacity) rows.remove(rows.keys.first())
    }
    @Synchronized fun clear() = rows.clear()
}

/** Pocket Casts search history: last 20 distinct terms, newest first, stored only on this device. */
internal object BrinkSearchHistory {
    const val MAX = 20
    private const val KEY = "searchHistory"
    fun normalize(raw: String): String? = raw.trim().replace(Regex("\\s+"), " ").takeIf { it.length in 2..200 && it.none(Char::isISOControl) }
    fun add(history: List<String>, term: String): List<String> = (listOf(term) + history.filterNot { it.equals(term, ignoreCase = true) }).take(MAX)
    fun read(context: android.content.Context): List<String> = runCatching {
        val rows = org.json.JSONArray(BrinkStorage.preferences(context, "brink-native").getString(KEY, "[]"))
        List(rows.length()) { rows.getString(it) }.mapNotNull(::normalize).distinct().take(MAX)
    }.getOrDefault(emptyList())
    fun write(context: android.content.Context, terms: List<String>) {
        check(BrinkStorage.preferences(context, "brink-native").commitChanges { putString(KEY, org.json.JSONArray(terms.take(MAX)).toString()) })
    }
}

/**
 * An episode from the directory's global episode search (Pocket Casts D01). Small: no notes, and only a short
 * plain-text [summary] for the episode page shown while the publisher feed loads.
 */
data class BrinkRemoteEpisode(val title: String, val showTitle: String, val feedUrl: String, val guid: String,
    val audio: String, val publishedAt: Long, val durationMs: Long, val artworkUrl: String, val genres: List<String>,
    val summary: String = "") {
    internal val request get() = BrinkShareLinks.Request(feedUrl, guid, audio, 0)
}

/** A directory episode's page, open under [id] before its feed is stored; [failed] once the feed could not load. */
data class BrinkPendingEpisode(val id: String, val row: BrinkRemoteEpisode, val failed: Boolean = false)

internal object BrinkRemoteEpisodes {
    const val LIMIT = 25
    const val SUMMARY_LIMIT = 600
    private val whitespace = Regex("\\s+")
    /** The ID [BrinkFeedParser] gives this episode in the feed stored at [storedFeedUrl]; null without an identity. */
    fun expectedId(storedFeedUrl: String, guid: String, audio: String): String? =
        if (guid.isBlank() && audio.isBlank()) null else BrinkFeedParser.stableId(storedFeedUrl + "|" + guid.ifBlank { audio })
    fun url(query: String, storefront: String): String =
        "https://itunes.apple.com/search?term=${java.net.URLEncoder.encode(query.trim(), "UTF-8")}&media=podcast&entity=podcastEpisode&limit=$LIMIT&country=$storefront"
    /** Parses Apple's episode search; rows without an HTTPS feed or a guid/audio to match later are dropped. */
    fun parse(json: String): List<BrinkRemoteEpisode> {
        val rows = org.json.JSONObject(json).optJSONArray("results") ?: return emptyList()
        return (0 until minOf(rows.length(), LIMIT * 2)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val kind = row.optString("kind")
            if (if (kind.isNotBlank()) kind != "podcast-episode" else row.optString("wrapperType") != "podcastEpisode") return@mapNotNull null
            val feed = row.optString("feedUrl").takeIf { it.startsWith("https://") } ?: return@mapNotNull null
            val guid = row.optString("episodeGuid").take(2_000)
            val audio = row.optString("episodeUrl").takeIf { it.startsWith("https://") }.orEmpty()
            if (guid.isBlank() && audio.isBlank()) return@mapNotNull null
            val title = row.optString("trackName").trim().take(300).ifBlank { return@mapNotNull null }
            val published = runCatching { java.time.Instant.parse(row.optString("releaseDate")).toEpochMilli() }.getOrDefault(0L)
            val genres = row.optJSONArray("genres")?.let { list -> (0 until list.length()).mapNotNull { i ->
                list.optJSONObject(i)?.optString("name")?.takeIf(String::isNotBlank) ?: list.optString(i).takeIf { it.isNotBlank() && !it.startsWith("{") } } }.orEmpty()
            // Apple's descriptions are plain text; a short cap keeps 25 rows small on a 4 GB phone.
            val summary = row.optString("shortDescription").ifBlank { row.optString("description") }.trim()
                .replace(whitespace, " ").take(SUMMARY_LIMIT).dropLastWhile(Character::isHighSurrogate).trimEnd()
            BrinkRemoteEpisode(title, row.optString("collectionName").trim().take(300), feed, guid, audio, published,
                row.optLong("trackTimeMillis").coerceAtLeast(0), row.optString("artworkUrl600").ifBlank { row.optString("artworkUrl160") }
                    .takeIf { it.startsWith("https://") }.orEmpty(), genres, summary)
        }.distinctBy { it.feedUrl + "|" + it.guid.ifBlank { it.audio } }.take(LIMIT)
    }
    /** Drops directory rows already shown from the library, and applies the category chip. */
    fun visible(rows: List<BrinkRemoteEpisode>, local: List<Episode>, category: String): List<BrinkRemoteEpisode> {
        val guids = local.mapTo(HashSet()) { it.guid }; val audios = local.mapTo(HashSet()) { it.audio }
        return rows.filter { (it.guid.isBlank() || it.guid !in guids) && (it.audio.isBlank() || it.audio !in audios) &&
            (category == "All" || it.genres.any { genre -> genre.contains(category, ignoreCase = true) }) }
    }
}
