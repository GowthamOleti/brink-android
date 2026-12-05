package club.cred.brink

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/**
 * YouTube channels and playlists as *feeds*, matching iOS `BrinkYouTubeFeedURL`.
 *
 * A pasted link becomes `https://www.youtube.com/feeds/videos.xml?channel_id=UC…`. That URL is the show's identity
 * only: Brink never fetches it. Uploads come from Brink's backend through the YouTube Data API
 * ([BrinkYouTubeCatalog]), as YouTube's Developer Policies require. Each episode's media URL is a watch URL, which
 * plays in the embedded YouTube player rather than in the audio player.
 */
internal object BrinkYouTubeFeedUrl {
    const val FEED_PATH = "/feeds/videos.xml"
    const val MIME_TYPE = "video/youtube"
    private val hosts = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtu.be", "www.youtu.be")
    private val videoId = Regex("[A-Za-z0-9_-]{11}")

    private data class Parts(val host: String, val path: String, val query: Map<String, String>) {
        val segments: List<String> get() = path.split('/').filter(String::isNotEmpty)
    }

    fun isFeedUrl(raw: String?): Boolean {
        val parts = parts(raw) ?: return false
        return parts.path.endsWith(FEED_PATH) && listOf("channel_id", "playlist_id").any { !parts.query[it].isNullOrEmpty() }
    }

    fun isWatchUrl(raw: String?): Boolean = videoId(raw) != null

    fun isWatch(episode: Episode): Boolean = episode.mimeType == MIME_TYPE || isWatchUrl(episode.audio)

    fun videoId(raw: String?): String? {
        val parts = parts(raw) ?: return null
        val path = parts.path.lowercase(Locale.ROOT)
        val candidate = when {
            parts.host.endsWith("youtu.be") -> parts.path.trim('/')
            path == "/watch" -> parts.query["v"]
            listOf("/shorts/", "/embed/", "/live/", "/v/").any(path::startsWith) -> parts.segments.getOrNull(1)
            else -> null
        }
        return candidate?.takeIf(videoId::matches)
    }

    fun watchUrl(id: String): String = "https://www.youtube.com/watch?v=$id"
    fun thumbnailUrl(id: String): String = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
    fun feedUrlForChannel(id: String): String = "https://www.youtube.com$FEED_PATH?channel_id=$id"
    fun feedUrlForPlaylist(id: String): String = "https://www.youtube.com$FEED_PATH?playlist_id=$id"

    /** The channel (`UC…`) or playlist id a YouTube feed URL names. */
    fun sourceId(raw: String?): String? {
        val parts = parts(raw)?.takeIf { it.path.endsWith(FEED_PATH) } ?: return null
        return parts.query["channel_id"]?.takeIf(String::isNotBlank) ?: parts.query["playlist_id"]?.takeIf(String::isNotBlank)
    }

    fun canonicalFeedUrl(raw: String): String? {
        val parts = parts(raw)?.takeIf { it.path.endsWith(FEED_PATH) } ?: return null
        parts.query["channel_id"]?.let { return if (isValidChannelId(it)) feedUrlForChannel(it) else null }
        val playlist = parts.query["playlist_id"]?.takeIf { isValidPlaylistId(it) && isFollowablePlaylistId(it) } ?: return null
        return channelIdFromUploads(playlist)?.let(::feedUrlForChannel) ?: feedUrlForPlaylist(playlist)
    }

    fun isYouTubeLink(raw: String?): Boolean = parts(raw) != null

    sealed interface Target {
        /** A feed URL read straight off the link. */
        data class Feed(val url: String) : Target
        /** A handle, custom URL or video link, resolved to a channel by Brink's backend. */
        data class ChannelLookup(val link: String) : Target
    }

    fun target(raw: String): Target? {
        val parts = parts(raw) ?: return null
        if (parts.path.endsWith(FEED_PATH)) return canonicalFeedUrl(raw)?.let(Target::Feed)
        parts.query["list"]?.takeIf { it.isNotEmpty() && isValidPlaylistId(it) && isFollowablePlaylistId(it) }?.let { list ->
            // A channel's uploads playlist is the channel, so it cannot sit in the library twice.
            return Target.Feed(channelIdFromUploads(list)?.let(::feedUrlForChannel) ?: feedUrlForPlaylist(list))
        }
        val segments = parts.segments
        val channelIndex = segments.indexOf("channel")
        if (channelIndex >= 0) segments.getOrNull(channelIndex + 1)?.takeIf(::isValidChannelId)?.let {
            return Target.Feed(feedUrlForChannel(it))
        }
        // Each lookup spends a small per-address allowance on the backend; only send links that can name a channel.
        if (!namesSource(parts, raw)) return null
        return canonicalized(parts)?.let(Target::ChannelLookup)
    }

