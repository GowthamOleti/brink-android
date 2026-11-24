package club.cred.brink

import java.util.Locale
import java.util.UUID

/** A manual jump using only an explicit publisher chapter and its following content boundary. */
internal object BrinkPublisherAdPolicy {
    private val labels = setOf("ad", "ads", "advertisement", "advertisements", "ad break")
    fun marked(title: String) = title.trim().lowercase(Locale.ROOT).trimEnd('.', ':') in labels
    fun target(chapters: List<Chapter>, duration: Long, declaredDuration: Long, position: Long, expectedStart: Long): Long? {
        if (duration <= 0 || declaredDuration <= 0 || declaredDuration !in (duration - 1_000)..(duration + 1_000)) return null
        val progress = BrinkChapterTimeline(chapters, duration).at(position)
        val current = progress.current ?: return null
        val next = progress.next ?: return null
        if (current.startMs != expectedStart || !marked(current.title) || next.title.isBlank() || marked(next.title)) return null
        // Do not jump to the end of the episode or trust an implausibly long candidate.
        return next.startMs.takeIf { it > position && it - current.startMs in 1_000..300_000 }
    }
}

/** Rewind is a one-use capability bound to this exact transport, seek revision and item. */
internal class BrinkPublisherAdUndo {
    private data class Receipt(val key: String, val source: String, val seek: Long, val start: Long, val destination: Long, val expiry: Long)
    private var receipt: Receipt? = null
    fun offer(source: String, seek: Long, start: Long, destination: Long, now: Long): String {
        val key = UUID.randomUUID().toString()
        receipt = Receipt(key, source, seek, start, destination, now + 10_000)
        return key
    }
    fun consume(key: String, source: String, seek: Long, position: Long, now: Long): Long? {
        val entry = receipt ?: return null
        if (entry.key != key) return null
        receipt = null
        return entry.start.takeIf { entry.source == source && entry.seek == seek && now < entry.expiry &&
            position in (entry.destination - 300)..(entry.destination + 55_000) }
    }
}

internal object BrinkPublisherAdCommands {
    const val ACTION = "club.cred.brink.PUBLISHER_AD_SKIP"
    val command = androidx.media3.session.SessionCommand(ACTION, android.os.Bundle.EMPTY)
    fun args(id: String, start: Long?, undo: String?) = android.os.Bundle().apply {
        putString("episode", id)
        if (start != null) putLong("start", start)
        if (undo != null) putString("undo", undo)
    }
}
