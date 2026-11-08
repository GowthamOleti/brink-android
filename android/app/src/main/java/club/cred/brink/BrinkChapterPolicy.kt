package club.cred.brink

/** Prepared once per chapter list/duration. Playback ticks only perform a boundary lookup. */
internal class BrinkChapterTimeline(chapters: List<Chapter>, durationMs: Long) {
    val durationMs: Long? = durationMs.takeIf { it > 0 }
    val chapters: List<Chapter> = chapters.filter { it.startMs >= 0 && (this.durationMs == null || it.startMs < this.durationMs) }
        .sortedBy { it.startMs }.distinctBy { it.startMs }

    fun at(positionMs: Long): BrinkChapterProgress {
        if (chapters.isEmpty()) return BrinkChapterProgress(-1, null, null, null, 0f, 0f, false)
        val position = positionMs.coerceAtLeast(0).let { if (durationMs != null) it.coerceAtMost(durationMs) else it }
        val found = chapters.binarySearch { it.startMs.compareTo(position) }
        val index = if (found >= 0) found else -found - 2
        val current = chapters.getOrNull(index)
        val previous = chapters.getOrNull(index - 1)
        val next = chapters.getOrNull(index + 1)
        val start = current?.startMs ?: 0L
        val end = next?.startMs ?: durationMs
        val span = end?.minus(start)?.takeIf { it > 0 }
        val elapsed = if (span != null) ((position - start).toDouble() / span).toFloat().coerceIn(0f, 1f) else 0f
        return BrinkChapterProgress(index, current, previous, next, elapsed,
            if (span != null) 1f - elapsed else 0f, span != null)
    }
}

internal data class BrinkChapterProgress(val index: Int, val current: Chapter?, val previous: Chapter?, val next: Chapter?,
    val elapsed: Float, val remaining: Float, val hasKnownDuration: Boolean)

/** Interior boundaries only; unknown durations cannot yield accurate seek-track positions. */
internal fun brinkChapterBreaks(chapters: List<Chapter>, durationMs: Long): List<Float> =
    if (durationMs <= 0) emptyList() else BrinkChapterTimeline(chapters, durationMs).chapters
        .filter { it.startMs > 0 }.map { (it.startMs.toDouble() / durationMs).toFloat() }
