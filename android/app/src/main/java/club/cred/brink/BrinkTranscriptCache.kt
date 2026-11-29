package club.cred.brink

import android.util.AtomicFile
import android.util.JsonWriter
import java.io.File
import java.io.FilterOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.OutputStreamWriter

/** Atomic, bounded transcript cache. Serializes one cue at a time, never a whole JSON string. */
internal object BrinkTranscriptCache {
    const val MAX_BYTES = 4L * 1024 * 1024
    fun read(file: File): String {
        require(file.length() <= MAX_BYTES) { "Saved transcript is too large to load safely" }
        return file.inputStream().use { input -> BrinkBoundedFeedInputStream(input, MAX_BYTES).reader(Charsets.UTF_8).use { it.readText() } }
    }
    fun write(file: File, cues: List<TranscriptCue>, maxBytes: Long = MAX_BYTES) {
        val atomic = AtomicFile(file)
        val output = atomic.startWrite()
        try {
            // Buffered so each JSON token is not its own native UTF-8 encode call; flush() below drains it.
            val writer = JsonWriter(OutputStreamWriter(BudgetOutput(output, maxBytes), Charsets.UTF_8).buffered())
            writer.beginArray()
            cues.forEach { cue ->
                writer.beginObject().name("startMs").value(cue.startMs).name("endMs").value(cue.endMs).name("text").value(cue.text).endObject()
            }
            writer.endArray()
            writer.flush()
            // AtomicFile owns/flushes/closes this stream. Closing JsonWriter first would prevent fsync.
            atomic.finishWrite(output)
        } catch (failure: Exception) { atomic.failWrite(output); throw failure }
    }
    private class BudgetOutput(output: OutputStream, private val limit: Long) : FilterOutputStream(output) {
        private var written = 0L
        private fun accept(count: Int) {
            if (written + count > limit) throw IOException("Transcript cache is too large to save safely")
            written += count
        }
        override fun write(value: Int) { accept(1); out.write(value) }
        override fun write(buffer: ByteArray, offset: Int, length: Int) { accept(length); out.write(buffer, offset, length) }
    }
}
