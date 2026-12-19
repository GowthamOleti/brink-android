package club.cred.brink

import org.json.JSONObject

import org.json.JSONArray

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.FilterReader
import java.io.Reader
import java.io.StringReader
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/** Streaming RSS/Atom/OPML parser. Keeps one item's bounded text, never a feed DOM. */
object BrinkFeedParser {
    fun stableId(value: String): String = BrinkDigests.sha256Hex(value, byteCount = 16)
    private val whitespace = Regex("\\s+")
    private val itunesNamespaces = setOf("http://www.itunes.com/dtds/podcast-1.0.dtd", "https://www.itunes.com/dtds/podcast-1.0.dtd")
    // Checked for every element of every item; built once rather than per element.
    private val capturedTags = setOf("title", "author", "managingeditor", "guid", "id", "pubdate", "published", "updated", "duration",
        "description", "encoded", "summary", "content", "subtitle", "link", "logo", "icon")
    private val richTags = setOf("description", "encoded", "summary", "content")
    // podcastindex.org namespace, plus the GitHub URL early feeds declared.
    private val podcastNamespaces = setOf("https://podcastindex.org/namespace/1.0", "http://podcastindex.org/namespace/1.0",
        "https://github.com/Podcastindex-org/podcast-namespace/blob/main/docs/1.0.md")
    /** iTunes text tags kept at both levels: item numbering and type, and explicit at either level. */
    private val itunesTextTags = setOf("episode", "episodetype", "explicit")
    private val mediaMediums = setOf("audio", "video")
    fun clean(raw: String): String = collapseWhitespace(decodeEntities(withoutMarkup(raw)))

    /** Single-pass trim + whitespace collapse; avoids Regex matcher overhead on large episode descriptions. */
    private fun collapseWhitespace(text: String): String {
        val len = text.length
        var start = 0
        while (start < len && text[start].isWhitespace()) start++
        var end = len
        while (end > start && text[end - 1].isWhitespace()) end--
        if (start == end) return ""
        // Fast scan: check if any internal whitespace needs collapsing or normalizing to ' '.
        var prevSpace = false
        var needsBuild = false
        for (i in start until end) {
            val c = text[i]
            if (c.isWhitespace()) {
                if (prevSpace || c != ' ') { needsBuild = true; break }
                prevSpace = true
            } else {
                prevSpace = false
            }
        }
        if (!needsBuild) return if (start == 0 && end == len) text else text.substring(start, end)
        val out = StringBuilder(end - start)
        prevSpace = false
        for (i in start until end) {
            val c = text[i]
            if (c.isWhitespace()) {
                if (!prevSpace) { out.append(' '); prevSpace = true }
            } else {
                out.append(c)
                prevSpace = false
            }
        }
        return out.toString()
    }

