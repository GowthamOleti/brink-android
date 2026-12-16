package club.cred.brink

import java.net.URI
import java.util.Base64
import java.util.Locale
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** A list of shows someone shared with a "Share shows" link. */
internal data class BrinkSharedShowList(val title: String?, val shows: List<Show>) {
    data class Show(val feedUrl: String, val title: String, val artworkUrl: String? = null)
}

/**
 * "Share shows" links, shared with Brink for iPhone (`BrinkShowListLink.swift`): `https://trybrink.app/list#<payload>`
 * and `brink://list#<payload>`.
 *
 * The list travels inside the link's fragment: nothing is stored on a Brink server and browsers never send the
 * fragment in a request. Payload version 1 is the character `1`, then base64url (no padding) of the raw DEFLATE
 * (RFC 1951) of UTF-8 text. Line one is the list title, possibly empty; every further line is one show,
 * `feed URL TAB title TAB artwork URL`, with trailing empty fields left off.
 *
 * Private subscriber feeds (their URL is the subscriber's credential) never go in, and are dropped again when a
 * link is read. Built links stay under [MAX_ENCODED_LENGTH] fragment characters: artwork goes first, then shows
 * from the end. Readers refuse oversized fragments, bound the inflated text and keep at most [MAX_SHOWS] shows.
 */
internal object BrinkShowListLink {
    const val HOST = "trybrink.app"
    const val PATH = "/list"
    const val SCHEME_HOST = "list"
    const val CURRENT_VERSION = "1"
    const val MAX_ENCODED_LENGTH = 8_000
    const val MAX_ACCEPTED_FRAGMENT_LENGTH = 64_000
    const val MAX_INFLATED_BYTES = 512 * 1024
    const val MAX_SHOWS = 500
    const val MAX_TITLE_LENGTH = 120
    const val MAX_SHOW_TITLE_LENGTH = 200
    const val MAX_URL_LENGTH = 2_048

    data class BuildResult(
        val url: String,
        val includedCount: Int,
        val privateExcludedCount: Int,
        val unsupportedExcludedCount: Int,
        val truncatedCount: Int,
        val omitsArtwork: Boolean,
    )

    enum class DecodeFailure { NotAShowListLink, Malformed, UnsupportedVersion, TooLarge, Empty }

    sealed interface Decoded {
        data class Success(val list: BrinkSharedShowList) : Decoded
        data class Failure(val reason: DecodeFailure) : Decoded
    }

    /**
     * Whether a feed must never be shared, as iPhone's `BrinkPrivateFeedURL.blocksSharing`: credential-bearing hosts,
     * paths and parameters, user info, a feed the listener signed in to, and anything unparseable.
     */
    fun blocksSharing(feedUrl: String, hasCredential: (String) -> Boolean = { false }): Boolean {
        val feed = feedUrl.trim()
        if (feed.isEmpty()) return false
        val uri = runCatching { URI(feed) }.getOrNull() ?: return true
        val host = uri.host?.lowercase(Locale.ROOT)?.trimEnd('.')
        if (host.isNullOrEmpty() || uri.userInfo != null) return true
        if (hasCredential(feed)) return true
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        // Another scheme is not a secret, only unsupported; the web-feed check counts it.
        return (scheme == "http" || scheme == "https") && !BrinkLinkedPrivacy.canShareFeed(feed)
    }

