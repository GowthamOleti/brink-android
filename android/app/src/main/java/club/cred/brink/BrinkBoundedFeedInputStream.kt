package club.cred.brink

import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException

/**
 * Enforce the publisher transfer budget while SAX consumes it; no full-response byte array. With [truncate] the stream
 * ends at the budget instead of failing, and [truncated] reports it, so a feed larger than the budget (The Daily is
 * 20 MB) keeps the entries read so far, newest first in most feeds, rather than never loading or refreshing.
 */
internal class BrinkBoundedFeedInputStream(input: InputStream, private val limit: Long = FEED_BYTES,
    private val truncate: Boolean = false) : FilterInputStream(input) {
    private var received = 0L
    var truncated = false
        private set
    private fun accepted(count: Int): Int {
        if (count > 0) received += count
        if (received > limit) {
            if (!truncate) throw IOException("Podcast response is too large")
            truncated = true
            return -1
        }
        return count
    }
    override fun read(): Int {
        if (truncated) return -1
        return super.read().let { if (it >= 0 && accepted(1) < 0) -1 else it }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (truncated) return -1
        if (truncate && received >= limit) {
            // Peek one byte so a response of exactly the budget still ends normally.
            val next = `in`.read()
            if (next < 0) return -1
            truncated = true
            return -1
        }
        val allowed = if (truncate) limit - received else limit - received + 1
        return accepted(`in`.read(buffer, offset, minOf(length.toLong(), allowed).coerceAtLeast(1).toInt()))
    }

    companion object {
        const val FEED_BYTES = 12L * 1024 * 1024
    }
}
