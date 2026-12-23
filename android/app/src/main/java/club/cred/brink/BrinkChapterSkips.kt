package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/**
 * Pocket Casts chapter selection: deselected chapters are skipped during playback. Stored per episode on
 * this device only, keyed by publisher chapter start time, bounded to the most recently edited episodes.
 * Call on the persistence worker.
 */
internal object BrinkChapterSkipStore {
    const val FAMILY = "brink-chapter-skips"
    const val MAX_EPISODES = 300
    const val MAX_CHAPTERS = 500
    internal fun keyFor(id: String) = key(id)
    private fun key(id: String) = "e/" + BrinkDigests.sha256Hex(id)

    fun read(context: Context, episodeId: String): Set<Long> {
        val raw = BrinkStorage.preferences(context, FAMILY).getString(key(episodeId), null) ?: return emptySet()
        return runCatching {
            val json = JSONObject(raw)
            require(json.getString("id") == episodeId)
            val starts = json.getJSONArray("starts")
            (0 until minOf(starts.length(), MAX_CHAPTERS)).map { starts.getLong(it) }.filter { it >= 0 }.toSet()
        }.getOrDefault(emptySet())
    }

    fun write(context: Context, episodeId: String, skipped: Set<Long>, nowMs: Long = System.currentTimeMillis(),
        canAuthor: () -> Boolean = { BrinkPlusAccess.unlocked.value }) {
        require(episodeId.isNotBlank() && episodeId.length <= 4096 && skipped.size <= MAX_CHAPTERS && skipped.all { it >= 0 })
        check(canAuthor() || read(context, episodeId).containsAll(skipped)) { "New chapter skips require Brink+" }
        val prefs = BrinkStorage.preferences(context, FAMILY)
        check(prefs.commitChanges {
            if (skipped.isEmpty()) remove(key(episodeId)) else {
                putString(key(episodeId), JSONObject().put("id", episodeId).put("at", nowMs).put("starts", JSONArray(skipped.sorted())).toString())
                val entries = prefs.all.filterKeys { it.startsWith("e/") && it != key(episodeId) }
                if (entries.size >= MAX_EPISODES) entries.entries
                    .sortedBy { (_, value) -> runCatching { JSONObject(value as String).getLong("at") }.getOrDefault(0L) }
                    .take(entries.size - MAX_EPISODES + 1).forEach { remove(it.key) }
            }
        }) { "Chapter choices could not be saved" }
    }
}

internal object BrinkChapterSkipPolicy {
    /** Where playback should jump when [positionMs] is inside a deselected chapter; null to keep playing. */
    fun target(timeline: BrinkChapterTimeline, skipped: Set<Long>, positionMs: Long): Long? {
        if (skipped.isEmpty()) return null
        val progress = timeline.at(positionMs)
        val current = progress.current ?: return null
        if (current.startMs !in skipped) return null
        for (index in progress.index + 1 until timeline.chapters.size) {
            val start = timeline.chapters[index].startMs
            if (start !in skipped) return start
        }
        return timeline.durationMs
    }
    /** Milliseconds until the next skipped chapter starts after [positionMs], or null if none remain. */
    fun untilNext(timeline: BrinkChapterTimeline, skipped: Set<Long>, positionMs: Long): Long? {
        if (skipped.isEmpty()) return null
        val pos = positionMs.coerceAtLeast(0L)
        for (chapter in timeline.chapters) {
            if (chapter.startMs in skipped && chapter.startMs > pos) return chapter.startMs - pos
        }
        return null
    }
    /** At least one chapter stays selected, so an episode can never skip itself entirely by accident. */
    fun toggle(chapters: List<Chapter>, skipped: Set<Long>, startMs: Long, include: Boolean): Set<Long>? {
        val starts = chapters.map { it.startMs }.toSet()
        if (startMs !in starts) return null
        val next = (if (include) skipped - startMs else skipped + startMs).filterTo(HashSet()) { it in starts }
        return if (next.size >= starts.size) null else next
    }
}
