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

/** Group timed cues into short reading lines without changing each word's seek time. */
internal class BrinkTranscriptLines(
    private val paragraphs: IntArray, private val firstWords: IntArray, private val endsMs: LongArray,
    private val holdsMs: LongArray, private val order: IntArray, private val orderedStarts: LongArray,
    val allTimedCuesGrouped: Boolean,
    private val wordOffsets: IntArray, private val wordLengths: IntArray, private val cueLines: IntArray,
) {
    val size: Int get() = paragraphs.size
    fun paragraph(line: Int): Int = paragraphs.getOrNull(line) ?: -1
    fun lineForCue(cue: Int): Int = cueLines.getOrNull(cue) ?: -1
    private fun lastWord(line: Int): Int = (firstWords.getOrNull(line + 1) ?: wordOffsets.size) - 1
    /** Character range of [line] in its paragraph's text. */
    fun range(line: Int): IntRange {
        val first = firstWords[line]; val last = lastWord(line)
        return wordOffsets[first] until wordOffsets[last] + wordLengths[last]
    }
    fun endMs(line: Int): Long = endsMs[line]

    /** The line being spoken. It stays lit through the pause after it, until the next line starts. */
    fun activeAt(positionMs: Long): Int {
        if (positionMs < 0 || order.isEmpty()) return -1
        val line = order.getOrNull(upperBound(positionMs) - 1) ?: return -1
        return if (positionMs < holdsMs[line]) line else -1
    }

    private fun upperBound(positionMs: Long): Int {
        var low = 0; var high = orderedStarts.size
        while (low < high) {
            val middle = (low + high) ushr 1
            if (orderedStarts[middle] <= positionMs) low = middle + 1 else high = middle
        }
        return low
    }

    fun nextChangeAfter(positionMs: Long): Long? {
        val next = upperBound(positionMs)
        val hold = order.getOrNull(next - 1)?.let { holdsMs[it] }?.takeIf { it > positionMs }
        val start = orderedStarts.getOrNull(next)
        return if (hold == null) start else if (start == null) hold else minOf(hold, start)
    }

    companion object {
        val NONE = BrinkTranscriptLines(IntArray(0), IntArray(0), LongArray(0), LongArray(0), IntArray(0), LongArray(0),
            false, IntArray(0), IntArray(0), IntArray(0))
    }
}

