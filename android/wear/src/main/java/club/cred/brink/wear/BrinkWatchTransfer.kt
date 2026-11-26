package club.cred.brink.wear

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream

/** One HTTP response, abstracted so resume/limit behaviour is testable without a network. */
class BrinkWatchResponse(
    val code: Int,
    /** Length of this response body, or -1 when the server does not say. */
    val contentLength: Long,
    /** First byte of a 206 body parsed from Content-Range, or -1. */
    val rangeStart: Long,
    val body: InputStream,
    val contentType: String? = null,
    private val onClose: () -> Unit = {},
) : Closeable {
    override fun close() { try { body.close() } finally { onClose() } }

    companion object {
        /** Parses `bytes 100-199/1000` (total may also be a star) into its first byte. */
        fun rangeStart(header: String?): Long {
            val match = header?.trim()?.let { Regex("""bytes (\d+)-(\d+)/(\d+|\*)""").matchEntire(it) } ?: return -1
            return match.groupValues[1].toLongOrNull() ?: -1
        }
    }
}

sealed interface BrinkWatchTransferOutcome {
    data class Complete(val bytes: Long) : BrinkWatchTransferOutcome
    data object TooLarge : BrinkWatchTransferOutcome
    data object NoSpace : BrinkWatchTransferOutcome
    data object Stopped : BrinkWatchTransferOutcome
    data object StreamOnly : BrinkWatchTransferOutcome
    /** Retryable: HTTP status, mismatched range or a body shorter than announced. */
    data class Failed(val reason: String) : BrinkWatchTransferOutcome
}

/**
 * Streams one episode into [part], resuming from its current length when the server honours Range.
 * [hasSpace] receives the total bytes this transfer will add; it is rechecked as unknown-length bodies grow.
 */
class BrinkWatchTransfer(
    private val maxBytes: Long = BrinkWatchStoragePolicy.MAX_EPISODE_BYTES,
    private val stopped: () -> Boolean,
    private val hasSpace: (Long) -> Boolean,
    private val progress: (downloaded: Long, total: Long) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    fun run(part: File, open: (fromByte: Long) -> BrinkWatchResponse): BrinkWatchTransferOutcome {
        val existing = if (part.isFile) part.length() else 0L
        if (existing > maxBytes) { part.delete(); return BrinkWatchTransferOutcome.TooLarge }
        return open(existing).use { response -> receive(part, existing, response) }
    }

    private fun receive(part: File, existing: Long, response: BrinkWatchResponse): BrinkWatchTransferOutcome {
        val append = when (response.code) {
            200 -> false
            206 -> if (existing > 0 && response.rangeStart == existing) true else {
                part.delete(); return BrinkWatchTransferOutcome.Failed("Unexpected partial response")
            }
            416 -> { part.delete(); return BrinkWatchTransferOutcome.Failed("Saved part no longer matches") }
            else -> return BrinkWatchTransferOutcome.Failed("Server returned ${response.code}")
        }
        val start = if (append) existing else 0L
        val total = if (response.contentLength >= 0) start + response.contentLength else -1L
        if (total > maxBytes) { part.delete(); return BrinkWatchTransferOutcome.TooLarge }
        if (!hasSpace(if (total >= 0) total - start else SPACE_CHECK_BYTES)) return BrinkWatchTransferOutcome.NoSpace
        val body = BufferedInputStream(response.body)
        if (response.contentType.orEmpty().substringBefore(';').trim().lowercase(java.util.Locale.ROOT) in PLAYLIST_TYPES ||
            (if (append) part.inputStream().buffered().use(::hasPlaylistHeader) else hasPlaylistHeader(body))) {
            part.delete()
            return BrinkWatchTransferOutcome.StreamOnly
        }
        var written = 0L
        var reported = 0L
        var reportedAt = 0L
        var spaceChecked = 0L
        FileOutputStream(part, append).use { out ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                if (stopped()) return BrinkWatchTransferOutcome.Stopped
                val read = body.read(buffer)
                if (read < 0) break
                written += read
                if (start + written > maxBytes) { out.close(); part.delete(); return BrinkWatchTransferOutcome.TooLarge }
                if (total < 0 && written - spaceChecked >= SPACE_CHECK_BYTES) {
                    // Unknown length: make sure the next stretch still fits before writing more.
                    if (!hasSpace(written + SPACE_CHECK_BYTES)) return BrinkWatchTransferOutcome.NoSpace
                    spaceChecked = written
                }
                out.write(buffer, 0, read)
                val now = clock()
                if (written - reported >= PROGRESS_BYTES && now - reportedAt >= PROGRESS_MS) {
                    reported = written; reportedAt = now
                    progress(start + written, total)
                }
            }
            out.fd.sync()
        }
        val size = start + written
        if (total >= 0 && size != total) return BrinkWatchTransferOutcome.Failed("Download ended early")
        progress(size, if (total >= 0) total else size)
        return BrinkWatchTransferOutcome.Complete(size)
    }

    private fun hasPlaylistHeader(input: BufferedInputStream): Boolean {
        val prefix = ByteArray(PLAYLIST_HEADER.size)
        input.mark(prefix.size)
        return try {
            DataInputStream(input).readFully(prefix)
            prefix.contentEquals(PLAYLIST_HEADER)
        } catch (_: EOFException) { false }
        finally { input.reset() }
    }

    private companion object {
        val PLAYLIST_HEADER = "#EXTM3U".toByteArray(Charsets.US_ASCII)
        val PLAYLIST_TYPES = setOf("application/vnd.apple.mpegurl", "application/x-mpegurl", "application/mpegurl",
            "audio/mpegurl", "audio/x-mpegurl", "vnd.apple.mpegurl")
        const val BUFFER = 32 * 1024
        const val PROGRESS_BYTES = 512L * 1024
        const val PROGRESS_MS = 1_000L
        const val SPACE_CHECK_BYTES = 8L * 1024 * 1024
    }
}
