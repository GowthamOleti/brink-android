package club.cred.brink

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * YouTube metadata from Brink's backend, which reads it through the YouTube Data API (iOS `BrinkYouTubeDataClient`).
 * The app never fetches youtube.com pages or feeds itself. The backend drops made-for-kids, non-embeddable, private,
 * live and upcoming videos.
 *
 * Contract (`/video-catalog`, schema 1):
 * - `?youtube_channel=<link>` → `{"response_kind":"youtube_channel","channel":{…}}`
 * - `?youtube_uploads=<channel or playlist id>` → `{"response_kind":"youtube_uploads","channel":{…},"videos":[…]}`
 */
internal object BrinkYouTubeCatalog {
    private const val ENDPOINT = "https://trybrink.app/video-catalog"
    private const val MAX_PAYLOAD = 512 * 1024
    private const val MAX_VIDEOS = 50
    private val channelId = Regex("UC[A-Za-z0-9_-]{22}")
    private val playlistId = Regex("(?:PL|UU|OLAK5uy_)[A-Za-z0-9_-]{8,100}")
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val handle = Regex("@[\\p{L}\\p{N}_.-]{3,50}")

    data class Video(val id: String, val title: String, val durationMs: Long = 0) {
        val url: String get() = "https://www.youtube.com/watch?v=$id"
    }

    data class Source(val id: String?, val url: String)

    enum class LookupFailure { NotFound, DailyLimit, RateLimited, InProgress, Unavailable }
    class LookupException(val failure: LookupFailure) : Exception("YouTube lookup failed: $failure")

    data class Channel(val id: String, val title: String, val description: String = "", val thumbnailUrl: String = "")
    data class Upload(val id: String, val title: String, val description: String = "", val publishedAt: Long = 0,
        val durationSeconds: Long = 0, val thumbnailUrl: String = "")
    data class Uploads(val channel: Channel, val videos: List<Upload>)

    fun sourceUrl(id: String): String = when {
        channelId.matches(id) -> "https://www.youtube.com/channel/$id"
        playlistId.matches(id) -> "https://www.youtube.com/playlist?list=$id"
        else -> error("Invalid YouTube source")
    }

    /** Pass only the canonical public YouTube identity to the catalog, dropping tracking parameters. */
    fun source(raw: String): Source? {
        if (raw.length > 2_048) return null
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        if (!uri.scheme.equals("https", ignoreCase = true) || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) return null
        val host = uri.host?.lowercase(Locale.ROOT)
        val path = uri.path.orEmpty().trim('/').split('/')
        val query = uri.rawQuery.orEmpty().split('&')
        fun argument(key: String) = query.mapNotNull { it.takeIf { part -> part.startsWith("$key=") }?.substringAfter('=') }.singleOrNull()
        if (host == "youtu.be") return path.singleOrNull()?.takeIf(videoId::matches)?.let { Source(null, Video(it, "").url) }
        if (host !in setOf("youtube.com", "www.youtube.com", "m.youtube.com")) return null
        if (path.first() == "playlist") return argument("list")?.takeIf(playlistId::matches)?.let { Source(it, sourceUrl(it)) }
        if (path.first() == "watch") return argument("v")?.takeIf(videoId::matches)?.let { Source(null, Video(it, "").url) }
        if (path.first() == "channel") return path.getOrNull(1)?.takeIf(channelId::matches)?.let { Source(it, sourceUrl(it)) }
        return path.first().takeIf(handle::matches)?.let { Source(null, URI("https", "www.youtube.com", "/$it", null).toASCIIString()) }
    }

    fun uploadsPayload(json: JSONObject, expectedId: String, now: Instant = Instant.now()): List<Video> =
        uploadsResult(json, expectedId, now).videos.map { Video(it.id, it.title, it.durationSeconds * 1_000L) }

    fun channelResult(json: JSONObject, now: Instant = Instant.now()): Channel {
        require(json.optInt("schema_version") == 1 && json.optString("response_kind") == "youtube_channel" && fresh(json, now))
        return channel(json.getJSONObject("channel")).also { require(BrinkYouTubeFeedUrl.isValidChannelId(it.id)) }
    }