    fun make(title: String?, shows: List<BrinkSharedShowList.Show>, maxLength: Int = MAX_ENCODED_LENGTH,
        hasCredential: (String) -> Boolean = { false }): BuildResult? {
        var privateExcluded = 0
        var unsupported = 0
        val seen = HashSet<String>()
        var kept = ArrayList<BrinkSharedShowList.Show>(minOf(shows.size, MAX_SHOWS))
        for (candidate in shows) {
            val feed = candidate.feedUrl.trim()
            if (blocksSharing(feed, hasCredential)) { privateExcluded++; continue }
            val valid = webUrl(feed)
            if (valid == null) { unsupported++; continue }
            if (!seen.add(dedupeKey(valid))) continue
            kept += BrinkSharedShowList.Show(valid, clipped(sanitized(candidate.title), MAX_SHOW_TITLE_LENGTH),
                candidate.artworkUrl?.let(::webUrl))
        }
        var truncated = maxOf(0, kept.size - MAX_SHOWS)
        if (truncated > 0) kept = ArrayList(kept.subList(0, MAX_SHOWS))
        if (kept.isEmpty()) return null

        val listTitle = clipped(sanitized(title.orEmpty()), MAX_TITLE_LENGTH)
        var omitsArtwork = false
        var fragment = encodedFragment(listTitle, kept, includesArtwork = true)
        if (fragment.length > maxLength) {
            omitsArtwork = kept.any { it.artworkUrl != null }
            fragment = encodedFragment(listTitle, kept, includesArtwork = false)
        }
        if (fragment.length > maxLength) {
            // Largest prefix that fits. Compressed size grows with the count, closely enough for a binary search.
            var low = 0
            var high = kept.size - 1
            var best: Pair<Int, String>? = null
            while (low <= high) {
                val mid = (low + high) / 2
                val candidate = encodedFragment(listTitle, kept.subList(0, mid + 1), includesArtwork = false)
                if (candidate.length <= maxLength) { best = mid + 1 to candidate; low = mid + 1 } else high = mid - 1
            }
            best ?: return null
            truncated += kept.size - best.first
            kept = ArrayList(kept.subList(0, best.first))
            fragment = best.second
        }
        return BuildResult(url(fragment), kept.size, privateExcluded, unsupported, truncated, omitsArtwork)
    }

    fun url(fragment: String): String = "https://$HOST$PATH#$fragment"

    fun encodedFragment(title: String, shows: List<BrinkSharedShowList.Show>, includesArtwork: Boolean): String {
        val text = buildString {
            append(title)
            for (show in shows) {
                val fields = mutableListOf(show.feedUrl, show.title, if (includesArtwork) show.artworkUrl.orEmpty() else "")
                while (fields.size > 1 && fields.last().isEmpty()) fields.removeAt(fields.lastIndex)
                append('\n'); append(fields.joinToString("\t"))
            }
        }
        return CURRENT_VERSION + base64UrlEncoded(deflate(text.toByteArray(Charsets.UTF_8)))
    }

    /** Whether [link] is a show-list link at all (its payload may still be bad). */
    fun isShowListLink(link: String): Boolean {
        val uri = runCatching { URI(link.trim()) }.getOrNull() ?: return false
        return when (uri.scheme?.lowercase(Locale.ROOT)) {
            "https" -> {
                val host = uri.host?.lowercase(Locale.ROOT) ?: return false
                val path = uri.rawPath.orEmpty().lowercase(Locale.ROOT)
                (host == HOST || host == "www.$HOST") && (path == PATH || path == "$PATH/" || path == "/brink$PATH")
            }
            "brink" -> uri.host?.lowercase(Locale.ROOT) == SCHEME_HOST
            else -> false
        }
    }

    fun decode(link: String): Decoded {
        if (!isShowListLink(link)) return Decoded.Failure(DecodeFailure.NotAShowListLink)
        val hash = link.indexOf('#')
        return decodeFragment(if (hash < 0) "" else link.substring(hash + 1))
    }

