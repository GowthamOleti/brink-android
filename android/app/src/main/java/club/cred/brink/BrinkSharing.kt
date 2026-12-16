package club.cred.brink

import androidx.core.graphics.get
import androidx.core.graphics.withSave
import androidx.core.graphics.withTranslation
import androidx.core.graphics.createBitmap

import androidx.core.net.toUri

import club.cred.brink.thirdparty.PocketCastsTimestamp

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.core.content.FileProvider
import androidx.core.graphics.ColorUtils
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.io.File
import java.util.Locale

/**
 * Share links. Outbound shares use Brink for iPhone's web links (`https://trybrink.app/p/<token>`, see
 * [BrinkWebShareLinks]) so every share opens the same web page. `brink://episode` stays for Engage, launcher
 * shortcuts and saved launch state. Inbound links never start playback.
 */
data class BrinkLinkedPlayback(val episodeId: String, val startMs: Long, val endMs: Long?) {
    companion object {
        internal fun from(id: String, request: BrinkShareLinks.Request): BrinkLinkedPlayback? =
            if (request.startMs > 0 || request.endMs != null) BrinkLinkedPlayback(id, request.startMs, request.endMs) else null
    }
}

internal object BrinkShareLinks {
    const val SCHEME = "brink"
    private const val HOST = "episode"
    internal const val MAX_SECONDS = 100L * 60 * 60

    /**
     * An episode when [guid] or [audio] is set, otherwise the show at [feedUrl]. [guid] may be Brink for iPhone's
     * compact episode ID (see [BrinkWebShareLinks.episodeId]). [shortId] is an unresolved `trybrink.app/p/s_<id>` link.
     */
    data class Request(val feedUrl: String, val guid: String, val audio: String, val startMs: Long, val endMs: Long? = null,
        val shortId: String = "") {
        val isShow get() = shortId.isEmpty() && guid.isEmpty() && audio.isEmpty()
    }

