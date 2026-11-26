package club.cred.brink

import java.text.BreakIterator
import java.util.Locale
import java.util.TreeSet

/** A phrase retains the publisher's cue timing; splitting prose never invents word timestamps. */
internal data class BrinkTranscriptPhrase(val cueIndex: Int, val startMs: Long?, val text: String)
internal data class BrinkTranscriptParagraph(val index: Int, val phrases: List<BrinkTranscriptPhrase>) {
    fun phraseRange(cueIndex: Int): IntRange? {
        var offset = 0
        var start = -1
        var end = -1
        phrases.forEachIndexed { index, phrase ->
            if (index > 0) offset++
            if (phrase.cueIndex == cueIndex) {
                if (start < 0) start = offset
                end = offset + phrase.text.length - 1
            }
            offset += phrase.text.length
        }
        return if (start >= 0 && end >= start) start..end else null
    }
}

internal class BrinkTranscriptDocument(
    val source: List<TranscriptCue>, val paragraphs: List<BrinkTranscriptParagraph>,
    private val starts: LongArray, private val ends: LongArray, private val activeCues: IntArray,
    private val cueParagraphs: IntArray,
) {
    val timed: Boolean get() = starts.isNotEmpty()
    fun nextCueChangeAfter(positionMs: Long): Long? {
        val next = upperBound(positionMs)
        val priorEnd = ends.getOrNull(next - 1)?.takeIf { it > positionMs }
        return priorEnd ?: starts.getOrNull(next)
    }

    /** End-exclusive timing; overlapping cues prefer the most recently started publisher cue. */
    fun activeCueAt(positionMs: Long): Int {
        if (positionMs < 0 || starts.isEmpty()) return -1
        val candidate = upperBound(positionMs) - 1
        return if (candidate >= 0 && positionMs < ends[candidate]) activeCues[candidate] else -1
    }

    private fun upperBound(positionMs: Long): Int {
        var low = 0; var high = starts.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (starts[middle] <= positionMs) low = middle + 1 else high = middle
        }
        return low
    }
    fun paragraphForCue(cue: Int): Int = cueParagraphs.getOrNull(cue) ?: -1
}

/** Off-main presentation work, once per cue list. Playback ticks only binary-search the index. */
internal object BrinkTranscriptPresentation {
    private val paragraphs = Regex("\\n\\s*\\n")
    private const val MAX_PARAGRAPH_CHARS = 600
    private val words = Regex("\\S+")
    private data class Edge(val time: Long, val cue: Int, val starts: Boolean)
    private data class Interval(val start: Long, var end: Long, val cue: Int)

    fun build(cues: List<TranscriptCue>, checkActive: () -> Unit = {}): BrinkTranscriptDocument {
        val blocks = ArrayList<BrinkTranscriptParagraph>()
        val phraseBuffer = ArrayList<BrinkTranscriptPhrase>()
        val paragraphForCue = IntArray(cues.size) { -1 }
        var characters = 0
        var previousEnd: Long? = null
        fun flush() {
            if (phraseBuffer.isEmpty()) return
            val index = blocks.size
            phraseBuffer.forEach { if (paragraphForCue[it.cueIndex] < 0) paragraphForCue[it.cueIndex] = index }
            blocks += BrinkTranscriptParagraph(index, phraseBuffer.toList())
            phraseBuffer.clear(); characters = 0
        }
        val edges = ArrayList<Edge>()
        cues.forEachIndexed { index, cue ->
            checkActive()
            if (cue.text.isBlank()) return@forEachIndexed
            val timed = cue.startMs >= 0 && cue.endMs > cue.startMs
            if (timed) {
                edges += Edge(cue.startMs, index, true)
                edges += Edge(cue.endMs, index, false)
                if (previousEnd?.let { cue.startMs - it >= 2500 } == true) flush()
            }
            val sections = paragraphs.split(cue.text.trim())
            sections.forEachIndexed { sectionIndex, section ->
                checkActive()
                if (sectionIndex > 0) flush()
                val fragments = proseChunks(section, checkActive)
                fragments.forEachIndexed { fragmentIndex, text ->
                    if (fragmentIndex > 0 || characters + text.length > MAX_PARAGRAPH_CHARS) flush()
                    if (text.isNotBlank()) {
                        phraseBuffer += BrinkTranscriptPhrase(index, cue.startMs.takeIf { timed }, text)
                        characters += text.length + 1
                        if (characters >= 340 && text.last() in ".!?。！？।॥") flush()
                    }
                }
                if (sectionIndex < sections.lastIndex) flush()
            }
            previousEnd = cue.endMs.takeIf { timed }
        }
        flush()
        val intervals = ArrayList<Interval>()
        val active = TreeSet<Int>(compareBy<Int> { cues[it].startMs }.thenBy { it })
        val ordered = edges.sortedWith(compareBy<Edge> { it.time }.thenBy { it.starts })
        var at = 0
        while (at < ordered.size) {
            checkActive()
            val time = ordered[at].time
            while (at < ordered.size && ordered[at].time == time) {
                val edge = ordered[at++]
                if (edge.starts) active.add(edge.cue) else active.remove(edge.cue)
            }
            val next = ordered.getOrNull(at)?.time ?: break
            if (next > time && active.isNotEmpty()) {
                val cue = active.last()
                val previous = intervals.lastOrNull()
                if (previous?.cue == cue && previous.end == time) previous.end = next
                else intervals += Interval(time, next, cue)
            }
        }
        return BrinkTranscriptDocument(cues, blocks, LongArray(intervals.size) { intervals[it].start },
            LongArray(intervals.size) { intervals[it].end }, IntArray(intervals.size) { intervals[it].cue }, paragraphForCue)
    }

    private fun proseChunks(raw: String, checkActive: () -> Unit): List<String> {
        val result = ArrayList<String>()
        val chunk = StringBuilder()
        for (match in words.findAll(raw)) {
            checkActive()
            val start = match.range.first
            val end = match.range.last + 1
            val length = end - start
            if (chunk.isNotEmpty() && chunk.length + length + 1 > MAX_PARAGRAPH_CHARS) {
                result += chunk.toString(); chunk.setLength(0)
            }
            if (length > MAX_PARAGRAPH_CHARS) {
                // A publisher can supply unspaced CJK prose as a single cue. Bound the lazy
                // paragraph even then, without fabricating timing or bisecting a surrogate.
                val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(raw) }
                var offset = start
                while (offset < end) {
                    checkActive()
                    val limit = minOf(end, offset + MAX_PARAGRAPH_CHARS)
                    val boundary = if (limit == end) end else boundaries.preceding(limit + 1)
                    var next = if (boundary > offset) boundary else limit
                    // A single pathological grapheme may exceed the limit. Still avoid splitting UTF-16.
                    if (next < end && Character.isLowSurrogate(raw[next])) next--
                    result += raw.substring(offset, next)
                    offset = next
                }
            } else {
                if (chunk.isNotEmpty()) chunk.append(' ')
                chunk.append(raw, start, end)
            }
        }
        if (chunk.isNotEmpty()) result += chunk.toString()
        return result
    }
}