    private val entity = Regex("&(#[0-9]{1,7}|#[xX][0-9a-fA-F]{1,6}|[a-zA-Z][a-zA-Z0-9]{1,31});")
    // Publisher notes carry HTML entities in CDATA. Only five were decoded, so summaries showed "&nbsp;", "&#8217;"
    // and "&rsquo;" as typed. Non-breaking spaces become plain spaces so they collapse with the other whitespace.
    private val namedEntities = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ", "ensp" to " ", "emsp" to " ",
        "thinsp" to " ", "rsquo" to "\u2019", "lsquo" to "\u2018", "rdquo" to "\u201D", "ldquo" to "\u201C", "sbquo" to "\u201A",
        "bdquo" to "\u201E", "mdash" to "\u2014", "ndash" to "\u2013", "hellip" to "\u2026", "bull" to "\u2022", "middot" to "\u00B7",
        "copy" to "\u00A9", "reg" to "\u00AE", "trade" to "\u2122", "deg" to "\u00B0", "euro" to "\u20AC", "pound" to "\u00A3",
        "yen" to "\u00A5", "cent" to "\u00A2", "times" to "\u00D7", "divide" to "\u00F7", "laquo" to "\u00AB", "raquo" to "\u00BB",
        "iexcl" to "\u00A1", "iquest" to "\u00BF", "shy" to "", "zwj" to "", "zwnj" to "",
        "aacute" to "\u00E1", "eacute" to "\u00E9", "iacute" to "\u00ED", "oacute" to "\u00F3", "uacute" to "\u00FA",
        "Aacute" to "\u00C1", "Eacute" to "\u00C9", "Iacute" to "\u00CD", "Oacute" to "\u00D3", "Uacute" to "\u00DA",
        "agrave" to "\u00E0", "egrave" to "\u00E8", "ograve" to "\u00F2", "auml" to "\u00E4", "ouml" to "\u00F6",
        "uuml" to "\u00FC", "Auml" to "\u00C4", "Ouml" to "\u00D6", "Uuml" to "\u00DC", "szlig" to "\u00DF",
        "ntilde" to "\u00F1", "Ntilde" to "\u00D1", "ccedil" to "\u00E7", "Ccedil" to "\u00C7", "acirc" to "\u00E2",
        "ecirc" to "\u00EA", "ocirc" to "\u00F4", "oslash" to "\u00F8", "aring" to "\u00E5",
        // Nordic and Latin Extended letters Danish, Norwegian, Icelandic and Czech feeds use (iPhone 12-12).
        "Aring" to "\u00C5", "aelig" to "\u00E6", "AElig" to "\u00C6", "Oslash" to "\u00D8", "eth" to "\u00F0",
        "ETH" to "\u00D0", "thorn" to "\u00FE", "THORN" to "\u00DE", "yacute" to "\u00FD", "Yacute" to "\u00DD",
        "yuml" to "\u00FF", "Yuml" to "\u0178", "oelig" to "\u0153", "OElig" to "\u0152", "scaron" to "\u0161",
        "Scaron" to "\u0160", "zcaron" to "\u017E", "Zcaron" to "\u017D",
    )

    /** One pass, so "&amp;lt;" becomes the text "&lt;" rather than "<". Unknown entities stay as written. */
    internal fun decodeEntities(text: String): String = if ('&' !in text) text else entity.replace(text) { match ->
        val body = match.groupValues[1]
        if (body[0] != '#') return@replace namedEntities[body] ?: match.value
        val hex = body.length > 1 && (body[1] == 'x' || body[1] == 'X')
        val point = (if (hex) body.substring(2).toIntOrNull(16) else body.substring(1).toIntOrNull())
            ?.takeIf { it in 1..0x10FFFF && it !in 0xD800..0xDFFF } ?: return@replace match.value
        if (point == 0xA0) " " else String(Character.toChars(point))
    }

    private fun withoutMarkup(raw: String): String {
        var open = raw.indexOf('<')
        if (open == -1) return raw
        var close = raw.indexOf('>', open + 1)
        if (close == -1) return raw
        // Scan each character range once, even if publisher notes contain repeated unclosed '<'.
        return buildString(raw.length) {
            var start = 0
            while (close != -1) {
                if (close > open + 1) {
                    append(raw, start, open).append(' ')
                    start = close + 1
                }
                open = raw.indexOf('<', close + 1)
                if (open == -1) break
                close = raw.indexOf('>', open + 1)
            }
            append(raw, start, raw.length)
        }
    }
    fun timeMs(raw: String): Long {
        val parts = raw.trim().replace(',', '.').split(':')
        return (parts.fold(0.0) { total, part -> total * 60 + (part.toDoubleOrNull() ?: 0.0) } * 1000).toLong().coerceAtLeast(0)
    }
    private fun isoDate(raw: String) = Instant.parse(raw).toEpochMilli()
    // Some Podcasting 2.0 examples use a compact UTC offset such as -0600.
    private fun broadcastTime(raw: String): Long {
        val offset = raw.takeLast(5)
        return date(if (offset.length == 5 && offset[0] in "+-" && offset.drop(1).all(Char::isDigit))
            raw.dropLast(2) + ":" + raw.takeLast(2) else raw)
    }
    private fun rfcDate(raw: String) = ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli()
    /** RSS dates are RFC 1123 and Atom dates ISO 8601 ("2026-11-26T…"). Try the likely format first so a
     * typical RSS item does not throw and fill a stack trace before the right parser runs. */
    private fun date(raw: String): Long {
        val iso = raw.length > 4 && raw[4] == '-'
        return runCatching { if (iso) isoDate(raw) else rfcDate(raw) }
            .recoverCatching { if (iso) rfcDate(raw) else isoDate(raw) }.getOrDefault(0)
    }
    private fun name(local: String?, qualified: String?): String = local.orEmpty().ifBlank { qualified.orEmpty().substringAfter(':') }.lowercase(Locale.ROOT)
    private fun Attributes.attr(name: String): String = getValue(name).orEmpty()
    private fun Attributes.media(): String = attr("url").takeIf { BrinkMediaTypePolicy.normalize(attr("type")).isNotEmpty() || attr("medium") in mediaMediums }.orEmpty()

    /** Reject declarations before the XML implementation can resolve any external entity. */
    private class GuardedReader(reader: Reader) : FilterReader(reader) {
        private val patterns = arrayOf("<!DOCTYPE", "<!ENTITY")
        private val matched = IntArray(patterns.size)
        private fun inspect(value: Char) {
            val c = if (value in 'a'..'z') value.uppercaseChar() else value
            patterns.forEachIndexed { index, pattern ->
                matched[index] = if (c == pattern[matched[index]]) matched[index] + 1 else if (c == '<') 1 else 0
                require(matched[index] != pattern.length) { "Unsupported feed document" }
            }
        }
        override fun read(): Int = super.read().also { if (it >= 0) inspect(it.toChar()) }
        override fun read(buffer: CharArray, offset: Int, length: Int): Int = super.read(buffer, offset, length).also { count ->
            for (i in 0 until count.coerceAtLeast(0)) inspect(buffer[offset + i])
        }
    }
    /** [truncated] true means the transfer budget cut the document short: keep what was parsed instead of failing. */
    private fun read(reader: Reader, handler: DefaultHandler, truncated: () -> Boolean = { false }) {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        for (feature in listOf("http://xml.org/sax/features/external-general-entities", "http://xml.org/sax/features/external-parameter-entities",
            "http://apache.org/xml/features/nonvalidating/load-external-dtd")) runCatching { factory.setFeature(feature, false) }
        runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
        val parser = factory.newSAXParser().xmlReader
        parser.contentHandler = handler
        parser.errorHandler = handler
        parser.entityResolver = org.xml.sax.EntityResolver { _, _ -> throw SAXException("External entities are disabled") }
        try { parser.parse(InputSource(GuardedReader(reader))) }
        catch (failure: SAXException) {
            if (truncated()) return
            throw BrinkUserArgumentFailure(R.string.brink_ui2_feed_unsupported_xml).apply { initCause(failure) }
        }
    }
    /** Read only the publisher declaration. Never use episode or embedded content languages. */
    internal fun channelLanguage(reader: Reader): String {
        class Done : RuntimeException()
        var result = ""
        val handler = object : DefaultHandler() {
            var depth = 0
            var rss = false
            var channel = false
            var capture = false
            val text = StringBuilder()
            override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
                depth++
                when {
                    depth == 1 && localName == "feed" && uri == "http://www.w3.org/2005/Atom" -> {
                        result = attributes.getValue("http://www.w3.org/XML/1998/namespace", "lang").orEmpty()
                        throw Done()
                    }
                    depth == 1 -> rss = localName == "rss" && uri.isEmpty()
                    depth == 2 -> channel = rss && localName == "channel" && uri.isEmpty()
                    depth == 3 && channel && uri.isEmpty() && localName == "language" -> capture = true
                    depth == 3 && channel && uri.isEmpty() && localName == "item" -> throw Done()
                    capture || depth > 32 -> throw Done()
                }
            }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                if (!capture) return
                if (text.length + length > 64) throw Done()
                text.append(ch, start, length)
            }
            override fun endElement(uri: String, localName: String, qName: String) {
                if (capture) {
                    result = text.toString()
                    throw Done()
                }
                depth--
            }
        }
        try { read(reader, handler) } catch (_: Done) { /* Header complete. */ }
        return BrinkFeedMetadata.language(result)
    }

    fun parse(xml: String, original: Show): Show = parse(StringReader(xml), original)
    fun parse(reader: Reader, original: Show): Show = parse(reader, original, null)
    fun parse(xml: String, original: Show, existingIdLookup: ((String, String, String) -> String?)?): Show =
        parse(StringReader(xml), original, existingIdLookup)
    fun parse(reader: Reader, original: Show, existingIdLookup: ((String, String, String) -> String?)?): Show =
        parse(reader, original, existingIdLookup) { true }

    /**
     * [retainBody] false drops an entry's description and notes as it is parsed, so metadata-only
     * callers never hold a whole feed's bodies (up to 700k characters per entry) in memory.
     */
    internal fun parse(reader: Reader, original: Show, existingIdLookup: ((String, String, String) -> String?)?,
        truncated: () -> Boolean = { false }, retainBody: (Episode) -> Boolean): Show {
        val episodes = ArrayList<Episode>()
        val header = parseEpisodes(reader, original, existingIdLookup, truncated) {
            episodes.add(if (retainBody(it)) it else it.copy(description = "", notesHtml = ""))
        }
        return header.copy(episodes = episodes.distinctBy(Episode::id).sortedByDescending(Episode::publishedAt).map { episode ->
            episode.copy(showTitle = header.title, artworkUrl = episode.artworkUrl.ifBlank { header.artworkUrl })
        })
    }

    /**
     * Emits entries in publisher order, then returns the final header, including metadata after items. When [truncated]
     * reports a budget cut, the entries completed before it are kept and the unfinished one is dropped.
     */
    internal fun parseEpisodes(reader: Reader, original: Show, existingIdLookup: ((String, String, String) -> String?)?,
        truncated: () -> Boolean = { false }, onEpisode: (Episode) -> Unit): Show {
        val handler = FeedHandler(original, existingIdLookup, onEpisode)
        read(reader, handler, truncated)
        return handler.result()
    }

    private class Capture(val name: String, val depth: Int, val limit: Int, val rich: Boolean) {
        private val exactIdentity = name == "guid" || name == "id"
        private val buffer = StringBuilder()
        private var truncated = false
        fun append(value: String) {
            val remaining = limit - buffer.length
            if (value.length > remaining) truncated = true
            require(!exactIdentity || value.length <= remaining) { "Publisher episode identifier is too long" }
            if (remaining > 0) buffer.append(value, 0, minOf(value.length, remaining))
        }
        fun append(chars: CharArray, start: Int, length: Int, nested: Boolean) {
            if (length > limit - buffer.length) truncated = true
            require(!exactIdentity || length <= limit - buffer.length) { "Publisher episode identifier is too long" }
            if (buffer.length >= limit) return
            if (rich && nested) append(String(chars, start, length).replace("&", "&amp;").replace("<", "&lt;"))
            else buffer.append(chars, start, minOf(length, limit - buffer.length))
        }
        fun text(): String {
            // An over-budget season is unknown, rather than a truncated numeric prefix.
            if (name == "season" && truncated) return ""
            if (buffer.isNotEmpty() && Character.isHighSurrogate(buffer.last())) buffer.setLength(buffer.length - 1)
            return buffer.toString().trim()
        }
    }
    private class Item(val depth: Int) {
        var live = false
        var start = 0L
        var end = 0L
        var liveSource = ""
        val values = linkedMapOf<String, String>()
        var directEnclosure = ""
        var directMime = ""
        var linkedMime = ""
        var contentMime = ""
        var linkedEnclosure = ""
        var contentEnclosure = ""
        var alternateDepth = -1
        var alternateType = ""
        var publisherHlsUrl: String? = null
        var link = ""
        var image = ""
        var chaptersUrl = ""
        val transcripts = arrayListOf<String>()
        val transcriptTypes = arrayListOf<String>()
        val chapters = arrayListOf<Chapter>()
        val persons = arrayListOf<BrinkPerson>()
    }
    private data class Existing(val index: Int, val episode: Episode)
    private class FeedHandler(private val original: Show,
        private val existingIdLookup: ((String, String, String) -> String?)?,
        private val onEpisode: (Episode) -> Unit) : DefaultHandler() {
        private var depth = 0
        private var root = ""
        private var channelDepth = -1
        private var item: Item? = null
        private val broadcasts = mutableListOf<BrinkBroadcast>()
        private var capture: Capture? = null
        private val values = linkedMapOf<String, String>()
        private val genres = linkedMapOf<String, String>()
        private var itunesCategoryDepth = -1
        private var showImage = ""
        private var podrollDepth = -1
        private val podroll = JSONArray()
        private var publisherDepth = -1
        private val publisherFeeds = JSONArray()
        private val showPersons = arrayListOf<BrinkPerson>()
        private val showFunding = arrayListOf<BrinkFunding>()
        /** Attributes of the open podcast:person or podcast:funding element; its text arrives at its end. */
        private var pendingAttrs: Map<String, String> = emptyMap()
        private val audioIndex = HashMap<String, Existing>()
        private val guidIndex = HashMap<String, Existing>()
        private val dateLabel = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.ENGLISH).withZone(ZoneId.systemDefault())
        init {
            original.episodes.forEachIndexed { index, episode ->
                audioIndex.putIfAbsent(episode.audio, Existing(index, episode))
                if (episode.guid.isNotBlank()) guidIndex.putIfAbsent(episode.guid, Existing(index, episode))
            }
        }
        private fun addGenre(raw: String) {
            if (genres.size >= BrinkShowGenres.MAX_COUNT) return
            BrinkShowGenres.label(raw)?.let { genres.putIfAbsent(it.lowercase(Locale.ROOT), it) }
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attrs: Attributes) {
            depth++
            val tag = name(localName, qName)
            if (depth == 1) {
                root = tag
                brinkRequire(root == "rss" || root == "feed", R.string.brink_ui2_feed_unsupported_url)
                if (root == "feed") channelDepth = 1
            }
            if (root == "rss" && depth == 2 && tag == "channel") channelDepth = 2
            if (channelDepth > 0 && depth == channelDepth + 1 && (tag == "item" || tag == "entry")) item = Item(depth)
            if (channelDepth > 0 && depth == channelDepth + 1 && tag == "liveitem" && uri in podcastNamespaces) {
                item = Item(depth).apply {
                    live = attrs.attr("status").equals("live", ignoreCase = true)
                    start = broadcastTime(attrs.attr("start"))
                    end = broadcastTime(attrs.attr("end"))
                }
            }
            val current = item
            val active = capture
            if (active != null && depth > active.depth) {
                if (active.rich) {
                    active.append("<$tag")
                    for (i in 0 until attrs.length) {
                        val key = attrs.getLocalName(i).ifBlank { attrs.getQName(i).substringAfter(':') }
                        val value = attrs.getValue(i).replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
                        active.append(" $key=\"$value\"")
                    }
                    active.append(">")
                }
                return
            }
            val base = current?.depth ?: channelDepth
            if (base < 0) return
            if (current != null && current.alternateDepth > 0) {
                if (depth == current.alternateDepth + 1 && tag == "source" &&
                    uri == BrinkPublisherVideo.NAMESPACE && current.publisherHlsUrl == null) {
                    val type = attrs.attr("contentType").ifBlank { attrs.attr("contenttype") }.ifBlank { current.alternateType }
                    if (current.live && current.liveSource.isBlank() && (type.startsWith("audio/") || type.contains("mpegurl", true))) {
                        current.liveSource = attrs.attr("uri")
                    }
                    if (BrinkMediaTypePolicy.normalize(type) == BrinkPublisherVideo.HLS_TYPE) {
                        current.publisherHlsUrl = BrinkPublisherVideo.httpsUrl(attrs.attr("uri"))
                    }
                }
                return
            }
            if (depth == base + 1) {
                when (tag) {
                    "alternateenclosure" -> if (current != null && uri == BrinkPublisherVideo.NAMESPACE) {
                        current.alternateDepth = depth
                        current.alternateType = attrs.attr("type")
                    }
                    "enclosure" -> if (current != null && current.directEnclosure.isBlank()) {
                        current.directEnclosure = attrs.attr("url"); current.directMime = BrinkMediaTypePolicy.normalize(attrs.attr("type"))
                    }
                    "category" -> if (current == null) when {
                        uri in itunesNamespaces -> {
                            addGenre(attrs.attr("text"))
                            itunesCategoryDepth = depth
                        }
                        root == "feed" && uri == "http://www.w3.org/2005/Atom" -> addGenre(attrs.attr("label").ifBlank { attrs.attr("term") })
                        root == "rss" && uri.isNullOrEmpty() -> capture = Capture("genre", depth, BrinkShowGenres.MAX_LENGTH + 1, false)
                        else -> Unit
                    }
                    "link" -> if (current != null) {
                        if (attrs.attr("rel") == "enclosure") {
                            if (current.linkedEnclosure.isBlank()) { current.linkedEnclosure = attrs.attr("href"); current.linkedMime = BrinkMediaTypePolicy.normalize(attrs.attr("type")) }
                        } else if (current.link.isBlank()) current.link = attrs.attr("href")
                    }
                    "content" -> if (current != null && current.contentEnclosure.isBlank()) {
                        current.contentEnclosure = attrs.media(); current.contentMime = BrinkMediaTypePolicy.normalize(attrs.attr("type"))
                    }
                    "image" -> {
                        val image = attrs.attr("href").ifBlank { attrs.attr("url") }
                        if (current != null) { if (current.image.isBlank()) current.image = image }
                        else if (showImage.isBlank()) showImage = image
                    }
                    "transcript" -> if (current != null && attrs.attr("url").isNotBlank()) {
                        require(current.transcripts.size < 100) { "Publisher metadata has too many entries" }
                        current.transcripts += attrs.attr("url")
                        current.transcriptTypes += attrs.attr("type")
                    }
                    "podroll" -> if (current == null) podrollDepth = depth
                    "publisher" -> if (current == null && uri == "https://podcastindex.org/namespace/1.0") publisherDepth = depth
                    "chapters" -> if (current != null && current.chaptersUrl.isBlank()) current.chaptersUrl = attrs.attr("url")
                }
                if (current != null && tag == "season" && uri in itunesNamespaces) {
                    capture = Capture("season", depth, 64, false)
                }
                if (tag in itunesTextTags && uri in itunesNamespaces && (current != null || tag == "explicit")) {
                    capture = Capture("itunes:$tag", depth, 64, false)
                }
                if (current == null && tag == "language" && uri.isNullOrEmpty()) capture = Capture("language", depth, 64, false)
                if (uri in podcastNamespaces) when (tag) {
                    "person" -> if ((current?.persons ?: showPersons).size < BrinkFeedMetadata.MAX_PERSONS) {
                        pendingAttrs = mapOf("role" to attrs.attr("role"), "img" to attrs.attr("img"), "href" to attrs.attr("href"))
                        capture = Capture("podcast:person", depth, 400, false)
                    }
                    "funding" -> if (current == null && showFunding.size < BrinkFeedMetadata.MAX_FUNDING) {
                        pendingAttrs = mapOf("url" to attrs.attr("url"))
                        capture = Capture("podcast:funding", depth, 400, false)
                    }
                    "location" -> if (current != null) capture = Capture("podcast:location", depth, 400, false)
                }
                if (tag in capturedTags) {
                    val rich = tag in richTags
                    capture = Capture(tag, depth, if (rich) 500_000 else 20_000, rich)
                }
            } else if (tag == "category" && uri in itunesNamespaces && itunesCategoryDepth > 0 && depth == itunesCategoryDepth + 1) {
                addGenre(attrs.attr("text"))
            } else if (tag == "remoteitem" && current == null && podrollDepth > 0 && depth == podrollDepth + 1 && podroll.length() < BrinkShowLinksPolicy.MAX_PODROLL) {
                val feed = attrs.attr("feedUrl").ifBlank { attrs.attr("feedurl") }
                if (feed.isNotBlank()) podroll.put(JSONObject().put("feedUrl", feed).put("title", attrs.attr("title")))
            } else if (tag == "remoteitem" && current == null && publisherDepth > 0 && depth == publisherDepth + 1 && publisherFeeds.length() < BrinkShowLinksPolicy.MAX_PODROLL) {
                val feed = attrs.attr("feedUrl").ifBlank { attrs.attr("feedurl") }
                if (feed.isNotBlank()) publisherFeeds.put(JSONObject().put("feedUrl", feed).put("title", attrs.attr("title")))
            } else if (tag == "url" && depth == base + 2) {
                capture = Capture("image-url", depth, 20_000, false)
            } else if (tag == "chapter" && current != null && depth == current.depth + 2) {
                require(current.chapters.size < 10_000) { "Publisher metadata has too many entries" }
                current.chapters += Chapter(timeMs(attrs.attr("start")), attrs.attr("title"), attrs.attr("href"),
                    BrinkChapterArtworkPolicy.resolveUrl(attrs.attr("image"), original.feedUrl).orEmpty())
            }
        }
        override fun characters(chars: CharArray, start: Int, length: Int) { capture?.append(chars, start, length, depth > (capture?.depth ?: depth)) }
        override fun endElement(uri: String?, localName: String?, qName: String?) {
            val tag = name(localName, qName)
            val active = capture
            if (active != null) {
                if (depth == active.depth) {
                    val text = active.text()
                    if (active.name == "image-url") {
                        if (item != null) { if (item!!.image.isBlank()) item!!.image = text }
                        else if (showImage.isBlank()) showImage = text
                    } else if (active.name == "genre") addGenre(text)
                    else if (active.name == "podcast:person") {
                        val persons = item?.persons ?: showPersons
                        BrinkFeedMetadata.person(text, pendingAttrs["role"].orEmpty(), pendingAttrs["img"].orEmpty(), pendingAttrs["href"].orEmpty())
                            ?.takeIf { person -> persons.none { it.name.equals(person.name, true) && it.role == person.role } }
                            ?.let(persons::add)
                        pendingAttrs = emptyMap()
                    } else if (active.name == "podcast:funding") {
                        BrinkFeedMetadata.funding(pendingAttrs["url"].orEmpty(), text)
                            ?.takeIf { funding -> showFunding.none { it.url == funding.url } }?.let(showFunding::add)
                        pendingAttrs = emptyMap()
                    }
                    else (item?.values ?: values).putIfAbsent(active.name, text)
                    capture = null
                } else if (depth > active.depth && active.rich) active.append("</$tag>")
            }
            if (depth == podrollDepth) podrollDepth = -1
            if (depth == itunesCategoryDepth) itunesCategoryDepth = -1
            if (depth == publisherDepth) publisherDepth = -1
            item?.let { if (depth == it.alternateDepth) { it.alternateDepth = -1; it.alternateType = "" } }
            if (item?.depth == depth && tag == "liveitem") {
                val stream = checkNotNull(item)
                if (stream.live && broadcasts.size < 4) {
                    val url = listOf(stream.directEnclosure, stream.liveSource).firstOrNull(BrinkStreams::valid)
                    if (url != null) {
                        val title = clean(stream.values["title"].orEmpty()).take(180).ifBlank { original.title }
                        val key = stream.values["guid"].orEmpty().ifBlank { url + "|" + stream.start }
                        broadcasts += BrinkBroadcast(stableId(original.id + "|" + key), title, url, stream.start, stream.end)
                    }
                }
                item = null
            }
            if (item?.depth == depth && (tag == "item" || tag == "entry")) {
                finish(requireNotNull(item)); item = null
            }
            depth--
        }
        private fun finish(item: Item) {
            val rawAudio = item.directEnclosure.ifBlank { item.linkedEnclosure.ifBlank { item.contentEnclosure } }
            require(rawAudio.length <= 20_000) { "Publisher audio URL is too long" }
            if (!rawAudio.startsWith("https://") && !rawAudio.startsWith("http://")) return
            val audio = if (rawAudio.startsWith("http://")) "https://" + rawAudio.removePrefix("http://") else rawAudio
            val guid = item.values["guid"].orEmpty().ifBlank { item.values["id"].orEmpty() }
            val existing = listOfNotNull(audioIndex[rawAudio], audioIndex[audio], guidIndex[guid]).minByOrNull { it.index }?.episode
            val rawDate = item.values["pubdate"].orEmpty().ifBlank { item.values["published"].orEmpty().ifBlank { item.values["updated"].orEmpty() } }
            val published = date(rawDate)
            val body = item.values["encoded"].orEmpty().ifBlank { item.values["description"].orEmpty().ifBlank { item.values["summary"].orEmpty().ifBlank { item.values["content"].orEmpty() } } }
            val ownArtwork = BrinkChapterArtworkPolicy.resolveUrl(item.image.ifBlank { item.values["logo"].orEmpty().ifBlank { item.values["icon"].orEmpty() } }, original.feedUrl).orEmpty()
            val existingId = existingIdLookup?.invoke(rawAudio, audio, guid) ?: existing?.id
            val episode = Episode(existingId ?: stableId(original.feedUrl + "|" + guid.ifBlank { rawAudio }), original.id,
                clean(item.values["title"].orEmpty()).ifBlank { "Untitled episode" }, original.title, clean(body).take(500_000), audio,
                timeMs(item.values["duration"].orEmpty()) / 1000,
                if (published > 0) dateLabel.format(Instant.ofEpochMilli(published)) else rawDate, BrinkArtworkFallback.forShow(original.id),
                artworkUrl = ownArtwork, feedUrl = original.feedUrl, guid = guid, publishedAt = published,
                transcriptUrls = BrinkTranscriptSources.ordered(item.transcripts, item.transcriptTypes), chapters = item.chapters,
                link = item.values["link"].orEmpty().ifBlank { item.link }, chaptersUrl = item.chaptersUrl,
                notesHtml = body.take(200_000).dropLastWhile { Character.isHighSurrogate(it) },
                seasonNumber = item.values["season"]?.takeIf { it.isNotEmpty() && it.all { char -> char in '0'..'9' } }
                    ?.toIntOrNull()?.takeIf { it > 0 }, mimeType = when {
                    item.directEnclosure.isNotBlank() -> item.directMime
                    item.linkedEnclosure.isNotBlank() -> item.linkedMime
                    else -> item.contentMime
                }, publisherHlsUrl = item.publisherHlsUrl?.takeUnless { it == audio },
                episodeNumber = BrinkFeedMetadata.episodeNumber(item.values["itunes:episode"]),
                episodeType = BrinkFeedMetadata.episodeType(item.values["itunes:episodetype"]),
                persons = BrinkFeedMetadata.ordered(item.persons),
                location = BrinkFeedMetadata.location(item.values["podcast:location"].orEmpty()))
            onEpisode(episode)
        }
        fun result(): Show {
            brinkRequire(channelDepth > 0, R.string.brink_ui2_feed_no_channel)
            val title = clean(values["title"].orEmpty()).ifBlank { original.title }
            val image = BrinkChapterArtworkPolicy.resolveUrl(showImage.ifBlank { values["logo"].orEmpty().ifBlank { values["icon"].orEmpty() } }, original.feedUrl)
                ?: BrinkChapterArtworkPolicy.resolveUrl(original.artworkUrl, original.feedUrl).orEmpty()
            return original.copy(artwork = BrinkArtworkFallback.forShow(original.id), title = title, publisher = values["author"].orEmpty().ifBlank { values["managingeditor"].orEmpty().ifBlank { original.publisher } },
                description = clean(values["description"].orEmpty().ifBlank { values["subtitle"].orEmpty() }).ifBlank { original.description },
                artworkUrl = image, genres = genres.values.toList().ifEmpty { original.genres },
                link = BrinkShowLinksPolicy.web(values["link"].orEmpty()).ifBlank { original.link },
                podroll = BrinkShowLinksPolicy.podroll(podroll).ifEmpty { original.podroll },
                publisherFeeds = BrinkShowLinksPolicy.podroll(publisherFeeds).ifEmpty { original.publisherFeeds }, episodes = emptyList(),
                persons = BrinkFeedMetadata.ordered(showPersons).ifEmpty { original.persons },
                funding = showFunding.toList().ifEmpty { original.funding },
                explicit = BrinkFeedMetadata.explicit(values["itunes:explicit"]) ?: original.explicit,
                liveBroadcasts = broadcasts.toList(),
                language = BrinkFeedMetadata.language(values["language"].orEmpty()).ifEmpty { original.language })
        }
    }
    internal fun opmlFeedUrl(value: String): String? = value.trim().takeIf {
        it.startsWith("https://", ignoreCase = true) || it.startsWith("http://", ignoreCase = true)
    }

    fun parseOpml(xml: String): List<String> = parseOpml(StringReader(xml))
    fun parseOpml(reader: Reader): List<String> {
        val urls = linkedSetOf<String>()
        var depth = 0
        read(reader, object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                depth++
                val tag = name(localName, qName)
                if (depth == 1) brinkRequire(tag == "opml", R.string.brink_ui2_opml_invalid_file)
                if (tag == "outline") opmlFeedUrl(attributes.attr("xmlUrl"))?.let(urls::add)
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) { depth-- }
        })
        return urls.toList()
    }
}
