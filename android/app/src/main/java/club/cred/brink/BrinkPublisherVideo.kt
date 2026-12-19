package club.cred.brink

import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import java.net.URI
import java.util.Locale

internal object BrinkPublisherVideo {
    const val NAMESPACE = "https://podcastindex.org/namespace/1.0"
    const val HLS_TYPE = "application/x-mpegurl"
    const val MAX_URL_LENGTH = 20_000
    const val ITEM_ALTERNATE = "brink.publisherVideo"
    private val hlsTypes = setOf(HLS_TYPE, "application/vnd.apple.mpegurl", "application/mpegurl",
        "audio/mpegurl", "audio/x-mpegurl", "vnd.apple.mpegurl")

    fun isHlsType(type: String): Boolean = type in hlsTypes

    fun isHls(url: String, mimeType: String = ""): Boolean =
        isHlsType(mimeType.substringBefore(';').trim().lowercase(Locale.ROOT)) ||
            url.substringBefore('#').substringBefore('?').endsWith(".m3u8", ignoreCase = true)

    fun httpsUrl(raw: String): String? {
        val url = raw.trim()
        if (url.isEmpty() || url.length > MAX_URL_LENGTH) return null
        val parsed = runCatching { URI(url) }.getOrNull() ?: return null
        if (parsed.host.isNullOrBlank() || parsed.userInfo != null) return null
        return when (parsed.scheme?.lowercase(Locale.ROOT)) {
            "http", "https" -> "https:" + url.substringAfter(':')
            else -> null
        }
    }

    fun alternate(episode: Episode, preferVideo: Boolean, hasOfflineCopy: Boolean): String? {
        val url = episode.publisherHlsUrl ?: return null
        if (!preferVideo || hasOfflineCopy || !episode.audio.startsWith("https://", true) || isHls(episode.audio, episode.mimeType)) return null
        return url.takeUnless { it == episode.audio }
    }

    /** HLS streams and YouTube videos (which play only in YouTube's embedded player) have no file to download. */
    fun canDownload(episode: Episode): Boolean = !isHls(episode.audio, episode.mimeType) && !BrinkYouTubeFeedUrl.isWatch(episode)

    /** The caller verifies the failed item was queued as an alternate. Its signed URL may have since refreshed. */
    fun canFallBack(episode: Episode, failedUrl: String): Boolean =
        canDownload(episode) && episode.audio.startsWith("https://", true) && episode.audio != failedUrl

    fun canSwitchAudioOnly(episode: Episode?, tracks: Tracks, playingAlternate: Boolean, audioOnly: Boolean): Boolean =
        (episode != null && alternate(episode, preferVideo = true, hasOfflineCopy = false) != null &&
            (playingAlternate || audioOnly)) || supportsAudioOnlySwitch(tracks)

    /** Check availability, not selection: the video track remains switchable when audio-only is on. */
    fun supportsAudioOnlySwitch(tracks: Tracks): Boolean {
        fun hasSupportedTrack(type: Int) = tracks.groups.any { group ->
            group.type == type && (0 until group.length).any { index -> group.isTrackSupported(index) }
        }
        return hasSupportedTrack(C.TRACK_TYPE_VIDEO) && hasSupportedTrack(C.TRACK_TYPE_AUDIO)
    }

    /** Mount the video surface before the decoder can report the first rendered frame's size. */
    @androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
    fun surfaceSize(tracks: Tracks, rendered: VideoSize): VideoSize {
        val group = tracks.groups.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
            ?: return VideoSize.UNKNOWN
        if (rendered.width > 0 && rendered.height > 0) return rendered
        val format = (0 until group.length).firstOrNull(group::isTrackSelected)?.let(group::getTrackFormat)
        if (format == null || format.width <= 0 || format.height <= 0) return VideoSize(16, 9)
        return if (format.rotationDegrees == 90 || format.rotationDegrees == 270) VideoSize(format.height, format.width)
        else VideoSize(format.width, format.height)
    }
}