    fun excerpt(text: String): String = text.replace(Regex("\\s+"), " ").trim().take(2_000)
    fun clock(ms: Long): String {
        val total = (ms.coerceAtLeast(0) / 1000)
        val h = total / 3600; val m = (total % 3600) / 60; val s = total % 60
        return if (h > 0) String.format(Locale.ROOT, "%d:%02d:%02d", h, m, s) else String.format(Locale.ROOT, "%d:%02d", m, s)
    }
    fun link(episode: Episode, startMs: Long?, endMs: Long? = null): Uri? {
        if (!episode.feedUrl.startsWith("https://", true)) return null
        return Uri.Builder().scheme(SCHEME).authority(HOST).appendQueryParameter("feed", episode.feedUrl)
            .apply {
                if (episode.guid.isNotBlank()) appendQueryParameter("guid", episode.guid)
                if (episode.audio.startsWith("https://", true)) appendQueryParameter("audio", episode.audio)
                if (startMs != null && startMs > 0) appendQueryParameter("t", (startMs / 1000).toString())
                if (endMs != null && startMs != null && endMs > startMs) appendQueryParameter("end", (endMs / 1000).toString())
            }.build()
    }
    /** The Brink web link, else the publisher's episode page, else a public enclosure with a media-fragment time. */
    fun publisherLink(episode: Episode, startMs: Long?): String {
        BrinkWebShareLinks.episodeUrl(episode, startMs)?.let { return it }
        val page = episode.link.takeIf { it.startsWith("https://", true) }
        if (page != null) return page
        val audio = episode.audio.takeIf { it.startsWith("https://", true) && BrinkLinkedPrivacy.canShareMedia(it) } ?: return ""
        return if (startMs != null && startMs > 0) "$audio#t=${startMs / 1000}" else audio
    }
    /** [link] is the (possibly shortened) URL to share; see [BrinkWebShareLinks.shorten]. */
    fun shareText(context: Context, episode: Episode, startMs: Long? = null, endMs: Long? = null, quote: String? = null,
        link: String = publisherLink(episode, startMs)): String = buildString {
        quote?.let(::excerpt)?.takeIf { it.isNotEmpty() }?.let { append('“').append(it.take(500)).append("”\n\n") }
        append(episode.title).append(" — ").append(episode.showTitle)
        if (startMs != null && startMs > 0) {
            append("\n").append(if (endMs != null && endMs > startMs) "${clock(startMs)}–${clock(endMs)}"
                else context.getString(R.string.brink_ui2_share_from_time, clock(startMs)))
        }
        link.takeIf { it.isNotEmpty() }?.let { append("\n").append(it) }
    }
    /** Share text with the web link shortened like Brink for iPhone. Call off the main thread's critical path. */
    suspend fun shortShareText(context: Context, episode: Episode, startMs: Long? = null, endMs: Long? = null, quote: String? = null) =
        shareText(context, episode, startMs, endMs, quote, BrinkWebShareLinks.shorten(publisherLink(episode, startMs)))
    private fun seconds(ms: Long) = java.math.BigDecimal.valueOf(ms, 3).stripTrailingZeros().toPlainString()
    fun uri(request: Request): Uri = when {
        request.shortId.isNotEmpty() -> BrinkWebShareLinks.shortUri(request.shortId, 0).buildUpon().apply {
            if (request.startMs > 0) appendQueryParameter("time", seconds(request.startMs))
            request.endMs?.let { appendQueryParameter("end", seconds(it)) }
        }.build()
        request.isShow -> Uri.Builder().scheme("https").authority(BrinkWebShareLinks.HOST).path("/podcast")
            .appendQueryParameter("feedURL", request.feedUrl).build()
        else -> Uri.Builder().scheme(SCHEME).authority(HOST).appendQueryParameter("feed", request.feedUrl).apply {
            if (request.guid.isNotEmpty()) appendQueryParameter("guid", request.guid)
            if (request.audio.isNotEmpty()) appendQueryParameter("audio", request.audio)
            if (request.startMs > 0) appendQueryParameter("t", seconds(request.startMs))
            request.endMs?.let { appendQueryParameter("end", seconds(it)) }
        }.build()
    }
    /** Strict inbound parser: https feed, bounded identifiers and times; anything else is ignored. */
    fun parse(uri: Uri?): Request? = runCatching {
        if (uri == null) return null
        if (uri.scheme != SCHEME || uri.authority != HOST) return BrinkWebShareLinks.parse(uri)
        val allowed = setOf("feed", "guid", "audio", "t", "end")
        if (!allowed.containsAll(uri.queryParameterNames)) return null
        val feed = uri.getQueryParameter("feed")?.takeIf { it.startsWith("https://", true) && it.length <= 4096 } ?: return null
        val guid = uri.getQueryParameter("guid").orEmpty().takeIf { it.length <= 4096 } ?: return null
        val audio = uri.getQueryParameter("audio").orEmpty().takeIf { it.isEmpty() || it.startsWith("https://", true) && it.length <= 8192 } ?: return null
        if (guid.isEmpty() && audio.isEmpty()) return null
        // A present but malformed time rejects the whole link rather than silently opening at 0:00.
        val rawStart = uri.getQueryParameter("t"); val rawEnd = uri.getQueryParameter("end")
        val (start, end) = PocketCastsTimestamp.range(rawStart, rawEnd, MAX_SECONDS) ?: return null
        Request(feed, guid, audio, start, end)
    }.getOrNull()
}

/**
 * Brink for iPhone's share links, byte-compatible with `Podcast.makeBrinkShareURL` and the trybrink.app share page:
 * `/p/<token>?time=<s>`, where the token is base64url of `1␟fields` or raw-deflated `2␟fields` (whichever is shorter),
 * fields = feed, show title, artist, artwork (CDN-compressed), episode title, compact episode ID, enclosure.
 * Long links are shortened to `/p/s_<id>` by Brink's worker and fail open to the long link.
 */
