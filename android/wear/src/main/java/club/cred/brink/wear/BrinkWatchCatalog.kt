package club.cred.brink.wear

import club.cred.brink.wear.protocol.BrinkRemoteEpisode
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.SAXParserFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

internal fun watchHttps(raw: String): String? = runCatching {
    val value = raw.trim().substringBefore('#')
    require(value.length in 1..2048)
    val uri = URI(value)
    require(!uri.host.isNullOrBlank() && uri.userInfo == null && value.none(Char::isISOControl))
    when (uri.scheme?.lowercase(Locale.ROOT)) {
        "https" -> value
        "http" -> "https:" + value.substringAfter(':')
        else -> null
    }
}.getOrNull()

internal fun watchDigest(value: String): String = MessageDigest.getInstance("SHA-256")
    .digest(value.toByteArray()).joinToString("") { "%02x".format(Locale.ROOT, it) }

/** [artwork] is only ever a small cover link used to derive two colours; no image is kept. */
internal data class WatchPodcast(val feed: String, val title: String, val author: String = "", val artwork: String = "") {
    val key get() = feed.trimEnd('/').lowercase(Locale.ROOT)

    fun wire() = JSONObject().put("kind", "follow").put("feedURL", feed).put("title", title)
        .put("artistName", author).put("artworkURL", artwork).put("genres", org.json.JSONArray()).put("itunesID", 0)
        .put("followedAt", Instant.now().toString())
}

internal data class WatchPodcastEpisode(
    val podcast: WatchPodcast, val audio: String, val guid: String, val title: String,
    val durationMs: Long = 0, val publishedMs: Long = 0, val mimeType: String = "",
) {
    val id get() = "resume:" + watchDigest(audio)
    val canDownload get() = !audio.substringBefore('?').endsWith(".m3u8", true) && !mimeType.contains("mpegurl", true)
    fun remote() = BrinkRemoteEpisode(id, title.take(200), podcast.title.take(160), durationMs, audio)
    fun wire(position: Long, complete: Boolean) = JSONObject().put("kind", "linked-resume-v1")
        .put("feedURL", podcast.feed).put("audioURL", audio).put("id", guid.ifBlank { audio }).put("guid", guid)
        .put("title", title).put("podcastTitle", podcast.title).put("duration", durationMs / 1000)
        .put("enclosureType", mimeType).put("publishedAt", publishedMs / 1000.0 - 978307200.0)
        .put("positionMs", position).put("completed", complete)

    companion object {
        fun fromWire(row: JSONObject): WatchPodcastEpisode? {
            val feed = watchHttps(row.optString("feedURL")) ?: return null
            val audio = watchHttps(row.optString("audioURL")) ?: return null
            return WatchPodcastEpisode(WatchPodcast(feed, row.optString("podcastTitle").take(160).ifBlank { feed }),
                audio, row.optString("guid").take(512), row.optString("title").take(200).ifBlank { audio },
                row.optLong("duration").coerceIn(0, 2_678_400) * 1000,
                ((row.optDouble("publishedAt", -978307200.0) + 978307200.0) * 1000).toLong().coerceAtLeast(0),
                row.optString("enclosureType").take(100))
        }
    }
}

internal data class WatchFeedPage(val podcast: WatchPodcast, val episodes: List<WatchPodcastEpisode>, val more: Boolean)

internal object BrinkWatchCatalog {
    const val PAGE_SIZE = 30
    private const val DIRECTORY_BYTES = 512 * 1024
    private const val FEED_BYTES = 16 * 1024 * 1024
    private const val COVER_BYTES = 512 * 1024
    private val region: String get() = Locale.getDefault().country.lowercase(Locale.ROOT)
        .takeIf { it.matches(Regex("[a-z]{2}")) } ?: "us"

