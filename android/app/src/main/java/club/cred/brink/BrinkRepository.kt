package club.cred.brink

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.ensureActive
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.util.Locale

/** Public podcast directory, publisher feeds, and durable catalog cache. */
class BrinkRepository(context: Context) {
    private val app = context.applicationContext
    private val directoryCache = BrinkDirectoryCache<List<Show>>()
    private fun encoded(value: String) = URLEncoder.encode(value, "UTF-8")
    private fun https(raw: String): String {
        val uri = URI(raw.trim())
        require(uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) { "Enter an HTTP or HTTPS feed URL" }
        require(!uri.host.isNullOrBlank() && uri.userInfo == null) { "Invalid podcast URL" }
        return URI("https", null, uri.host, if (uri.port == 80) -1 else uri.port, uri.path, uri.query, null).toASCIIString()
    }
    private fun fetch(raw: String, register: (HttpURLConnection) -> Unit = {}): String {
        var target = https(raw)
        repeat(6) {
            val connection = URI(target).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 12_000
            connection.readTimeout = 18_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Brink-Android/1.0")
            connection.setRequestProperty("Accept", "application/json, application/rss+xml, application/atom+xml, text/*;q=0.9, */*;q=0.5")
            try {
                register(connection)
                val status = connection.responseCode
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location") ?: error("Podcast redirect has no destination")
                    target = https(URI(target).resolve(location).toString())
                } else {
                    check(status in 200..299) { "Podcast server returned HTTP $status" }
                    require(connection.contentLengthLong <= GENERIC_RESPONSE_BYTES) { "Podcast metadata response is too large" }
                    return connection.inputStream.use { input ->
                        BrinkBoundedFeedInputStream(input, GENERIC_RESPONSE_BYTES).reader(Charsets.UTF_8).use { it.readText() }
                    }
                }
            } finally { connection.disconnect() }
        }
        error("Too many podcast redirects")
    }
    private fun fetchFeed(raw: String, original: Show, register: (HttpURLConnection) -> Unit): Show {
        var target = https(raw)
        val validators = app.getSharedPreferences("brink-feed-validators", Context.MODE_PRIVATE)
        val cacheKey = BrinkFeedParser.stableId(target)
        fun fingerprint(ids: Sequence<String>): String {
            val digest = java.security.MessageDigest.getInstance("SHA-256")
            ids.distinct().sorted().forEach { digest.update(it.toByteArray(Charsets.UTF_8)); digest.update(0) }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        val prior = runCatching { JSONObject(validators.getString(cacheKey, "")!!) }.getOrNull()
            ?.takeIf { original.episodes.isNotEmpty() && it.optString("catalog") == fingerprint(original.episodes.asSequence().map { ep -> ep.id }) }
        repeat(6) {
            val connection = URI(target).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 12_000
            connection.readTimeout = 18_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("User-Agent", "Brink-Android/1.0")
            connection.setRequestProperty("Accept", "application/rss+xml, application/atom+xml, application/xml, text/xml;q=0.9")
            prior?.optString("etag")?.takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("If-None-Match", it) }
            prior?.optString("modified")?.takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("If-Modified-Since", it) }
            try {
                register(connection)
                val status = connection.responseCode
                if (status == HttpURLConnection.HTTP_NOT_MODIFIED && prior != null) return original
                if (status in 300..399) {
                    val location = connection.getHeaderField("Location") ?: error("Podcast redirect has no destination")
                    target = https(URI(target).resolve(location).toString())
                } else {
                    check(status in 200..299) { "Podcast server returned HTTP $status" }
                    require(connection.contentLengthLong <= 12L * 1024 * 1024) { "Podcast response is too large" }
                    val charsetName = Regex("charset\\s*=\\s*['\"]?([^;\\s'\"]+)", RegexOption.IGNORE_CASE)
                        .find(connection.contentType.orEmpty())?.groupValues?.get(1)
                    val charset = charsetName?.let { runCatching { java.nio.charset.Charset.forName(it) }.getOrNull() } ?: Charsets.UTF_8
                    val parsed = connection.inputStream.use { input ->
                        BrinkBoundedFeedInputStream(input).reader(charset).use { BrinkFeedParser.parse(it, original) }
                    }
                    val entry = JSONObject().put("etag", connection.getHeaderField("ETag").orEmpty().take(2048))
                        .put("modified", connection.getHeaderField("Last-Modified").orEmpty().take(256))
                        .put("catalog", fingerprint((parsed.episodes.asSequence() + original.episodes.asSequence()).map { ep -> ep.id }))
                        .put("at", System.currentTimeMillis())
                    synchronized(feedValidatorLock) {
                        val editor = validators.edit().putString(cacheKey, entry.toString())
                        validators.all.entries.filter { it.key != cacheKey }.sortedBy {
                            runCatching { JSONObject(it.value as String).optLong("at") }.getOrDefault(0)
                        }.take((validators.all.size - 255).coerceAtLeast(0)).forEach { editor.remove(it.key) }
                        editor.commit()
                    }
                    return parsed
                }
            } finally { connection.disconnect() }
        }
        error("Too many podcast redirects")
    }
    fun cachedShows(): List<Show> = BrinkCatalogStore.load(app) ?: synchronized(catalogInitializationLock) {
        // A second caller may have initialized the store while this caller waited. This lock
        // only serializes first seeding; normal loading has no repository-wide DB transaction.
        BrinkCatalogStore.load(app) ?: BrinkCatalog.load(app).also { BrinkCatalogStore.save(app, it) }
    }
    fun saveShows(shows: List<Show>) { BrinkCatalogStore.save(app, shows) }
    fun episodeDetails(id: String): Episode? = BrinkCatalogStore.episode(app, id)
    suspend fun refresh(show: Show): Show = cancellablePublisherRequest { register ->
        require(show.feedUrl.isNotBlank()) { "This show has no publisher feed" }
        val fetched = fetchFeed(show.feedUrl, show, register)
        if (fetched === show) return@cancellablePublisherRequest show
        // Bound NEW publisher display text to the same limits accepted by portable backups.
        // Existing legacy records are decoded verbatim and never silently truncated.
        val updated = fetched.copy(title = boundedPublisherText(fetched.title, 20_000),
            publisher = boundedPublisherText(fetched.publisher, 20_000), category = boundedPublisherText(fetched.category, 20_000),
            description = boundedPublisherText(fetched.description, 500_000), episodes = fetched.episodes.map { episode ->
                episode.copy(title = boundedPublisherText(episode.title, 20_000), showTitle = boundedPublisherText(episode.showTitle, 20_000),
                    description = boundedPublisherText(episode.description, 500_000), notesHtml = boundedPublisherText(episode.notesHtml, 200_000))
            })
        // Retain older pages so user library IDs remain resolvable after a feed trims its history.
        updated.copy(episodes = (updated.episodes + show.episodes).distinctBy { it.id }.sortedByDescending { it.publishedAt })
    }
    suspend fun addFeed(url: String): Show = withContext(Dispatchers.IO) {
        val normalized = https(url)
        val existing = cachedShows().firstOrNull { it.feedUrl == normalized }
        refresh(existing ?: Show("feed-" + BrinkFeedParser.stableId(normalized), "Podcast", "", "Podcast", "", R.drawable.vergecast, emptyList(), normalized))
    }
    private fun searchCacheKey(query: String) = "in|40|${BrinkSearchPolicy.requestKey(query)}"
    internal fun cachedSearch(query: String): List<Show>? = directoryCache.get(searchCacheKey(query))
    internal fun clearDirectoryCache() { directoryCache.clear() }
    suspend fun search(query: String, knownShows: List<Show>? = null): List<Show> {
        if (query.trim().isEmpty()) return emptyList()
        cachedSearch(query)?.let { return it }
        val results = cancellablePublisherRequest { register ->
            directory("https://itunes.apple.com/search?term=${encoded(query.trim())}&media=podcast&entity=podcast&limit=40&country=in", register, knownShows)
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        directoryCache.put(searchCacheKey(query), results)
        return results
    }
    suspend fun discover(country: String = "in", knownShows: List<Show>? = null, force: Boolean = false): List<Show> {
        val region = country.lowercase(Locale.ROOT).takeIf { it.matches(Regex("[a-z]{2}")) } ?: "in"
        val key = "charts:$region"
        if (!force) directoryCache.get(key)?.let { return it }
        val results = cancellablePublisherRequest { register ->
            val entries = JSONObject(fetch("https://itunes.apple.com/$region/rss/toppodcasts/limit=24/json", register)).getJSONObject("feed").optJSONArray("entry") ?: JSONArray()
            val ids = (0 until entries.length()).mapNotNull { entries.optJSONObject(it)?.optJSONObject("id")?.optJSONObject("attributes")?.optString("im:id") }
            if (ids.isEmpty()) emptyList() else {
                val shows = directory("https://itunes.apple.com/lookup?id=${ids.joinToString(",")}&entity=podcast&country=$region", register, knownShows)
                shows.sortedBy { ids.indexOf(it.id.removePrefix("itunes-")) }
            }
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        directoryCache.put(key, results)
        return results
    }
    private fun directory(url: String, register: (HttpURLConnection) -> Unit = {}, knownShows: List<Show>? = null): List<Show> {
        val rows = JSONObject(fetch(url, register)).optJSONArray("results") ?: JSONArray()
        val cached = (knownShows ?: cachedShows()).associateBy { it.feedUrl }
        return (0 until rows.length()).mapNotNull { index ->
            val row = rows.getJSONObject(index)
            val feed = row.optString("feedUrl").takeIf { it.startsWith("https://") || it.startsWith("http://") } ?: return@mapNotNull null
            val old = cached[feed]
            Show(old?.id ?: "itunes-${row.optLong("collectionId")}", row.optString("collectionName"), row.optString("artistName"),
                row.optJSONArray("genres")?.optString(0) ?: "Podcast", old?.description.orEmpty(), old?.artwork ?: R.drawable.vergecast,
                old?.episodes.orEmpty(), feed, row.optString("artworkUrl600").ifBlank { row.optString("artworkUrl100") })
        }.distinctBy { it.feedUrl }
    }
    fun encodeShows(shows: List<Show>): JSONArray = JSONArray().apply { shows.forEach { put(writeShow(it)) } }
    fun decodeShows(data: JSONArray): List<Show> = List(data.length()) { readShow(data.getJSONObject(it)) }
    fun parseOpml(xml: String): List<String> = BrinkFeedParser.parseOpml(xml)

    suspend fun chapters(summary: Episode): List<Chapter> = cancellablePublisherRequest { register ->
        val episode = if (summary.detailsLoaded) summary else episodeDetails(summary.id)
            ?: error("Episode details are unavailable. Refresh the show and retry.")
        val duration = episode.durationSeconds.coerceIn(0L, Long.MAX_VALUE / 1000) * 1000
        val inline = BrinkChapterTimeline(episode.chapters, duration).chapters
        if (inline.isNotEmpty() && !BrinkChapterArtworkPolicy.needsRemoteArtwork(inline)) return@cancellablePublisherRequest inline
        val fallback = { BrinkNotesChapterPolicy.resolve(inline, episode.notesHtml, episode.description, duration) }
        val chapterUrl = BrinkChapterArtworkPolicy.resolveUrl(episode.chaptersUrl, episode.feedUrl)
        if (chapterUrl == null) return@cancellablePublisherRequest fallback()
        try {
            val publisher = BrinkChapterTimeline(parseChapters(fetch(chapterUrl, register), chapterUrl), duration).chapters
            BrinkNotesChapterPolicy.resolve(BrinkChapterArtworkPolicy.enrich(inline, publisher), episode.notesHtml, episode.description, duration)
        } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
        catch (failure: Exception) { fallback().takeIf { it.isNotEmpty() } ?: throw failure }
    }

    suspend fun transcript(episode: Episode): List<TranscriptCue> = cancellablePublisherRequest { register ->
        val file = File(app.cacheDir, "transcript-${BrinkFeedParser.stableId(episode.id)}.json")
        var lastFailure: Exception? = null
        if (file.exists()) {
            val cached = try { parseTranscript(BrinkTranscriptCache.read(file)) }
                catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (failure: Exception) { lastFailure = failure; null }
            if (!cached.isNullOrEmpty()) return@cancellablePublisherRequest cached
        }
        for (source in episode.transcriptUrls) {
            try {
                val cues = parseTranscript(fetch(source, register))
                if (cues.isNotEmpty()) {
                    BrinkTranscriptCache.write(file, cues)
                    return@cancellablePublisherRequest cues
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (failure: Exception) { lastFailure = failure }
        }
        if (lastFailure != null) throw IllegalStateException("Publisher transcript could not load. Try again later.", lastFailure)
        error("This publisher has not provided a transcript for this episode.")
    }
    companion object {
        internal const val GENERIC_RESPONSE_BYTES = 2L * 1024 * 1024
        private val catalogInitializationLock = Any()
        private val feedValidatorLock = Any()

        internal fun boundedPublisherText(value: String, maxLength: Int): String {
            require(maxLength >= 0)
            if (value.length <= maxLength) return value
            val end = if (maxLength > 0 && Character.isHighSurrogate(value[maxLength - 1]) &&
                Character.isLowSurrogate(value[maxLength])) maxLength - 1 else maxLength
            return value.substring(0, end)
        }

        /** Explicit old backup shape only; normal catalog IO uses metadata/episode rows. */
        internal fun writeShow(show: Show): JSONObject = BrinkCatalogCodec.legacyShow(show)
        internal fun readShow(row: JSONObject): Show = BrinkCatalogCodec.legacyShow(row)

        internal fun parseChapters(raw: String, baseUrl: String = ""): List<Chapter> {
            val rows = JSONObject(raw).optJSONArray("chapters") ?: JSONArray()
            return (0 until rows.length()).mapNotNull { index ->
                val row = rows.optJSONObject(index) ?: return@mapNotNull null
                val start = row.optDouble("startTime", -1.0)
                if (!start.isFinite() || start < 0 || start > Long.MAX_VALUE / 1000.0) return@mapNotNull null
                val image = sequenceOf("img", "image", "imageUrl", "imageurl").mapNotNull { key ->
                    val value = row.opt(key)
                    val url = when (value) {
                        is String -> value
                        is JSONObject -> value.optString("url").ifBlank { value.optString("src") }
                        else -> ""
                    }
                    BrinkChapterArtworkPolicy.resolveUrl(url, baseUrl)
                }.firstOrNull()
                Chapter((start * 1000).toLong(), row.optString("title").ifBlank { "Chapter ${index + 1}" }, row.optString("url"), image.orEmpty())
            }.sortedBy { it.startMs }.distinctBy { it.startMs }
        }

        fun parseTranscript(raw: String): List<TranscriptCue> {
            val text = raw.trim().removePrefix("\uFEFF")
            if (text.startsWith("{") || text.startsWith("[")) {
                val json = if (text.startsWith("[")) JSONArray(text) else JSONObject(text).let { root ->
                    root.optJSONArray("segments") ?: root.optJSONArray("transcript") ?: root.optJSONObject("transcript")?.optJSONArray("segments") ?: JSONArray()
                }
                return (0 until json.length()).mapNotNull { i ->
                    val cue = json.optJSONObject(i) ?: return@mapNotNull null
                    val words = BrinkFeedParser.clean(cue.optString("text").ifBlank { cue.optString("body") })
                    if (words.isBlank()) return@mapNotNull null
                    val start = if (cue.has("startMs")) cue.optLong("startMs") else (cue.optDouble("startTime", cue.optDouble("start", 0.0)) * 1000).toLong()
                    val end = if (cue.has("endMs")) cue.optLong("endMs") else (cue.optDouble("endTime", cue.optDouble("end", start / 1000.0 + cue.optDouble("duration", 0.0))) * 1000).toLong()
                    TranscriptCue(start.coerceAtLeast(0), end.coerceAtLeast(start), words)
                }.sortedBy { it.startMs }
            }
            val timing = Regex("(?m)^\\s*((?:\\d+:)?\\d{1,2}:\\d{2}[.,]\\d{1,3})\\s*-->\\s*((?:\\d+:)?\\d{1,2}:\\d{2}[.,]\\d{1,3})[^\\r\\n]*[\\r\\n]+")
            val matches = timing.findAll(text).toList()
            if (matches.isNotEmpty()) return matches.mapIndexedNotNull { index, match ->
                val end = if (index + 1 < matches.size) matches[index + 1].range.first else text.length
                val words = BrinkFeedParser.clean(text.substring(match.range.last + 1, end).trim().replace(Regex("\\n\\s*\\d+\\s*$"), ""))
                words.takeIf { it.isNotBlank() }?.let { TranscriptCue(BrinkFeedParser.timeMs(match.groupValues[1]), BrinkFeedParser.timeMs(match.groupValues[2]), it) }
            }
            val words = BrinkFeedParser.clean(text)
            return if (words.isBlank()) emptyList() else listOf(TranscriptCue(0, 0, words))
        }
    }
}