internal object BrinkWebShareLinks {
    const val HOST = "trybrink.app"
    private const val API = "https://brink-summary.oletigowtham8803.workers.dev/api/"
    private const val SEPARATOR = "\u001F"
    private const val MAX_TOKEN = 4096
    private val hosts = setOf(HOST, "www.$HOST")
    private val tokenPattern = Regex("[A-Za-z0-9_-]{1,$MAX_TOKEN}")
    private val shortIdPattern = Regex("[A-Za-z0-9_-]{10,24}")
    private val pathPattern = Regex("^/(?:brink/)?p/([^/]+)$")
    private const val BASE64 = android.util.Base64.URL_SAFE or android.util.Base64.NO_PADDING or android.util.Base64.NO_WRAP

    data class Payload(val feed: String, val showTitle: String = "", val artist: String = "", val artwork: String = "",
        val episodeTitle: String = "", val episodeId: String = "", val audio: String = "")

    /** Member feeds and tokenised enclosures are the subscriber's credentials and never leave the device. */
    private fun shareable(feed: String, audio: String) = BrinkLinkedPrivacy.canShareFeed(feed) &&
        (audio.isBlank() || BrinkLinkedPrivacy.canShareMedia(audio))

    fun episodeUrl(episode: Episode, startMs: Long?): String? {
        if (episode.showId == "local-files" || !shareable(episode.feedUrl, episode.audio)) return null
        // Episode tokens leave the artist out, like iOS; the page reads it from the feed.
        return url(Payload(episode.feedUrl.trim(), episode.showTitle.trim(), "", episode.artworkUrl.trim(), episode.title.trim(),
            episodeId(episode.guid, episode.audio), episode.audio.trim()), startMs)
    }
    fun showUrl(show: Show): String? {
        if (show.id == "local-files" || !shareable(show.feedUrl, "")) return null
        return url(Payload(show.feedUrl.trim(), show.title.trim(), show.publisher.trim(), show.artworkUrl.trim()), null)
    }
    fun url(payload: Payload, startMs: Long?): String {
        val seconds = (startMs ?: 0L).coerceAtLeast(0) / 1000
        return "https://$HOST/p/${token(payload)}" + if (seconds > 0) "?time=$seconds" else ""
    }
    fun shortUri(id: String, startMs: Long): Uri = Uri.Builder().scheme("https").authority(HOST).path("/p/s_$id").apply {
        if (startMs >= 1000) appendQueryParameter("time", (startMs / 1000).toString())
    }.build()

    /** `BrinkShareID.episodeID`: the GUID (else enclosure), or a 12-byte SHA-256 prefix when longer than 64. */
    fun episodeId(guid: String, audio: String): String {
        val value = guid.trim().ifEmpty { audio.trim() }
        if (value.codePointCount(0, value.length) <= 64) return value
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return android.util.Base64.encodeToString(digest.copyOf(12), BASE64)
    }

    fun token(p: Payload): String {
        fun clamp(value: String, max: Int) =
            if (value.codePointCount(0, value.length) <= max) value else value.substring(0, value.offsetByCodePoints(0, max))
        val fields = mutableListOf(p.feed, clamp(p.showTitle.ifEmpty { p.episodeTitle }, 140), clamp(p.artist, 80),
            BrinkArtworkUrlCodec.compress(p.artwork), clamp(p.episodeTitle, 160), p.episodeId, p.audio)
        while (fields.lastOrNull()?.isEmpty() == true) fields.removeAt(fields.lastIndex)
        fun text(version: String) = (listOf(version) + fields).joinToString(SEPARATOR).toByteArray(Charsets.UTF_8)
        val v1 = android.util.Base64.encodeToString(text("1"), BASE64)
        val v2 = android.util.Base64.encodeToString(deflate(text("2")), BASE64)
        return if (v2.length < v1.length) v2 else v1
    }