    suspend fun discover(): List<WatchPodcast> {
        val region = region
        val chart = json("https://itunes.apple.com/$region/rss/toppodcasts/limit=24/json")
        val entries = chart.optJSONObject("feed")?.optJSONArray("entry") ?: return emptyList()
        val ids = (0 until minOf(entries.length(), 24)).mapNotNull { index ->
            entries.optJSONObject(index)?.optJSONObject("id")?.optJSONObject("attributes")
                ?.optString("im:id")?.takeIf { it.matches(Regex("[0-9]{1,18}")) }
        }
        if (ids.isEmpty()) return emptyList()
        val rank = ids.withIndex().associate { it.value to it.index }
        return directory(json("https://itunes.apple.com/lookup?id=${ids.joinToString(",")}&entity=podcast&country=$region"), rank)
    }

    suspend fun search(query: String): List<WatchPodcast> {
        val input = query.trim()
        val feed = if (input.startsWith("https://", true) || input.startsWith("http://", true)) watchHttps(input) else null
        if (feed != null) return listOf(page(WatchPodcast(feed, feed), 0).podcast)
        val term = input.take(160)
        if (term.isEmpty()) return emptyList()
        val encoded = URLEncoder.encode(term, "UTF-8")
        return directory(json("https://itunes.apple.com/search?term=$encoded&media=podcast&entity=podcast&limit=30&country=$region"))
    }

    suspend fun page(podcast: WatchPodcast, offset: Int): WatchFeedPage = get(podcast.feed, FEED_BYTES) { input, resolved ->
        parseFeed(input, podcast, offset, resolved)
    }

    /** The feed's cover link, read from the channel header only: the stream stops at the first episode. */
    suspend fun cover(feed: String): String = get(feed, COVER_BYTES) { input, resolved -> parseCover(input, resolved) }

    private fun directory(document: JSONObject, rank: Map<String, Int> = emptyMap()): List<WatchPodcast> {
        val rows = document.optJSONArray("results") ?: return emptyList()
        return (0 until minOf(rows.length(), 40)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val feed = watchHttps(row.optString("feedUrl")) ?: return@mapNotNull null
            val title = row.optString("collectionName", row.optString("trackName")).trim().take(160)
            if (title.isBlank()) return@mapNotNull null
            val artwork = watchHttps(row.optString("artworkUrl100").ifBlank { row.optString("artworkUrl60") }).orEmpty()
            (rank[row.optString("collectionId")] ?: index) to WatchPodcast(feed, title, row.optString("artistName").take(160), artwork)
        }.sortedBy { it.first }.map { it.second }.distinctBy { it.key }
    }

    private suspend fun json(url: String) = get(url, DIRECTORY_BYTES) { input, _ -> JSONObject(input.reader().readText()) }

    internal suspend fun <T> get(url: String, maxBytes: Int, read: (InputStream, String) -> T): T =
        withContext(Dispatchers.IO) {
            val scope = currentCoroutineContext()
            var target = watchHttps(url) ?: throw IOException("Unsupported network address")
            repeat(8) {
                scope.ensureActive()
                val connection = openWatchConnection(target)
                try {
                    val code = connection.responseCode
                    if (code in setOf(301, 302, 303, 307, 308)) {
                        val location = connection.getHeaderField("Location") ?: throw IOException("Missing redirect")
                        // Reject a downgrade at every redirect hop.
                        val next = URI(target).resolve(location)
                        if (!next.scheme.equals("https", true)) throw IOException("Insecure redirect")
                        target = watchHttps(next.toString()) ?: throw IOException("Invalid redirect")
                    } else {
                        if (code !in 200..299) throw IOException("Podcast server returned HTTP $code")
                        return@withContext connection.inputStream.use { read(WatchBoundedInput(it, maxBytes) { scope.ensureActive() }, target) }
                    }
                } finally { connection.disconnect() }
            }
            throw IOException("Too many redirects")
        }

    private class PageComplete : SAXException()

