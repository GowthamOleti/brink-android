package club.cred.brink

import kotlin.math.sqrt

/** Live expansion samples. No haptics from a fling, idle geometry or shrinking neighbour. */
internal class BrinkCarouselHaptics {
    private data class Card(var fraction: Float, var at: Long)
    private val cards = linkedMapOf<String, Card>()
    private var lastUpdate: Long? = null

    fun sample(id: String, fraction: Float, dragging: Boolean, nowMs: Long): Int? {
        if (!fraction.isFinite()) return null
        val value = fraction.coerceIn(0f, 1f)
        val previous = cards[id]
        if (previous == null) {
            if (cards.size >= 16) cards.remove(cards.keys.first())
            cards[id] = Card(value, nowMs)
            return null
        }
        val growth = value - previous.fraction
        val elapsed = nowMs - previous.at
        previous.fraction = value; previous.at = nowMs
        if (!dragging || growth <= .0001f || elapsed !in 1..100) return null
        if (lastUpdate?.let { nowMs - it < 32 } == true) return null
        lastUpdate = nowMs
        val velocity = (growth * 1000f / elapsed / 3f).coerceIn(0f, 1f)
        return (18 + 82 * (.25f + .75f * value) * sqrt(velocity)).toInt().coerceIn(1, 100)
    }
}