    fun decode(token: String): Payload? = runCatching {
        if (!tokenPattern.matches(token)) return null
        val bytes = android.util.Base64.decode(token, BASE64)
        val text = if (bytes.size >= 2 && bytes[0] == '1'.code.toByte() && bytes[1] == 0x1F.toByte()) String(bytes, Charsets.UTF_8)
            else inflate(bytes) ?: return null
        val parts = text.split(SEPARATOR)
        if (parts.first() != "1" && parts.first() != "2") return null
        fun part(index: Int) = parts.getOrNull(index)?.trim().orEmpty()
        Payload(part(1), part(2), part(3), BrinkArtworkUrlCodec.expand(part(4)), part(5), part(6), part(7))
    }.getOrNull()

    /** `trybrink.app/p/…`, the share page's `brink://podcast?d=…` button and legacy `feedURL=` links. */
    fun parse(uri: Uri): BrinkShareLinks.Request? = runCatching {
        val rawTime = uri.getQueryParameter("time")
        val (startMs, endMs) = PocketCastsTimestamp.range(rawTime, uri.getQueryParameter("end"), BrinkShareLinks.MAX_SECONDS) ?: return null
        val web = uri.scheme.equals("https", true) && uri.host?.lowercase(Locale.ROOT) in hosts
        val app = uri.scheme == BrinkShareLinks.SCHEME && uri.authority == "podcast"
        if (!web && !app) return null
        val path = uri.path.orEmpty()
        val token = if (web) pathPattern.find(path)?.groupValues?.get(1) else uri.getQueryParameter("d") ?: uri.getQueryParameter("s")
        val payload = when {
            token != null && token.startsWith("s_") -> {
                val id = token.removePrefix("s_").takeIf(shortIdPattern::matches) ?: return null
                return BrinkShareLinks.Request("", "", "", startMs, endMs, shortId = id)
            }
            token != null -> decode(token) ?: return null
            app || path == "/podcast" || path == "/brink/podcast" -> Payload(uri.getQueryParameter("feedURL").orEmpty(),
                episodeId = uri.getQueryParameter("episodeID").orEmpty(), audio = uri.getQueryParameter("episodeAudioURL").orEmpty())
            else -> return null
        }
        val feed = payload.feed.takeIf { it.startsWith("https://", true) && it.length <= 4096 } ?: return null
        val guid = payload.episodeId.takeIf { it.length <= 4096 } ?: return null
        // iPhone shares any enclosure; Brink only follows https ones and matches the rest by ID.
        val audio = payload.audio.takeIf { it.startsWith("https://", true) && it.length <= 8192 }.orEmpty()
        BrinkShareLinks.Request(feed, guid, audio, startMs, endMs)
    }.getOrNull()

    /** Off in host tests so they never reach Brink's worker. */
    @androidx.annotation.VisibleForTesting internal var networkEnabled = true