    /** `<itunes:image href>`, else RSS `<image><url>`; empty when the channel names no cover before its first item. */
    internal fun parseCover(input: InputStream, resolved: String): String {
        var href = ""
        var url = ""
        var depth = 0
        var imageDepth = 0
        var text: StringBuilder? = null
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
                val tag = localName.ifBlank { qName.substringAfter(':') }.lowercase(Locale.ROOT)
                depth++
                when {
                    tag in setOf("item", "entry") -> throw PageComplete()
                    tag == "image" && depth in 2..3 && imageDepth == 0 -> {
                        attrs.getValue("href")?.takeIf(String::isNotBlank)?.let { href = it.trim(); throw PageComplete() }
                        imageDepth = depth
                    }
                    tag == "url" && imageDepth > 0 && depth == imageDepth + 1 -> text = StringBuilder()
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                text?.let { if (it.length < 2048) it.append(ch, start, minOf(length, 2048 - it.length)) }
            }
            override fun endElement(uri: String, localName: String, qName: String) {
                text?.let { if (url.isEmpty()) url = it.toString().trim(); text = null }
                if (depth == imageDepth) imageDepth = 0
                depth--
            }
        }
        val xml = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }.newSAXParser().xmlReader
        xml.contentHandler = handler
        xml.errorHandler = handler
        xml.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External XML is disabled") }
        try { xml.parse(InputSource(NoXmlDeclarations(input))) } catch (_: PageComplete) { /* The header is enough. */ }
        return href.ifEmpty { url }.takeIf(String::isNotEmpty)
            ?.let { runCatching { watchHttps(URI(resolved).resolve(it).toString()) }.getOrNull() }.orEmpty()
    }

    /** Streams RSS/Atom attributes and short labels. Rich notes and all other item text are skipped. */
    internal fun parseFeed(input: InputStream, podcast: WatchPodcast, offset: Int, resolved: String = podcast.feed): WatchFeedPage {
        require(offset >= 0)
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
        }
        val xml = factory.newSAXParser().xmlReader
        val items = ArrayList<WatchPodcastEpisode>(PAGE_SIZE)
        var show = podcast
        var depth = 0
        var itemDepth = 0
        var fieldDepth = 0
        var field = ""
        var text = StringBuilder()
        var title = ""
        var audio = ""
        var guid = ""
        var duration = 0L
        var published = 0L
        var mime = ""
        var seen = 0
        var feedFound = false
        var more = false
        fun enclosure(url: String?, type: String?) {
            if (url.isNullOrBlank() || audio.isNotEmpty()) return
            val normalized = runCatching { watchHttps(URI(resolved).resolve(url).toString()) }.getOrNull() ?: return
            audio = normalized
            mime = type.orEmpty().take(100)
        }
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
                val tag = localName.ifBlank { qName.substringAfter(':') }.lowercase(Locale.ROOT)
                depth++
                if (depth == 1) feedFound = tag in setOf("rss", "rdf", "feed")
                if (itemDepth == 0 && tag in setOf("item", "entry")) {
                    itemDepth = depth
                    title = ""; audio = ""; guid = ""; duration = 0; published = 0; mime = ""
                } else if (itemDepth > 0 && depth == itemDepth + 1) {
                    when {
                        tag == "enclosure" || tag == "content" && uri.contains("search.yahoo.com/mrss") ->
                            enclosure(attrs.getValue("url"), attrs.getValue("type"))
                        tag == "link" && attrs.getValue("rel") == "enclosure" -> enclosure(attrs.getValue("href"), attrs.getValue("type"))
                        tag in setOf("title", "guid", "id", "duration", "pubdate", "published", "updated") -> capture(tag)
                    }
                } else if (itemDepth == 0 && depth in 2..3 && tag in setOf("title", "author", "managingeditor")) {
                    capture(tag)
                } else if (itemDepth == 0 && depth in 2..3 && tag == "image" && show.artwork.isEmpty()) {
                    // <itunes:image href>: the cover link only, for the show's colours.
                    attrs.getValue("href")?.let { href ->
                        runCatching { watchHttps(URI(resolved).resolve(href.trim()).toString()) }.getOrNull()
                    }?.let { show = show.copy(artwork = it) }
                }
            }

            private fun capture(tag: String) { field = tag; fieldDepth = depth; text = StringBuilder() }

            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (fieldDepth > 0 && text.length < 512) text.append(ch, start, minOf(length, 512 - text.length))
            }

            override fun endElement(uri: String, localName: String, qName: String) {
                if (fieldDepth == depth) {
                    val value = text.toString().trim()
                    if (value.isNotBlank()) when {
                        itemDepth == 0 && field == "title" -> show = show.copy(title = value.take(160))
                        itemDepth == 0 -> show = show.copy(author = value.take(160))
                        field == "title" -> title = value.take(200)
                        field == "id" || field == "guid" -> guid = value
                        field == "duration" -> duration = value.split(':').fold(0.0) { acc, part ->
                            acc * 60 + (part.toDoubleOrNull() ?: 0.0)
                        }.coerceIn(0.0, 2_678_400.0).toLong() * 1000
                        published == 0L -> published = runCatching { Instant.parse(value).toEpochMilli() }.getOrElse {
                            runCatching { Instant.from(DateTimeFormatter.RFC_1123_DATE_TIME.parse(value)).toEpochMilli() }.getOrDefault(0)
                        }
                    }
                    fieldDepth = 0
                }
                if (itemDepth == depth) {
                    if (audio.isNotEmpty() && title.isNotEmpty() && seen++ >= offset) {
                        if (items.size == PAGE_SIZE) { more = true; throw PageComplete() }
                        items.add(WatchPodcastEpisode(show, audio, guid, title, duration, published, mime))
                    }
                    itemDepth = 0
                }
                depth--
            }
        }
        xml.contentHandler = handler
        xml.errorHandler = handler
        xml.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External XML is disabled") }
        try { xml.parse(InputSource(NoXmlDeclarations(input))) } catch (_: PageComplete) { /* Only one episode page belongs in memory. */ }
        require(feedFound) { "This address is not an RSS or Atom feed" }
        return WatchFeedPage(show, items.map { it.copy(podcast = show) }.distinctBy { it.id }, more)
    }
}

