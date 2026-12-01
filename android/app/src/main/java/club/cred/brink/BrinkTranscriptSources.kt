package club.cred.brink

import java.util.Locale

/**
 * Order of an episode's `podcast:transcript` links. Feeds often list one transcript in several formats, HTML first
 * (Buzzsprout: HTML, JSON, SRT, VTT). The loader keeps the first link that parses, so taking feed order showed
 * an untimed HTML page with speaker names and clock times inline instead of a transcript that follows playback.
 */
internal object BrinkTranscriptSources {
    private const val UNKNOWN = 3

    /** Podcasting 2.0 JSON (word clocks), WebVTT, SRT, then untimed HTML and plain text. */
    fun rank(url: String, type: String = ""): Int = when (type.substringBefore(';').trim().lowercase(Locale.ROOT)) {
        "application/json" -> 0
        "text/vtt" -> 1
        "application/x-subrip", "application/srt", "text/srt" -> 2
        "text/html" -> 3
        "text/plain" -> 4
        else -> when (url.substringBefore('#').substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "json" -> 0
            "vtt" -> 1
            "srt" -> 2
            "txt" -> 4
            else -> UNKNOWN
        }
    }

    /** Stable: links of the same rank keep feed order. [types] runs parallel to [urls] when the feed gave them. */
    fun ordered(urls: List<String>, types: List<String> = emptyList()): List<String> =
        urls.indices.sortedWith(compareBy({ rank(urls[it], types.getOrElse(it) { "" }) }, { it })).map(urls::get)

    /** A link whose URL alone says it carries timing; links without an extension are not assumed to. */
    fun timed(url: String): Boolean = rank(url) < UNKNOWN

    fun untimed(cues: List<TranscriptCue>): Boolean = cues.none { it.startMs >= 0 && it.endMs > it.startMs }
}