    private val shortened = object : LinkedHashMap<String, String>(16, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>) = size > 32
    }

    /** `POST /api/shorten`. Returns [url] unchanged when it is not a long Brink link or the worker fails. */
    suspend fun shorten(url: String): String {
        val uri = url.toUri()
        val token = uri.path?.takeIf { uri.host == HOST }?.let(pathPattern::find)?.groupValues?.get(1)
            ?.takeIf { networkEnabled && !it.startsWith("s_") && tokenPattern.matches(it) } ?: return url
        val query = uri.query?.takeIf { Regex("time=\\d{1,8}").matches(it) }
        synchronized(shortened) { shortened[url] }?.let { return it }
        val short = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val body = org.json.JSONObject().put("token", token).apply { query?.let { put("query", it) } }.toString()
                val id = request("shorten", body).getString("id").takeIf(shortIdPattern::matches) ?: return@runCatching null
                "https://$HOST/p/s_$id"
            }.getOrNull()
        } ?: return url
        synchronized(shortened) { shortened[url] = short }
        return short
    }

    /** `GET /api/resolve/<id>`, validated like the share page; null when the record is missing or malformed. */
    suspend fun resolve(request: BrinkShareLinks.Request): BrinkShareLinks.Request? = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        runCatching {
            if (!networkEnabled || !shortIdPattern.matches(request.shortId)) return@runCatching null
            val record = request("resolve/${request.shortId}", null)
            val token = record.getString("token").takeIf { tokenPattern.matches(it) && !it.startsWith("s_") } ?: return@runCatching null
            val query = record.optString("query").takeIf { Regex("time=\\d{1,8}").matches(it) }
            val resolved = parse(("https://$HOST/p/$token" + (query?.let { "?$it" } ?: "")).toUri()) ?: return@runCatching null
            if (request.startMs > 0 || request.endMs != null) resolved.copy(startMs = request.startMs, endMs = request.endMs) else resolved
        }.getOrNull()
    }

    private fun request(path: String, body: String?): org.json.JSONObject {
        val connection = java.net.URI(API + path).toURL().openConnection() as java.net.HttpURLConnection
        try {
            // Don't hold up the share sheet: fail fast and fall back to the long link.
            connection.connectTimeout = 4_000; connection.readTimeout = 4_000
            connection.instanceFollowRedirects = false; connection.useCaches = false
            connection.setRequestProperty("Accept", "application/json")
            if (body != null) {
                connection.requestMethod = "POST"; connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            }
            check(connection.responseCode in 200..299)
            val bytes = connection.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(1024)
                while (true) { val read = input.read(buffer); if (read < 0) break; out.write(buffer, 0, read); check(out.size() <= 8192) }
                out.toByteArray()
            }
            return org.json.JSONObject(String(bytes, Charsets.UTF_8))
        } finally { connection.disconnect() }
    }

    private fun deflate(bytes: ByteArray): ByteArray {
        val deflater = java.util.zip.Deflater(java.util.zip.Deflater.DEFAULT_COMPRESSION, true)
        try {
            deflater.setInput(bytes); deflater.finish()
            val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(1024)
            while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
            return out.toByteArray()
        } finally { deflater.end() }
    }

    /** Raw inflate, bounded like the share page (32 KB) so a crafted link cannot balloon in memory. */
    private fun inflate(bytes: ByteArray): String? {
        val inflater = java.util.zip.Inflater(true)
        try {
            inflater.setInput(bytes + 0) // nowrap needs a trailing dummy byte.
            val out = java.io.ByteArrayOutputStream(); val buffer = ByteArray(1024)
            while (!inflater.finished()) {
                val read = inflater.inflate(buffer)
                if (read == 0 && (inflater.needsInput() || inflater.needsDictionary())) return null
                out.write(buffer, 0, read)
                if (out.size() > 32_768) return null
            }
            return String(out.toByteArray(), Charsets.UTF_8)
        } finally { inflater.end() }
    }
}

/** `BrinkArtworkURLCodec`: shortens common podcast CDN prefixes inside share tokens. */
internal object BrinkArtworkUrlCodec {
    private class Rule(val prefix: String, val sentinel: String, val appleSize: Boolean = false)
    private val rules = listOf(
        Rule("https://is1-ssl.mzstatic.com/image/thumb/Podcasts", "~a:", appleSize = true),
        Rule("https://content.megaphone.fm/podcast/", "~m:"),
        Rule("https://image.simplecastcdn.com/images/", "~s:"),
        Rule("https://content.production.cdn.art19.com/images/", "~r:"),
        Rule("https://d3t3ozftmdmh3i.cloudfront.net/", "~o:"),
        Rule("https://media.npr.org/assets/img/", "~n:"),
    )
    private val appleSizeSuffix = Regex("/\\d+x\\d+bb\\.[A-Za-z0-9]+$")

    fun compress(url: String): String {
        val rule = rules.firstOrNull { url.startsWith(it.prefix) } ?: return url
        val body = url.removePrefix(rule.prefix)
        return rule.sentinel + if (rule.appleSize) body.replace(appleSizeSuffix, "") else body
    }
    fun expand(encoded: String): String {
        val rule = rules.firstOrNull { encoded.startsWith(it.sentinel) } ?: return encoded
        val body = encoded.removePrefix(rule.sentinel)
        return rule.prefix + body + if (rule.appleSize && !appleSizeSuffix.containsMatchIn(body)) "/600x600bb.jpg" else ""
    }
}