internal class BrinkTranscriptDocument(
    val source: List<TranscriptCue>, val paragraphs: List<BrinkTranscriptParagraph>,
    private val starts: LongArray, private val ends: LongArray, private val activeCues: IntArray,
    private val cueParagraphs: IntArray, val lines: BrinkTranscriptLines = BrinkTranscriptLines.NONE,
) {
    val timed: Boolean get() = starts.isNotEmpty()
    fun nextCueChangeAfter(positionMs: Long): Long? {
        val next = upperBound(positionMs)
        val priorEnd = ends.getOrNull(next - 1)?.takeIf { it > positionMs }
        return priorEnd ?: starts.getOrNull(next)
    }

    /** Fully grouped transcripts only wake the reader at line boundaries. */
    fun nextHighlightChangeAfter(positionMs: Long): Long? {
        val line = lines.nextChangeAfter(positionMs)
        if (lines.allTimedCuesGrouped) return line
        val cue = nextCueChangeAfter(positionMs)
        return if (cue == null) line else if (line == null) cue else minOf(cue, line)
    }

    /** The cue lit as a whole. Grouped cues use their full reading line. */
    fun highlightedCueAt(positionMs: Long): Int = activeCueAt(positionMs).takeIf { it < 0 || lines.lineForCue(it) < 0 } ?: -1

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
    // Line rules follow the iPhone reader: break at a sentence end once a line has some heft, at a real pause,
    // and at a hard cap, so short interjections don't become ragged one-word lines.
    private const val LINE_MIN_WORDS = 6
    private const val LINE_MIN_MS = 3_500L
    private const val LINE_SOFT_MAX_WORDS = 8
    private const val LINE_MAX_WORDS = 12
    private const val LINE_PAUSE_MS = 1_000L
    private const val LINE_HOLD_MS = 2_500L
    private const val CLOSERS = "\"'”’»›)]}"
    private data class Edge(val time: Long, val cue: Int, val starts: Boolean)
    private data class Interval(val start: Long, var end: Long, val cue: Int)

    fun build(cues: List<TranscriptCue>, checkActive: () -> Unit = {}): BrinkTranscriptDocument {
        val blocks = ArrayList<BrinkTranscriptParagraph>()
        val phraseBuffer = ArrayList<BrinkTranscriptPhrase>()
        val paragraphForCue = IntArray(cues.size) { -1 }
        val phrasesForCue = IntArray(cues.size)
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
        val cleanup = club.cred.brink.thirdparty.PocketCastsSpeakerCleanup()
        cues.forEachIndexed { index, cue ->
            checkActive()
            if (cue.text.isBlank()) return@forEachIndexed
            val timed = cue.startMs >= 0 && cue.endMs > cue.startMs
            if (timed) {
                edges += Edge(cue.startMs, index, true)
                edges += Edge(cue.endMs, index, false)
                if (previousEnd?.let { cue.startMs - it >= 2500 } == true) flush()
            }
            val sections = paragraphs.split(cleanup.line(cue.text))
            sections.forEachIndexed { sectionIndex, section ->
                checkActive()
                if (sectionIndex > 0) flush()
                val fragments = proseChunks(section, checkActive)
                fragments.forEachIndexed { fragmentIndex, text ->
                    if (fragmentIndex > 0 || characters + text.length > MAX_PARAGRAPH_CHARS) flush()
                    if (text.isNotBlank()) {
                        phraseBuffer += BrinkTranscriptPhrase(index, cue.startMs.takeIf { timed }, text)
                        phrasesForCue[index]++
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
                if (previous != null && previous.cue == cue && previous.end == time) previous.end = next
                else intervals += Interval(time, next, cue)
            }
        }
        return BrinkTranscriptDocument(cues, blocks, LongArray(intervals.size) { intervals[it].start },
            LongArray(intervals.size) { intervals[it].end }, IntArray(intervals.size) { intervals[it].cue }, paragraphForCue,
            lines(cues, blocks, phrasesForCue, checkActive))
    }

    /**
     * Groups word-timed cues (one publisher-timed token, kept whole in one phrase) into sentence lines. Only a
     * transcript that is mostly word-timed gets lines; a sentence-timed one keeps lighting each cue whole.
     */
    private fun lines(cues: List<TranscriptCue>, blocks: List<BrinkTranscriptParagraph>, phrasesForCue: IntArray,
        checkActive: () -> Unit): BrinkTranscriptLines {
        val word = BooleanArray(cues.size)
        var timedCount = 0; var wordCount = 0
        cues.forEachIndexed { index, cue ->
            if (cue.text.isBlank() || cue.startMs < 0 || cue.endMs <= cue.startMs) return@forEachIndexed
            timedCount++
            if (phrasesForCue[index] == 1 && cue.text.trim().none(Char::isWhitespace)) { word[index] = true; wordCount++ }
        }
        if (wordCount == 0 || wordCount * 2 <= timedCount) return BrinkTranscriptLines.NONE
        val wordStarts = LongArray(wordCount); val wordEnds = LongArray(wordCount)
        val wordOffsets = IntArray(wordCount); val wordLengths = IntArray(wordCount)
        val cueLines = IntArray(cues.size) { -1 }
        val firstWords = ArrayList<Int>(); val lineParagraphs = ArrayList<Int>()
        var w = 0
        for (paragraph in blocks) {
            checkActive()
            var offset = 0
            var open = false
            var previousText = ""
            paragraph.phrases.forEachIndexed { index, phrase ->
                if (index > 0) offset++
                if (word[phrase.cueIndex]) {
                    val cue = cues[phrase.cueIndex]
                    val breaks = !open || run {
                        val first = firstWords.last(); val previous = w - 1
                        val count = w - first
                        cue.startMs < wordStarts[previous] || cue.startMs - wordEnds[previous] >= LINE_PAUSE_MS ||
                            count >= LINE_MAX_WORDS || (count >= LINE_SOFT_MAX_WORDS && endsClause(previousText)) ||
                            (endsSentence(previousText) && (count >= LINE_MIN_WORDS || wordEnds[previous] - wordStarts[first] >= LINE_MIN_MS))
                    }
                    if (breaks) { firstWords += w; lineParagraphs += paragraph.index; open = true }
                    wordStarts[w] = cue.startMs; wordEnds[w] = cue.endMs
                    wordOffsets[w] = offset; wordLengths[w] = phrase.text.length
                    cueLines[phrase.cueIndex] = firstWords.lastIndex
                    previousText = phrase.text
                    w++
                } else open = false
                offset += phrase.text.length
            }
        }
        val count = firstWords.size
        val ends = LongArray(count) { line ->
            val last = (firstWords.getOrNull(line + 1) ?: w) - 1
            (firstWords[line]..last).maxOf { wordEnds[it] }
        }
        val order = (0 until count).sortedWith(compareBy<Int> { wordStarts[firstWords[it]] }.thenBy { it }).toIntArray()
        val orderedStarts = LongArray(count) { wordStarts[firstWords[order[it]]] }
        val holds = LongArray(count)
        order.forEachIndexed { position, line ->
            val next = orderedStarts.getOrNull(position + 1)
            val end = ends[line]
            holds[line] = when {
                next == null -> end + LINE_HOLD_MS
                next > end -> minOf(next, end + LINE_HOLD_MS)
                else -> end
            }
        }
        return BrinkTranscriptLines(lineParagraphs.toIntArray(), firstWords.toIntArray(), ends, holds, order, orderedStarts,
            wordCount == timedCount, wordOffsets, wordLengths, cueLines)
    }

    private fun lastMark(text: String): Char? = text.trimEnd { it in CLOSERS }.lastOrNull()
    private fun endsSentence(text: String): Boolean = lastMark(text)?.let { it in ".!?…。！？।॥؟" } == true
    private fun endsClause(text: String): Boolean = lastMark(text)?.let { it in ",;:，、；：–—" } == true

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
