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
    private val showId = Regex("[a-z0-9][a-z0-9-]{0,95}")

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

    /** Resolve by public directory membership, then an exact publisher identity in a revision-bound page. */
    suspend fun companion(episode: Episode): Video? {
        val feed = urlKey(episode.feedUrl) ?: return null
        val directory = request()
        require(catalogEnvelope(directory, "directory", Instant.now()))
        check(!directory.optBoolean("disabled")) { "Video catalog unavailable" }
        val shows = directory.getJSONArray("shows")
        val show = (0 until shows.length()).asSequence().map(shows::getJSONObject)
            .filter { it.optBoolean("enabled") && matchesFeed(it, feed) }.singleOrNull() ?: return null
        val id = show.getString("show_id").also { require(showId.matches(it)) }
        val revision = directory.getString("revision")
        val seen = mutableSetOf<String>()
        val matches = mutableSetOf<Video>()
        var cursor: String? = null
        repeat(8) {
            val query = listOfNotNull("show_id" to id, cursor?.let { "cursor" to it })
            val page = request(*query.toTypedArray())
            require(page.optString("revision") == revision)
            companionPayload(page, episode, id, Instant.now())?.let(matches::add)
            val next = page.text("next_cursor") ?: return matches.singleOrNull()
            require(next.length <= 256 && seen.add(next))
            cursor = next
        }
        return matches.singleOrNull()
    }

    fun companionPayload(json: JSONObject, episode: Episode, id: String, now: Instant): Video? {
        val feed = urlKey(episode.feedUrl) ?: return null
        require(catalogEnvelope(json, "episodes", now) && json.optString("show_id") == id)
        val shows = json.getJSONArray("shows")
        require(shows.length() == 1)
        val show = shows.getJSONObject(0)
        require(show.optString("show_id") == id && show.optBoolean("enabled") && matchesFeed(show, feed))
        val boundFeed = urlKey(json.optString("feed_url"))
        require(boundFeed != null && matchesFeed(show, boundFeed))
        val guid = episode.guid.takeIf { it.isNotBlank() && it != episode.id && it != episode.audio }
        val audio = urlKey(episode.audio)
        val videos = json.getJSONArray("videos")
        val matches = (0 until videos.length()).mapNotNull { index ->
            val row = videos.optJSONObject(index) ?: return@mapNotNull null
            if (!row.optBoolean("enabled") || row.optString("episode_kind") != "full" || row.optString("show_id") != id ||
                row.optString("embed_status") != "unknown" || row.optJSONObject("time_alignment")?.optString("kind") != "unknown" ||
                urlKey(row.optString("feed_url"))?.let { matchesFeed(show, it) } != true) return@mapNotNull null
            val expectedGuid = row.text("episode_guid")
            val expectedAudio = row.text("audio_url")?.let { urlKey(it) ?: return@mapNotNull null }
            if (guid != null && expectedGuid != null && guid != expectedGuid) return@mapNotNull null
            if (audio != null && expectedAudio != null && audio != expectedAudio) return@mapNotNull null
            if ((guid == null || guid != expectedGuid) && (audio == null || audio != expectedAudio)) return@mapNotNull null
            val video = row.optString("youtube_video_id").takeIf(videoId::matches) ?: return@mapNotNull null
            Video(video, row.text("title")?.take(300) ?: episode.title)
        }
        require(matches.map(Video::id).distinct().size <= 1)
        return matches.firstOrNull()
    }

    private fun catalogEnvelope(json: JSONObject, kind: String, now: Instant): Boolean =
        json.optInt("schema_version") == 2 && json.optString("response_kind") == kind &&
            json.optString("coverage") == "verified_mappings_only" && json.text("revision") != null && fresh(json, now)

    private fun JSONObject.text(key: String): String? = (opt(key) as? String)?.takeIf(String::isNotBlank)

    private fun fresh(json: JSONObject, now: Instant): Boolean {
        val raw = json.text("generated_at") ?: return false
        val time = runCatching { Instant.parse(raw) }.getOrNull() ?: return false
        return !time.isAfter(now.plusSeconds(300)) && Duration.between(time, now) < Duration.ofDays(29)
    }

    private fun matchesFeed(show: JSONObject, feed: String): Boolean {
        if (urlKey(show.optString("feed_url")) == feed) return true
        val aliases = show.optJSONArray("feed_aliases") ?: return false
        return (0 until aliases.length()).any { urlKey(aliases.optString(it)) == feed }
    }

    private fun urlKey(raw: String): String? {
        val url = runCatching { URI(raw) }.getOrNull() ?: return null
        val scheme = url.scheme?.lowercase(Locale.ROOT)
        val host = url.host?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in setOf("http", "https") || url.rawUserInfo != null) return null
        val port = url.port.takeIf { it >= 0 && !(scheme == "http" && it == 80) && !(scheme == "https" && it == 443) }
        val authority = if (port == null) host else "$host:$port"
        return "$scheme://$authority${url.rawPath.orEmpty()}${url.rawQuery?.let { "?$it" }.orEmpty()}".removeSuffix("/")
    }

    private suspend fun request(vararg parameters: Pair<String, String>): JSONObject = withContext(Dispatchers.IO) {
        val query = parameters.joinToString("&") { (key, value) -> "$key=${URLEncoder.encode(value, "UTF-8")}" }
        val endpoint = if (query.isEmpty()) ENDPOINT else "$ENDPOINT?$query"
        val connection = URI(endpoint).toURL().openConnection() as HttpURLConnection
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