/** Rejects DTD and entity declarations even on SAX implementations without hardening flags. */
private class NoXmlDeclarations(input: InputStream) : FilterInputStream(input) {
    private val patterns = arrayOf("<!DOCTYPE", "<!ENTITY")
    private val matched = IntArray(patterns.size)
    private fun inspect(byte: Int) {
        if (byte <= 0) return // Also handles NUL padding in UTF-16/32 XML declarations.
        val char = byte.toChar().uppercaseChar()
        patterns.forEachIndexed { index, pattern ->
            matched[index] = if (char == pattern[matched[index]]) matched[index] + 1 else if (char == '<') 1 else 0
            if (matched[index] == pattern.length) throw IOException("XML declarations are not supported")
        }
    }
    override fun read(): Int = super.read().also(::inspect)
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int = super.read(bytes, offset, length).also { count ->
        for (at in offset until offset + count) inspect(bytes[at].toInt() and 255)
    }
}

internal fun openWatchConnection(https: String): HttpURLConnection =
    (URI(https).toURL().openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = 12_000
        readTimeout = 15_000
        setRequestProperty("User-Agent", "Brink-Wear/0.1")
    }

internal class WatchBoundedInput(input: InputStream, private var remaining: Int, private val check: () -> Unit) : FilterInputStream(input) {
    override fun read(): Int { check(); return super.read().also { if (it >= 0) consume(1) } }
    override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
        check()
        return super.read(bytes, offset, minOf(length, remaining + 1)).also { if (it > 0) consume(it) }
    }
    private fun consume(count: Int) {
        remaining -= count
        if (remaining < 0) throw IOException("Response exceeds the watch's size limit")
    }
}