internal object BrinkBookmarkSharing {
    fun canShare(episode: Episode?): Boolean = episode != null && episode.showId != "local-files" &&
        listOf(episode.feedUrl, episode.audio).all { raw -> runCatching {
            val uri = java.net.URI(raw)
            uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null
        }.getOrDefault(false) }

    /** A saved note stays private; the saved transcript passage is shared, or the bookmark's title without one (iPhone). */
    suspend fun text(context: Context, episode: Episode, bookmark: Bookmark): String? {
        if (bookmark.episodeId != episode.id || !canShare(episode)) return null
        return BrinkShareLinks.shortShareText(context, episode, bookmark.positionMs.coerceAtLeast(0),
            quote = bookmark.excerpt.ifBlank { bookmark.title }.takeIf { it.isNotBlank() })
    }
}

/** Share cards: square, story and landscape images with the episode artwork, rendered off the main thread. */
enum class BrinkCardFormat(val label: String, val width: Int, val height: Int) {
    Square("Square", 1080, 1080), Story("Story", 1080, 1920), Landscape("Landscape", 1920, 1080)
}

enum class BrinkCardStyle(val label: Int) {
    Cover(R.string.brink_card_cover), Editorial(R.string.brink_card_editorial), Split(R.string.brink_card_split), Minimal(R.string.brink_card_minimal)
}

internal data class BrinkCardContent(val title: String, val subtitle: String, val artwork: Int, val artworkUrl: String) {
    constructor(episode: Episode) : this(episode.title, episode.showTitle, episode.artwork, episode.artworkUrl)
    constructor(show: Show) : this(show.title, show.publisher, show.artwork, show.artworkUrl)
}

