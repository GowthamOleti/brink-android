package club.cred.brink

import java.io.FilterInputStream
import java.io.InputStream
import java.io.IOException

/** Enforce the publisher transfer budget while SAX consumes it; no full-response byte array. */
internal class BrinkBoundedFeedInputStream(input: InputStream, private val limit: Long = 12L * 1024 * 1024) : FilterInputStream(input) {
    private var received = 0L
    private fun accepted(count: Int): Int {
        if (count > 0) received += count
        if (received > limit) throw IOException("Podcast response is too large")
        return count
    }
    override fun read(): Int = super.read().also { if (it >= 0) accepted(1) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        return accepted(`in`.read(buffer, offset, minOf(length.toLong(), limit - received + 1).coerceAtLeast(1).toInt()))
    }
}
