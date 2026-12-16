package club.cred.brink

import android.content.Context
import java.io.File

/**
 * iPhone Smart Bookmarks (BrinkSmartBookmarkTitler): a bookmark made where a timed transcript is already on this
 * device is titled from what was being said. Entirely extractive and on-device; no model, no network. The title is a
 * trimmed clause of the transcript itself, so it can be wrong only in the way the transcript is wrong.
 */
internal object BrinkSmartBookmarkTitler {
    /** People tap Bookmark just after the line they want to keep. */
    const val LOOK_BEHIND_MS = 12_000L
    const val LOOK_AHEAD_MS = 30_000L
    const val MAX_PASSAGE_CHARACTERS = 420
    const val MAX_TITLE_WORDS = 9
    const val MAX_TITLE_CHARACTERS = 64
    const val MIN_TITLE_WORDS = 3

    private val leadingFillers = listOf(
        "you know", "i mean", "kind of", "sort of",
        "um", "uh", "erm", "er", "ah", "oh", "so", "and", "but", "like", "yeah",
        "okay", "ok", "well", "right", "now", "anyway", "basically", "actually", "literally",
    ).map { it.split(' ') }

    data class Passage(val text: String, val startMs: Long, val endMs: Long)

    /** The title for [positionMs] from a cached timed transcript, or null (the common case: no transcript yet). */
    fun fromCache(context: Context, bookmark: Bookmark): String? {
        val identity = BrinkFeedParser.stableId(bookmark.episodeId)
        val publisher = File(context.cacheDir, "transcript-v2-$identity.json")
        val cues = sequenceOf(publisher).filter(File::exists).firstNotNullOfOrNull { file ->
            runCatching { BrinkRepository.parseTranscript(BrinkTranscriptCache.read(file)) }.getOrNull()?.takeIf { it.isNotEmpty() }
        } ?: BrinkDeviceTranscriptStore.read(context, bookmark.episodeId).takeIf { it.isNotEmpty() } ?: return null
        return suggestion(cues, bookmark.positionMs)
    }

    fun suggestion(cues: List<TranscriptCue>, positionMs: Long): String? {
        if (positionMs < 0 || BrinkTranscriptSources.untimed(cues)) return null
        return passage(cues, positionMs)?.let { title(it.text) }
    }

    /** The cue heard at [positionMs] (or the last that started before it, within the look-behind), then the ones after. */
    fun passage(cues: List<TranscriptCue>, positionMs: Long): Passage? {
        if (cues.isEmpty()) return null
        var low = 0
        var high = cues.size
        while (low < high) {
            val mid = (low + high) / 2
            if (cues[mid].startMs <= positionMs) low = mid + 1 else high = mid
        }
        var index = maxOf(0, low - 1)
        if (cues[index].startMs > positionMs + LOOK_AHEAD_MS) return null
        val windowStart = positionMs - LOOK_BEHIND_MS
        if (maxOf(cues[index].endMs, cues[index].startMs) < windowStart && index + 1 < cues.size) {
            // The line heard last ended long ago (a silence or an ad gap); the next one is what follows the moment.
            index++
            if (cues[index].startMs > positionMs + LOOK_AHEAD_MS) return null
        }
        val pieces = ArrayList<String>()
        var characters = 0
        var start: Long? = null
        var end = 0L
        while (index < cues.size) {
            val cue = cues[index]
            if (cue.startMs < 0) { index++; continue }
            if (start != null && cue.startMs > positionMs + LOOK_AHEAD_MS) break
            val text = cleaned(cue.text)
            if (text.isNotEmpty()) {
                if (start == null) start = cue.startMs
                pieces += text
                characters += text.length + 1
                end = maxOf(end, cue.endMs, cue.startMs)
            }
            if (characters >= MAX_PASSAGE_CHARACTERS) break
            index++
        }
        val first = start ?: return null
        var text = pieces.joinToString(" ")
        if (text.length > MAX_PASSAGE_CHARACTERS) text = truncatedAtWord(text, MAX_PASSAGE_CHARACTERS)
        return Passage(text, first, maxOf(first, end))
    }

    /** The first clause that reads as a title: fillers off the front, at most nine words, first letter capitalised. */
    fun title(passage: String): String? {
        val text = cleaned(passage)
        if (text.isEmpty()) return null
        return text.split('.', '!', '?', ';', '…').map(String::trim).firstNotNullOfOrNull(::candidate)
    }

    private fun candidate(sentence: String): String? {
        val words = sentence.split(Regex("\\s+")).filter(String::isNotEmpty).toMutableList()
        var stripped = true
        while (stripped && words.isNotEmpty()) {
            stripped = false
            for (filler in leadingFillers) {
                if (words.size < filler.size) continue
                if (words.take(filler.size).map(::normalizedWord) == filler) {
                    repeat(filler.size) { words.removeAt(0) }
                    stripped = true
                    break
                }
            }
        }
        val meaningful = words.filter { normalizedWord(it).isNotEmpty() }
        if (meaningful.size < MIN_TITLE_WORDS) return null
        val chosen = ArrayList<String>()
        var length = 0
        for (word in meaningful) {
            val added = if (length == 0) word.length else word.length + 1
            if (chosen.size >= MAX_TITLE_WORDS || length + added > MAX_TITLE_CHARACTERS) break
            chosen += word
            length += added
        }
        if (chosen.size < MIN_TITLE_WORDS) return null
        val truncated = chosen.size < meaningful.size
        val keep = setOf('\'', '’', '"', ')')
        val title = chosen.joinToString(" ").trim { it.isWhitespace() || (!it.isLetterOrDigit() && it !in keep) }
        if (title.isEmpty()) return null
        val capitalised = title.substring(0, 1).uppercase() + title.substring(1)
        return if (truncated) capitalised + "…" else capitalised
    }

    private fun normalizedWord(word: String): String = word.lowercase().trim { !it.isLetterOrDigit() }

    /** Strips speaker labels, cue markers and bracketed sound descriptions a listener never heard as words. */
    fun cleaned(raw: String): String {
        var text = raw.replace(Regex("\\[[^\\]]*]|\\([^)]*\\)|<[^>]*>"), " ")
        text = text.replace(Regex("(^|\\s)>>+"), " ")
        text = text.replace(Regex("(^|[\\n.!?]\\s*)[A-Z][A-Za-z .'\\-]{0,24}\\d{0,2}:\\s"), "$1")
        text = text.replace(Regex("[♪♫♬]"), " ")
        return text.split(Regex("\\s+")).filter(String::isNotEmpty).joinToString(" ")
    }

    private fun truncatedAtWord(text: String, limit: Int): String {
        if (text.length <= limit) return text
        val prefix = text.substring(0, limit)
        val space = prefix.lastIndexOf(' ')
        return (if (space > 0) prefix.substring(0, space) else prefix) + "…"
    }
}
