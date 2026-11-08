package club.cred.brink

import org.json.JSONArray
import org.json.JSONObject

/** Preserve publisher word clocks; never distribute a sentence duration into invented word clocks. */
internal object BrinkTranscriptWordTiming {
    private val inline = Regex("<((?:\\d+:)?\\d{1,2}:\\d{2}[.,]\\d{1,3})>")
    fun json(array: JSONArray): List<TranscriptCue> = buildList {
        for (i in 0 until array.length()) {
            val row = array.optJSONObject(i) ?: continue
            val words = row.optJSONArray("words")
            val timedWords = words?.let { items -> (0 until items.length()).mapNotNull { index ->
                items.optJSONObject(index)?.let(::cue)?.takeIf { it.endMs > it.startMs }
            } }
            if (!timedWords.isNullOrEmpty() && timedWords.size == words.length()) addAll(timedWords)
            else cue(row)?.let(::add)
        }
    }.sortedBy { it.startMs }

    private fun cue(row: JSONObject): TranscriptCue? {
        val text = BrinkFeedParser.clean(row.optString("punctuated_word").ifBlank {
            row.optString("text").ifBlank { row.optString("word").ifBlank { row.optString("body") } }
        })
        if (text.isBlank()) return null
        val start = if (row.has("startMs")) row.optLong("startMs") else
            (row.optDouble("startTime", row.optDouble("start", 0.0)) * 1000).toLong()
        val end = if (row.has("endMs")) row.optLong("endMs") else
            (row.optDouble("endTime", row.optDouble("end", start / 1000.0 + row.optDouble("duration", 0.0))) * 1000).toLong()
        return TranscriptCue(start.coerceAtLeast(0), end.coerceAtLeast(start.coerceAtLeast(0)), text)
    }

    fun vtt(start: Long, end: Long, body: String): List<TranscriptCue> {
        val marks = inline.findAll(body).toList()
        val times = marks.map { BrinkFeedParser.timeMs(it.groupValues[1]) }
        if (marks.isEmpty() || times.any { it < start || it >= end } || times.zipWithNext().any { it.first >= it.second })
            return plain(start, end, body)
        return buildList {
            val prefix = BrinkFeedParser.clean(body.substring(0, marks.first().range.first))
            if (prefix.isNotBlank() && times.first() > start) add(TranscriptCue(start, times.first(), prefix))
            else if (prefix.isNotBlank()) return plain(start, end, body)
            marks.forEachIndexed { index, mark ->
                val next = marks.getOrNull(index + 1)
                val text = BrinkFeedParser.clean(body.substring(mark.range.last + 1, next?.range?.first ?: body.length))
                if (text.isNotBlank()) add(TranscriptCue(times[index], times.getOrNull(index + 1) ?: end, text))
            }
        }
    }
    private fun plain(start: Long, end: Long, body: String): List<TranscriptCue> =
        BrinkFeedParser.clean(body).takeIf { it.isNotBlank() }?.let { listOf(TranscriptCue(start, end, it)) }.orEmpty()
}
