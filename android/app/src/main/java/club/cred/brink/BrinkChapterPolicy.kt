package club.cred.brink

internal fun shouldLoadChapters(episode: Episode, state: BrinkState, requestedUrl: String?, reconnected: Boolean): Boolean =
    state.chaptersEpisodeId != episode.id || requestedUrl != episode.chaptersUrl ||
        (reconnected && state.chaptersError != null && !state.chaptersLoading)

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

/**
 * Previous/next arrow targets step over chapters the listener skipped (iPhone 12-12). Landing in a skipped chapter
 * bounced straight back, so Previous could never get past it.
 */
internal fun BrinkChapterTimeline.stepTargets(index: Int, skipped: Set<Long>): Pair<Chapter?, Chapter?> {
    if (chapters.isEmpty()) return null to null
    val previous = (index - 1 downTo 0).asSequence().map { chapters[it] }.firstOrNull { it.startMs !in skipped }
    val next = ((index + 1).coerceAtLeast(0) until chapters.size).asSequence().map { chapters[it] }.firstOrNull { it.startMs !in skipped }
    return previous to next
}

internal data class BrinkChapterProgress(val index: Int, val current: Chapter?, val previous: Chapter?, val next: Chapter?,
    val elapsed: Float, val remaining: Float, val hasKnownDuration: Boolean)

/** Interior boundaries only; unknown durations cannot yield accurate seek-track positions. */
internal fun brinkChapterBreaks(chapters: List<Chapter>, durationMs: Long): List<Float> =
    if (durationMs <= 0) emptyList() else BrinkChapterTimeline(chapters, durationMs).chapters
        .filter { it.startMs > 0 }.map { (it.startMs.toDouble() / durationMs).toFloat() }