    /** One malformed row is skipped rather than costing the listener the whole channel. */
    fun uploadsResult(json: JSONObject, expectedId: String, now: Instant = Instant.now()): Uploads {
        require(json.optInt("schema_version") == 1 && json.optString("response_kind") == "youtube_uploads" && fresh(json, now))
        val channel = channel(json.getJSONObject("channel"))
        require(channel.id == expectedId)
        val rows = json.getJSONArray("videos")
        val videos = (0 until rows.length().coerceAtMost(MAX_VIDEOS)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id").takeIf(videoId::matches) ?: return@mapNotNull null
            val title = row.optString("title").trim().take(300).takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val published = row.text("published_at")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() } ?: 0L
            Upload(id, title, row.text("description").orEmpty().take(20_000), published,
                row.optLong("duration_seconds").coerceIn(0L, Long.MAX_VALUE / 1_000L),
                row.text("thumbnail_url")?.takeIf { it.startsWith("https://") }.orEmpty())
        }.distinctBy(Upload::id)
        return Uploads(channel, videos)
    }

    private fun channel(json: JSONObject): Channel {
        val id = json.getString("id")
        require(BrinkYouTubeFeedUrl.isValidChannelId(id) || BrinkYouTubeFeedUrl.isValidPlaylistId(id))
        return Channel(id, json.text("title")?.trim()?.take(300).orEmpty(), json.text("description").orEmpty().take(20_000),
            json.text("thumbnail_url")?.takeIf { it.startsWith("https://") }.orEmpty())
    }

    /** Blocking; call off the main thread. [checkActive] throws to abandon the request. */
    fun resolveChannel(link: String, checkActive: () -> Unit = {}): Channel =
        parsed { channelResult(request("youtube_channel", link, checkActive)) }

    /** Newest-first uploads of a channel (`UC…`) or the items of a playlist. Blocking. */
    fun uploads(sourceId: String, checkActive: () -> Unit = {}): Uploads {
        if (!BrinkYouTubeFeedUrl.isValidChannelId(sourceId) && !BrinkYouTubeFeedUrl.isValidPlaylistId(sourceId))
            throw LookupException(LookupFailure.NotFound)
        return parsed { uploadsResult(request("youtube_uploads", sourceId, checkActive), sourceId) }
    }

    private inline fun <T> parsed(block: () -> T): T = try { block() }
        catch (failure: LookupException) { throw failure }
        catch (failure: java.io.IOException) { throw failure }
        catch (_: org.json.JSONException) { throw LookupException(LookupFailure.Unavailable) }
        catch (_: IllegalArgumentException) { throw LookupException(LookupFailure.Unavailable) }

    /**
     * The uploads as an RSS document, so a YouTube show is stored, refreshed and merged by the same feed pipeline as
     * any podcast. Each item's enclosure is the watch URL, typed [BrinkYouTubeFeedUrl.MIME_TYPE].
     */
    fun rss(uploads: Uploads): String = buildString {
        val channel = uploads.channel
        append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        append("<rss version=\"2.0\" xmlns:itunes=\"http://www.itunes.com/dtds/podcast-1.0.dtd\"><channel>")
        element("title", channel.title.ifBlank { "YouTube" })
        element("link", sourceUrl(channel.id))
        element("description", channel.description)
        element("author", channel.title)
        if (channel.thumbnailUrl.isNotBlank()) append("<itunes:image href=\"").append(escape(channel.thumbnailUrl)).append("\"/>")
        for (video in uploads.videos) {
            append("<item>")
            element("title", video.title)
            element("guid", video.id)
            element("link", BrinkYouTubeFeedUrl.watchUrl(video.id))
            element("description", video.description)
            if (video.publishedAt > 0) element("pubDate", DateTimeFormatter.RFC_1123_DATE_TIME
                .format(Instant.ofEpochMilli(video.publishedAt).atOffset(ZoneOffset.UTC)))
            if (video.durationSeconds > 0) append("<itunes:duration>").append(video.durationSeconds).append("</itunes:duration>")
            append("<itunes:image href=\"").append(escape(video.thumbnailUrl.ifBlank { BrinkYouTubeFeedUrl.thumbnailUrl(video.id) })).append("\"/>")
            append("<enclosure url=\"").append(escape(BrinkYouTubeFeedUrl.watchUrl(video.id)))
                .append("\" type=\"").append(BrinkYouTubeFeedUrl.MIME_TYPE).append("\" length=\"0\"/>")
            append("</item>")
        }
        append("</channel></rss>")
    }

    private fun StringBuilder.element(name: String, value: String) {
        append('<').append(name).append('>').append(escape(value)).append("</").append(name).append('>')
    }

    /** XML 1.0 text: escape markup and drop characters the parser would reject. */
    internal fun escape(value: String): String = buildString(value.length) {
        for (char in value) when {
            char == '&' -> append("&amp;")
            char == '<' -> append("&lt;")
            char == '>' -> append("&gt;")
            char == '"' -> append("&quot;")
            char == '\'' -> append("&apos;")
            char == '\t' || char == '\n' || char == '\r' -> append(char)
            char < ' ' || char == '￾' || char == '￿' -> Unit
            else -> append(char)
        }
    }

    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf(String::isNotBlank)

    private fun fresh(json: JSONObject, now: Instant): Boolean {
        val raw = json.text("generated_at") ?: return false
        val time = runCatching { Instant.parse(raw) }.getOrNull() ?: return false
        return !time.isAfter(now.plusSeconds(300)) && Duration.between(time, now) < Duration.ofDays(29)
    }

    internal fun failure(status: Int, body: String): LookupFailure = when (status) {
        400, 404 -> LookupFailure.NotFound
        429 -> LookupFailure.RateLimited
        503 -> when (runCatching { JSONObject(body).optString("reason") }.getOrDefault("")) {
            "daily_budget_exhausted", "daily_search_budget_exhausted", "quota_exhausted" -> LookupFailure.DailyLimit
            "resolution_in_progress" -> LookupFailure.InProgress
            else -> LookupFailure.Unavailable
        }
        else -> LookupFailure.Unavailable
    }

    /** A pasted link carries `&` and `=`; encode the value strictly. */
    private fun encode(value: String): String = buildString {
        for (byte in value.toByteArray(Charsets.UTF_8)) {
            val char = (byte.toInt() and 0xff).toChar()
            if (char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char in "-._~") append(char)
            else append('%').append("%02X".format(byte.toInt() and 0xff))
        }
    }

    private fun request(name: String, value: String, checkActive: () -> Unit): JSONObject {
        checkActive()
        val connection = URI("$ENDPOINT?$name=${encode(value)}").toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 15_000
            connection.setRequestProperty("Accept", "application/json")
            val status = connection.responseCode
            if (status != 200) {
                val body = runCatching { connection.errorStream?.let { read(it, checkActive, 8 * 1024) } }.getOrNull().orEmpty()
                throw LookupException(failure(status, body))
            }
            if (connection.contentLengthLong > MAX_PAYLOAD) throw LookupException(LookupFailure.Unavailable)
            return JSONObject(connection.inputStream.use { read(it, checkActive, MAX_PAYLOAD) })
        } finally { connection.disconnect() }
    }

    private fun read(input: InputStream, checkActive: () -> Unit, limit: Int): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(8_192)
        val started = System.nanoTime()
        while (true) {
            checkActive()
            if (System.nanoTime() - started >= 20_000_000_000L) throw LookupException(LookupFailure.Unavailable)
            val count = input.read(buffer)
            if (count < 0) break
            if (output.size() + count > limit) throw LookupException(LookupFailure.Unavailable)
            output.write(buffer, 0, count)
        }
        return output.toString("UTF-8")
    }
}
