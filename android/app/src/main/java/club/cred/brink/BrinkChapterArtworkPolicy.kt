package club.cred.brink

import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/** Publisher chapter images are remote artwork, independently of the chapter's web link. */
internal object BrinkChapterArtworkPolicy {
    fun remoteUrl(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value.length > 20_000) return null
        val uri = runCatching { URI(value) }.getOrNull() ?: return null
        return value.takeIf { uri.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null }
            ?.let(BrinkArtworkLinks::secure)
    }
    fun resolveUrl(raw: String, baseUrl: String = ""): String? {
        remoteUrl(raw)?.let { return it }
        val value = raw.trim()
        if (value.isEmpty() || value.length > 20_000) return null
        val relative = runCatching { URI(value) }.getOrNull() ?: return null
        // Explicit non-web schemes must never become artwork requests.
        if (relative.isAbsolute) return null
        val base = remoteUrl(baseUrl) ?: return null
        return runCatching { URI(base).resolve(relative).toString() }.getOrNull()?.let(::remoteUrl)
    }
    fun needsRemoteArtwork(inline: List<Chapter>): Boolean = inline.isEmpty() || inline.any { remoteUrl(it.artworkUrl) == null }

    /** Remote images enrich matching markers only; never shift an inline chapter boundary. */
    fun enrich(inline: List<Chapter>, remote: List<Chapter>): List<Chapter> {
        if (inline.isEmpty()) return remote
        val byStart = remote.associateBy { it.startMs }
        return inline.map { chapter ->
            val candidate = byStart[chapter.startMs]
            if (remoteUrl(chapter.artworkUrl) != null || candidate == null) chapter
            else chapter.copy(artworkUrl = remoteUrl(candidate.artworkUrl).orEmpty())
        }
    }
    private data class Prepared(val source: List<Chapter>, val duration: Long, val timeline: BrinkChapterTimeline)
    private val prepared = AtomicReference<Prepared?>()
    fun activeArtwork(chapters: List<Chapter>, positionMs: Long, durationMs: Long): String? {
        val current = prepared.get()?.takeIf { it.source === chapters && it.duration == durationMs }
            ?: Prepared(chapters, durationMs, BrinkChapterTimeline(chapters, durationMs)).also(prepared::set)
        return artworkAt(current.timeline, current.timeline.at(positionMs).index)
    }

    fun artworkAt(timeline: BrinkChapterTimeline, index: Int): String? {
        val list = timeline.chapters
        // An ad chapter's own image (usually the sponsor's) recoloured the whole player for the ad, and again when
        // it was skipped. Ads keep the image of the content before them; a leading ad keeps the episode artwork.
        val shown = (index downTo 0).firstOrNull { !BrinkPublisherAdPolicy.marked(list[it].title) } ?: return null
        return list[shown].artworkUrl.let(::remoteUrl)
    }
}