    /** Mixes, Watch Later and Liked lists are per viewer; the Data API never serves them. */
    fun isFollowablePlaylistId(value: String): Boolean = !value.startsWith("RD") && value !in setOf("WL", "LL", "LM")

    fun channelIdFromUploads(value: String): String? {
        if (value.length != 24 || !value.startsWith("UU")) return null
        return ("UC" + value.drop(2)).takeIf(::isValidChannelId)
    }

    fun isValidChannelId(value: String): Boolean = value.length == 24 && value.startsWith("UC") && value.all(::identifierChar)
    fun isValidPlaylistId(value: String): Boolean = value.length in 2..64 && value.all(::identifierChar)

    /** The YouTube link in a paste, a share ("Title\nhttps://…") or a sentence ("see youtube.com/@x."). The last one wins. */
    fun linkFromSearchInput(raw: String): String? {
        if (!raw.contains("youtu", ignoreCase = true)) return null
        val wrappers = "<>\"'()[]{}“”‘’"
        val punctuation = ".,;:!?"
        return raw.split(Regex("\\s+")).asReversed().asSequence()
            .filter { it.contains("youtu", ignoreCase = true) }
            .map { it.trim { char -> char in wrappers }.trim { char -> char in punctuation } }
            .mapNotNull(BrinkFeedUrlPolicy::normalize)
            .firstOrNull(::isYouTubeLink)
    }

    private val reservedFirstSegments = setOf("results", "feed", "feeds", "hashtag", "playlist", "channel", "watch", "shorts",
        "embed", "live", "v", "gaming", "premium", "account", "signin", "logout", "upload", "redirect", "trending", "podcasts",
        "kids", "music", "about", "howyoutubeworks", "creators", "t", "s")

    private fun namesSource(parts: Parts, raw: String): Boolean {
        val video = videoId(raw) != null
        if (parts.host.endsWith("youtu.be")) return video
        val first = parts.segments.firstOrNull()?.lowercase(Locale.ROOT) ?: return false
        if (video) return true
        if (first == "c" || first == "user") return parts.segments.size >= 2
        if (first.startsWith("@")) return first.length - 1 >= 3
        return first !in reservedFirstSegments
    }

    private fun canonicalized(parts: Parts): String? {
        val identity = parts.query.filter { (key, value) ->
            key in setOf("v", "list", "channel_id", "playlist_id") && (key != "list" || isFollowablePlaylistId(value))
        }
        val host = if (parts.host.endsWith("youtu.be")) parts.host else "www.youtube.com"
        val query = identity.entries.joinToString("&") { "${it.key}=${it.value}" }.ifEmpty { null }
        return runCatching { URI("https", host, parts.path.ifEmpty { "/" }, query, null).toASCIIString() }.getOrNull()
    }

    private fun identifierChar(char: Char) = char in 'A'..'Z' || char in 'a'..'z' || char in '0'..'9' || char == '-' || char == '_'

    private fun parts(raw: String?): Parts? {
        // Episode rows ask isWatchUrl for every ordinary enclosure; skip parsing those.
        if (raw == null || !raw.contains("youtu", ignoreCase = true)) return null
        val uri = runCatching { URI(raw.trim()) }.getOrNull() ?: return null
        val host = uri.host?.lowercase(Locale.ROOT)?.takeIf { it in hosts } ?: return null
        if (uri.scheme?.lowercase(Locale.ROOT) !in setOf("http", "https")) return null
        val query = uri.rawQuery.orEmpty().split('&').filter { '=' in it }.associate { part ->
            val key = runCatching { URLDecoder.decode(part.substringBefore('='), "UTF-8") }.getOrDefault("")
            val value = runCatching { URLDecoder.decode(part.substringAfter('='), "UTF-8") }.getOrDefault("")
            key to value
        }
        return Parts(host, uri.path.orEmpty(), query)
    }
}

/** Which search queries read as a feed link, matching iOS `SearchFeedLinkQuery`. */
internal object BrinkSearchLinkQuery {
    /**
     * A scheme or YouTube link is unambiguous. Beyond those, a single token with a dot is a URL rather than a show
     * name: "this american life" has spaces, "radiolab.org" does not.
     */
    fun isLinkLike(query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.length <= 4) return false
        val normalized = BrinkFeedUrlPolicy.normalize(trimmed) ?: return false
        if (BrinkYouTubeFeedUrl.isYouTubeLink(normalized)) return true
        if ("://" in trimmed.lowercase(Locale.ROOT)) return true
        return ' ' !in trimmed && '.' in trimmed
    }

    /** A link no show name could be: it has a scheme or a path after its host. "radiolab.org" may be a show's name. */
    fun isExplicit(query: String): Boolean {
        val trimmed = query.trim()
        if (!isLinkLike(trimmed)) return false
        return "://" in trimmed || (' ' !in trimmed && '/' in trimmed)
    }
}
