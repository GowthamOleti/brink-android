package club.cred.brink

import java.util.Locale
import java.util.UUID

/** A jump using only an explicit publisher chapter and its following content boundary. */
internal object BrinkPublisherAdPolicy {
    private val labels = setOf("ad", "ads", "advertisement", "advertisements", "ad break")
    fun marked(title: String) = title.trim().lowercase(Locale.ROOT).trimEnd('.', ':') in labels
    // Feed chapter times only fit the audio the feed describes; inserted ads of another length move every boundary.
    private fun durationMatches(duration: Long, declaredDuration: Long) =
        duration > 0 && declaredDuration > 0 && declaredDuration in (duration - 1_000)..(duration + 1_000)
    // Do not jump to the end of the episode or trust an implausibly long candidate.
    private fun destination(current: Chapter, next: Chapter?): Long? {
        if (next == null || !marked(current.title) || next.title.isBlank() || marked(next.title)) return null
        return next.startMs.takeIf { it - current.startMs in 1_000..300_000 }
    }
    fun target(chapters: List<Chapter>, duration: Long, declaredDuration: Long, position: Long, expectedStart: Long): Long? {
        if (!durationMatches(duration, declaredDuration)) return null
        val progress = BrinkChapterTimeline(chapters, duration).at(position)
        val current = progress.current ?: return null
        if (current.startMs != expectedStart) return null
        return destination(current, progress.next)?.takeIf { it > position }
    }
    /** Every ad [target] would let a listener jump past, for skipping them automatically. */
    fun spans(chapters: List<Chapter>, duration: Long, declaredDuration: Long): List<BrinkAdSpan> {
        if (!durationMatches(duration, declaredDuration)) return emptyList()
        return BrinkChapterTimeline(chapters, duration).chapters.zipWithNext()
            .mapNotNull { (ad, next) -> destination(ad, next)?.let { BrinkAdSpan(ad.startMs, it) } }
    }
}

/** A publisher-marked ad from [start] up to the content chapter at [end]. */
internal data class BrinkAdSpan(val start: Long, val end: Long)

/**
 * Automatic jumps for one playing item. Each ad is skipped once, so it plays after Undo or a seek back into it.
 * Chapters the listener cleared in the Chapters sheet are left to that skip.
 */
internal class BrinkPublisherAdAutoSkip(
    private val spans: List<BrinkAdSpan>,
    // Both detectors can recognize the same break with slightly different boundaries.
    private val skipped: MutableList<BrinkAdSpan> = mutableListOf(),
) {
    private fun alreadySkipped(span: BrinkAdSpan) = skipped.any { it.start < span.end && span.start < it.end }
    val isEmpty get() = spans.isEmpty()
    /** The ad to jump past at [position], once each, and not in its last second, where a jump saves nothing. */
    fun take(position: Long, cleared: Set<Long>): BrinkAdSpan? =
        spans.firstOrNull { position >= it.start && position < it.end - 1_000 && it.start !in cleared }
            ?.takeUnless(::alreadySkipped)?.also { skipped.add(it) }
    /** Media time until the next ad still to skip starts (0 inside one), or null when none is left ahead. */
    fun untilNext(position: Long, cleared: Set<Long>): Long? =
        spans.filter { !alreadySkipped(it) && it.start !in cleared && position < it.end - 1_000 }
            .minOfOrNull { (it.start - position).coerceAtLeast(0) }
}

/** Rewind is a one-use capability bound to this exact transport, seek revision and item. */
internal class BrinkPublisherAdUndo {
    private data class Receipt(val key: String, val source: String, val seek: Long, val start: Long, val destination: Long, val expiry: Long, val tolerance: Long)
    private var receipt: Receipt? = null
    fun offer(source: String, seek: Long, start: Long, destination: Long, now: Long, windowMs: Long = 10_000): String {
        val key = UUID.randomUUID().toString()
        // At up to 5x speed a longer accessible timeout also permits more audio to elapse.
        receipt = Receipt(key, source, seek, start, destination, now + windowMs, windowMs * 5 + 5_000)
        return key
    }
    fun consume(key: String, source: String, seek: Long, position: Long, now: Long): Long? {
        val entry = receipt ?: return null
        if (entry.key != key) return null
        receipt = null
        return entry.start.takeIf { entry.source == source && entry.seek == seek && now < entry.expiry &&
            position in (entry.destination - 300)..(entry.destination + entry.tolerance) }
    }
}

internal object BrinkPublisherAdCommands {
    const val ACTION = "club.cred.brink.PUBLISHER_AD_SKIP"
    val command = androidx.media3.session.SessionCommand(ACTION, android.os.Bundle.EMPTY)
    /** Service to the app's own controller: an ad was skipped automatically; args carry "episode" and "undo". */
    const val SKIPPED = "club.cred.brink.PUBLISHER_AD_SKIPPED"
    val skipped = androidx.media3.session.SessionCommand(SKIPPED, android.os.Bundle.EMPTY)
    fun args(id: String, start: Long?, undo: String?) = android.os.Bundle().apply {
        putString("episode", id)
        if (start != null) putLong("start", start)
        if (undo != null) putString("undo", undo)
    }
}