    fun decodeFragment(raw: String): Decoded {
        val fragment = raw.trim()
        if (fragment.isEmpty()) return Decoded.Failure(DecodeFailure.Empty)
        if (fragment.toByteArray(Charsets.UTF_8).size > MAX_ACCEPTED_FRAGMENT_LENGTH) return Decoded.Failure(DecodeFailure.TooLarge)
        val version = fragment.substring(0, fragment.offsetByCodePoints(0, 1))
        if (version != CURRENT_VERSION) {
            // A digit or letter this build does not know is a newer format; anything else is not one of ours.
            return Decoded.Failure(if (version.all(Char::isLetterOrDigit)) DecodeFailure.UnsupportedVersion else DecodeFailure.Malformed)
        }
        val compressed = base64UrlDecoded(fragment.substring(1))?.takeIf { it.isNotEmpty() }
            ?: return Decoded.Failure(DecodeFailure.Malformed)
        val inflated = when (val result = inflate(compressed, MAX_INFLATED_BYTES)) {
            is InflateResult.Data -> result.bytes
            is InflateResult.Failed -> return Decoded.Failure(result.reason)
        }
        val text = runCatching {
            Charsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(inflated)).toString()
        }.getOrNull() ?: return Decoded.Failure(DecodeFailure.Malformed)
        val lines = text.split('\n')
        val title = clipped(sanitized(lines.first()), MAX_TITLE_LENGTH)
        val seen = HashSet<String>()
        val shows = ArrayList<BrinkSharedShowList.Show>()
        for (line in lines.drop(1)) {
            if (shows.size >= MAX_SHOWS) break
            val fields = line.split('\t')
            val feed = webUrl(fields.first()) ?: continue
            // Someone else's link: still never follow a credential-bearing feed from it, or show its token.
            if (blocksSharing(feed)) continue
            if (!seen.add(dedupeKey(feed))) continue
            shows += BrinkSharedShowList.Show(feed, fields.getOrNull(1)?.let { clipped(sanitized(it), MAX_SHOW_TITLE_LENGTH) }.orEmpty(),
                fields.getOrNull(2)?.let(::webUrl))
        }
        if (shows.isEmpty()) return Decoded.Failure(DecodeFailure.Empty)
        return Decoded.Success(BrinkSharedShowList(title.ifEmpty { null }, shows))
    }

    /** An absolute http(s) URL with a host, trimmed; null for anything else. */
    fun webUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.toByteArray(Charsets.UTF_8).size > MAX_URL_LENGTH ||
            trimmed.any { it == '\t' || it == '\n' || it == '\r' }) return null
        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "https" && scheme != "http") return null
        if (uri.host.isNullOrEmpty()) return null
        return trimmed
    }

    private fun dedupeKey(feed: String): String = BrinkFeedIdentity.key(feed) ?: feed.lowercase(Locale.ROOT)

    /** Line breaks, control and format characters become spaces, as iPhone's `CharacterSet.newlines ∪ controlCharacters`. */
    internal fun sanitized(value: String): String = buildString(value.length) {
        var index = 0
        while (index < value.length) {
            val point = value.codePointAt(index)
            val type = Character.getType(point)
            val breaking = point == '\n'.code || point == '\r'.code || point == 0x0B || point == 0x0C || point == 0x85 ||
                point == 0x2028 || point == 0x2029 || type == Character.CONTROL.toInt() || type == Character.FORMAT.toInt()
            if (breaking) append(' ') else appendCodePoint(point)
            index += Character.charCount(point)
        }
    }.trim()

    private fun clipped(value: String, limit: Int): String {
        val count = value.codePointCount(0, value.length)
        return if (count <= limit) value else value.substring(0, value.offsetByCodePoints(0, limit)).trimEnd()
    }

    fun base64UrlEncoded(bytes: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun base64UrlDecoded(value: String): ByteArray? {
        if (!value.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' }) return null
        if (value.length % 4 == 1) return null
        return runCatching { Base64.getUrlDecoder().decode(value) }.getOrNull()
    }

    /** Raw DEFLATE at zlib level 5, the level Apple's `COMPRESSION_ZLIB` writes; any raw DEFLATE reader accepts it. */
    fun deflate(bytes: ByteArray): ByteArray {
        val deflater = Deflater(5, true)
        try {
            deflater.setInput(bytes); deflater.finish()
            val out = java.io.ByteArrayOutputStream(bytes.size / 2 + 64)
            val buffer = ByteArray(4096)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally { deflater.end() }
    }

    private sealed interface InflateResult {
        class Data(val bytes: ByteArray) : InflateResult
        class Failed(val reason: DecodeFailure) : InflateResult
    }

    /** Stops one byte past [limit]: DEFLATE expands about 1000:1, so the compressed bound alone does not bound memory. */
    private fun inflate(bytes: ByteArray, limit: Int): InflateResult {
        val inflater = Inflater(true)
        try {
            inflater.setInput(bytes + 0) // nowrap needs a trailing dummy byte.
            val out = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            while (!inflater.finished()) {
                val read = try { inflater.inflate(buffer) } catch (_: DataFormatException) { return InflateResult.Failed(DecodeFailure.Malformed) }
                if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                out.write(buffer, 0, read)
                if (out.size() > limit) return InflateResult.Failed(DecodeFailure.TooLarge)
            }
            if (out.size() == 0) return InflateResult.Failed(DecodeFailure.Malformed)
            return InflateResult.Data(out.toByteArray())
        } finally { inflater.end() }
    }
}
