package club.cred.brink

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URI
import java.net.URLEncoder
import java.time.Duration
import java.time.Instant
import java.util.Locale

internal object BrinkYouTubeCatalog {
    private const val ENDPOINT = "https://trybrink.app/video-catalog"
    private const val MAX_PAYLOAD = 512 * 1024
    private val channelId = Regex("UC[A-Za-z0-9_-]{22}")
    private val playlistId = Regex("(?:PL|UU|OLAK5uy_)[A-Za-z0-9_-]{8,100}")
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val handle = Regex("@[\\p{L}\\p{N}_.-]{3,50}")

    data class Video(val id: String, val title: String, val durationMs: Long = 0) {
        val url: String get() = "https://www.youtube.com/watch?v=$id"
    }

    data class Source(val id: String?, val url: String)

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

    fun uploadsPayload(json: JSONObject, expectedId: String, now: Instant = Instant.now()): List<Video> {
        require(json.optInt("schema_version") == 1 && json.optString("response_kind") == "youtube_uploads" && fresh(json, now))
        require(json.getJSONObject("channel").getString("id") == expectedId)
        val rows = json.getJSONArray("videos")
        val videos = (0 until rows.length().coerceAtMost(50)).mapNotNull { index ->
            val row = rows.optJSONObject(index) ?: return@mapNotNull null
            val id = row.optString("id").takeIf(videoId::matches) ?: return@mapNotNull null
            val title = row.optString("title").trim().take(300).takeIf(String::isNotEmpty) ?: return@mapNotNull null
            val seconds = row.optLong("duration_seconds").coerceIn(0L, Long.MAX_VALUE / 1_000L)
            Video(id, title, seconds * 1_000L)
        }.distinctBy(Video::id)
        return videos
    }

    suspend fun uploads(source: Source): List<Video> {
        val id = source.id ?: request("youtube_channel" to source.url).let { result ->
            require(result.optInt("schema_version") == 1 && result.optString("response_kind") == "youtube_channel" && fresh(result, Instant.now()))
            result.getJSONObject("channel").getString("id").also { require(channelId.matches(it)) }
        }
        return uploadsPayload(request("youtube_uploads" to id), id)
    }

    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf(String::isNotBlank)

    private fun fresh(json: JSONObject, now: Instant): Boolean {
        val raw = json.text("generated_at") ?: return false
        val time = runCatching { Instant.parse(raw) }.getOrNull() ?: return false
        return !time.isAfter(now.plusSeconds(300)) && Duration.between(time, now) < Duration.ofDays(29)
    }

    private suspend fun request(vararg parameters: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val query = parameters.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val connection = URI("$ENDPOINT?$query").toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 5_000
            connection.readTimeout = 5_000
            connection.setRequestProperty("Accept", "application/json")
            check(connection.responseCode == 200) { "Video catalog unavailable" }
            check(connection.contentLength <= MAX_PAYLOAD)
            val output = ByteArrayOutputStream()
            val buffer = ByteArray(8_192)
            val started = System.nanoTime()
            connection.inputStream.use { input ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    check(System.nanoTime() - started < 8_000_000_000L)
                    val count = input.read(buffer)
                    if (count < 0) break
                    check(output.size() + count <= MAX_PAYLOAD)
                    output.write(buffer, 0, count)
                }
            }
            JSONObject(output.toString("UTF-8"))
        } finally { connection.disconnect() }
    }
}