internal object BrinkShareCards {
    suspend fun render(context: Context, card: BrinkCardContent, format: BrinkCardFormat, caption: String?,
        style: BrinkCardStyle, outputWidth: Int = format.width, outputHeight: Int = format.height): Bitmap {
        require(outputWidth in 240..1920 && outputHeight in 240..1920)
        val art = try {
            val result = coil3.SingletonImageLoader.get(context).execute(coil3.request.ImageRequest.Builder(context)
                .data(card.artworkUrl.ifBlank { null } ?: card.artwork).size(minOf(900, outputWidth, outputHeight)).allowHardware(false)
                .memoryCachePolicy(coil3.request.CachePolicy.DISABLED).build())
            (result as? coil3.request.SuccessResult)?.image?.toBitmap()
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        currentCoroutineContext().ensureActive()
        val bitmap = createBitmap(outputWidth, outputHeight)
        val canvas = Canvas(bitmap)
        val dark = 0xFF151515.toInt()
        val white = android.graphics.Color.WHITE
        val accent = art?.let { it[it.width / 2, it.height / 2] }?.let { ColorUtils.setAlphaComponent(it, 255) } ?: 0xFF303030.toInt()
        val background = when (style) {
            BrinkCardStyle.Cover -> accent
            BrinkCardStyle.Editorial -> 0xFFFAF7F0.toInt()
            BrinkCardStyle.Split -> ColorUtils.blendARGB(white, accent, .16f)
            BrinkCardStyle.Minimal -> 0xFFFAFAFA.toInt()
        }
        val ink = if (ColorUtils.calculateContrast(dark, background) >= ColorUtils.calculateContrast(white, background)) dark else white
        val secondaryInk = ColorUtils.blendARGB(ink, background, .22f)
        canvas.drawColor(background)
        val shortEdge = minOf(outputWidth, outputHeight).toFloat()
        val margin = shortEdge * .075f
        val landscape = format == BrinkCardFormat.Landscape
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        fun artwork(x: Float, y: Float, size: Float) {
            val rect = RectF(x, y, x + size, y + size)
            val radius = shortEdge * .022f
            if (art == null) {
                paint.color = ColorUtils.blendARGB(background, ink, .12f)
                canvas.drawRoundRect(rect, radius, radius, paint)
                return
            }
            val crop = minOf(art.width, art.height)
            val left = (art.width - crop) / 2
            val top = (art.height - crop) / 2
            canvas.withSave {
                val clip = android.graphics.Path().apply { addRoundRect(rect, radius, radius, android.graphics.Path.Direction.CW) }
                canvas.clipPath(clip)
                canvas.drawBitmap(art, android.graphics.Rect(left, top, left + crop, top + crop), rect, paint)
            }
        }
        val scale = shortEdge / 1080f
        fun textBlock(x: Float, start: Float, width: Float, titleSize: Float, centered: Boolean = false, serif: Boolean = false) {
            var y = start
            val alignment = if (centered) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL
            fun block(text: String, size: Float, color: Int, bold: Boolean, maxLines: Int) {
                if (text.isBlank()) return
                val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    this.color = color
                    textSize = size * scale
                    typeface = Typeface.create(if (bold && serif) "serif" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
                }
                val textWidth = width.toInt().coerceAtLeast(1)
                val layout = StaticLayout.Builder.obtain(text, 0, text.length, p, textWidth)
                    .setAlignment(alignment).setIncludePad(false).setMaxLines(maxLines).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
                canvas.withTranslation(x, y) { layout.draw(canvas) }
                y += layout.height + size * scale * .28f
            }
            block(card.title, titleSize, ink, true, 3)
            block(card.subtitle, 36f, secondaryInk, false, 2)
            if (caption != null) block(caption, 30f, secondaryInk, false, 2)
        }
        val width = outputWidth - 2 * margin
        when (style) {
            BrinkCardStyle.Cover -> {
                val size = shortEdge * if (landscape) .64f else .49f
                if (landscape) {
                    artwork(margin, (outputHeight - size) / 2, size)
                    textBlock(margin * 2 + size, outputHeight * .27f, width - margin - size, 66f)
                } else {
                    val top = outputHeight * if (format == BrinkCardFormat.Story) .18f else .07f
                    artwork((outputWidth - size) / 2, top, size)
                    textBlock(margin, top + size + margin * .7f, width, 61f, centered = true)
                }
            }
            BrinkCardStyle.Editorial -> {
                val size = shortEdge * .31f
                textBlock(margin, outputHeight * .17f, if (landscape) width - size - margin else width, 76f, serif = true)
                artwork(outputWidth - margin - size, outputHeight - margin - size, size)
            }
            BrinkCardStyle.Split -> {
                val size = shortEdge * if (landscape) .54f else .35f
                artwork(margin, (outputHeight - size) / 2, size)
                textBlock(margin * 1.65f + size, outputHeight * .30f, width - margin * .65f - size, 52f)
            }
            BrinkCardStyle.Minimal -> {
                val size = shortEdge * .14f
                textBlock(margin, outputHeight * .26f, width, 82f)
                artwork(outputWidth - margin - size, outputHeight - margin - size, size)
            }
        }
        TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = secondaryInk; textSize = 34f * scale }
            .let { canvas.drawText("Brink", margin, outputHeight - margin * .6f, it) }
        return bitmap
    }

    /** Writes into cache/shares (exposed only through Brink's FileProvider) and returns a share intent. */
    fun shareFile(context: Context, file: File, mime: String, text: String?): Intent {
        val uri = FileProvider.getUriForFile(context, context.packageName + ".shares", file)
        return Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = mime; putExtra(Intent.EXTRA_STREAM, uri); text?.let { putExtra(Intent.EXTRA_TEXT, it) }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, context.getString(R.string.brink_ui_share_29887a)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    fun shareDirectory(context: Context): File = File(context.cacheDir, "shares").apply {
        mkdirs()
        // Keep only recent share files so the cache cannot grow without bound.
        listFiles()?.sortedByDescending { it.lastModified() }?.drop(6)?.forEach { it.delete() }
    }
}
