package club.cred.brink

import java.security.MessageDigest

/**
 * Reusable per-thread SHA-256 digests and fast hex encoding.
 * Avoids repeated JCA provider lookups and per-byte String.format allocations in catalog, archive and feed hot paths.
 */
internal object BrinkDigests {
    private val sha256Local = ThreadLocal.withInitial { MessageDigest.getInstance("SHA-256") }
    private val HEX = charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9', 'a', 'b', 'c', 'd', 'e', 'f')

    fun sha256Bytes(value: String): ByteArray {
        val digest = requireNotNull(sha256Local.get())
        digest.reset()
        return digest.digest(value.toByteArray(Charsets.UTF_8))
    }

    fun sha256Hex(value: String, byteCount: Int = 32): String = hex(sha256Bytes(value), byteCount)

    fun hex(bytes: ByteArray, byteCount: Int = bytes.size): String {
        val count = minOf(byteCount, bytes.size)
        val chars = CharArray(count * 2)
        for (i in 0 until count) {
            val v = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX[v ushr 4]
            chars[i * 2 + 1] = HEX[v and 0x0F]
        }
        return String(chars)
    }
}
