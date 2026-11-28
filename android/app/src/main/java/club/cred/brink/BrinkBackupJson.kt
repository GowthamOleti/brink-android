package club.cred.brink

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.math.BigDecimal
import java.security.MessageDigest

/** Streaming v1 JSON with explicit heap-safe entity and lexical bounds. Limits reject, never prune. */
internal object BrinkBackupJson {
    /** Largest file Brink transfers to or from Google Drive. Drive copies are gzip-compressed. */
    const val MAX_BYTES = 20 * 1024 * 1024
    /**
     * Largest uncompressed backup Brink stages on the phone. Files are streamed and parsed record by record into SQLite,
     * so this bounds cache storage, not memory.
     */
    const val MAX_PREPARED_BYTES = 64 * 1024 * 1024
    const val MAX_ENTITY_CHARS = 2 * 1024 * 1024
    const val MAX_METADATA_CHARS = 4 * 1024 * 1024
    private const val MAX_NODES = 100_000
    class Budget(var remaining: Int = MAX_ENTITY_CHARS, var nodes: Int = MAX_NODES) {
        fun take(count: Int) { remaining -= count; nodes--; require(remaining >= 0 && nodes >= 0) { "A backup record is too large to restore safely. Your current library has not changed." } }
    }
    fun reader(input: InputStream): JsonReader = JsonReader(TokenGuardReader(InputStreamReader(input, Charsets.UTF_8))).apply { isLenient = false }
    fun readValue(reader: JsonReader, budget: Budget = Budget(), depth: Int = 0): Any {
        require(depth <= 32) { "Backup JSON is nested too deeply" }
        budget.take(1)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName(); budget.take(name.length)
                    require(!has(name)) { "Backup contains duplicate JSON fields" }
                    put(name, readValue(reader, budget, depth + 1))
                }
                reader.endObject()
            }
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray(); while (reader.hasNext()) put(readValue(reader, budget, depth + 1)); reader.endArray()
            }
            JsonToken.STRING -> reader.nextString().also { budget.take(it.length) }
            JsonToken.NUMBER -> reader.nextString().let { raw -> budget.take(raw.length); BigDecimal(raw) }
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("Invalid backup JSON")
        }
    }
    fun writeValue(writer: JsonWriter, value: Any?) {
        when (value) {
            null, JSONObject.NULL -> writer.nullValue()
            is JSONObject -> { writer.beginObject(); value.keys().forEach { key -> writer.name(key); writeValue(writer, value.get(key)) }; writer.endObject() }
            is JSONArray -> { writer.beginArray(); for (index in 0 until value.length()) writeValue(writer, value.get(index)); writer.endArray() }
            is Boolean -> writer.value(value)
            is Number -> writer.value(value)
            is String -> writer.value(value)
            else -> error("Unsupported backup value")
        }
    }
    fun record(value: Any): String {
        val text = StringWriter()
        JsonWriter(CharLimitWriter(text, MAX_ENTITY_CHARS)).use { writeValue(it, value) }
        return text.toString()
    }
    internal fun tooLarge(maximum: Long) =
        "Your library exceeds the ${maximum / (1024 * 1024)} MiB backup limit. Your saved library has not changed."

    private val GZIP_MAGIC = byteArrayOf(0x1f, 0x8b.toByte())

    /** Gzip-compressed Drive copies and plain JSON both restore; the first two bytes tell them apart. */
    fun decoded(input: InputStream): InputStream {
        val buffered = BufferedInputStream(input)
        buffered.mark(2)
        val head = ByteArray(2)
        var read = 0
        while (read < 2) { val count = buffered.read(head, read, 2 - read); if (count < 0) break; read += count }
        buffered.reset()
        return if (read == 2 && head.contentEquals(GZIP_MAGIC)) java.util.zip.GZIPInputStream(buffered, 8192) else buffered
    }

    /** Writes a gzip copy of [source] into [target]; returns its length. */
    fun gzip(source: File, target: File, maxBytes: Long = MAX_BYTES.toLong(), checkActive: () -> Unit = {}): Long {
        source.inputStream().use { input ->
            ByteLimitOutputStream(target.outputStream(), maxBytes).use { raw ->
                java.util.zip.GZIPOutputStream(raw, 8192).use { copy(input, it, MAX_PREPARED_BYTES.toLong(), checkActive) }
            }
        }
        return target.length()
    }

    fun copy(input: InputStream, output: OutputStream, maxBytes: Long = MAX_PREPARED_BYTES.toLong(), checkActive: () -> Unit = {}): Long {
        val buffer = ByteArray(8192); var bytes = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer); if (count < 0) break
            bytes += count
            require(bytes <= maxBytes) { tooLarge(maxBytes) }
            output.write(buffer, 0, count)
        }
        return bytes
    }
    fun md5(file: File): String = digest(file, "MD5")
    fun digest(file: File, algorithm: String, checkActive: () -> Unit = {}): String {
        val digest = MessageDigest.getInstance(algorithm)
        file.inputStream().use { input ->
            val buffer = ByteArray(8192)
            while (true) {
                checkActive()
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }
    class ByteLimitOutputStream(out: OutputStream, private val maximum: Long = MAX_PREPARED_BYTES.toLong()) : FilterOutputStream(out) {
        private var count = 0L
        override fun write(value: Int) { reserve(1); out.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) { reserve(length); out.write(bytes, offset, length) }
        private fun reserve(bytes: Int) { count += bytes; require(count <= maximum) { tooLarge(maximum) } }
    }
    private class CharLimitWriter(private val target: Writer, private val maximum: Int) : Writer() {
        private var count = 0
        override fun write(buffer: CharArray, offset: Int, length: Int) { count += length; require(count <= maximum) { "A backup record is too large to restore safely" }; target.write(buffer, offset, length) }
        override fun flush() = target.flush()
        override fun close() = target.close()
    }
    /** JsonReader.nextString otherwise accumulates an unbounded malformed token before validation. */
    private class TokenGuardReader(private val source: Reader) : Reader() {
        private var quoted = false; private var escaped = false; private var token = 0
        private var depth = 0
        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            val count = source.read(buffer, offset, length)
            if (count > 0) for (index in offset until offset + count) {
                val char = buffer[index]
                if (quoted) {
                    token++
                    require(token <= 3_000_000) { "A backup text field is too large to restore safely" }
                    if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') { quoted = false; token = 0 }
                } else if (char == '"') { quoted = true; token = 0 }
                else if (char.isWhitespace() || char in ",:{}[]") {
                    token = 0
                    if (char == '{' || char == '[') {
                        require(++depth <= 64) { "Backup JSON is nested too deeply" }
                    } else if (char == '}' || char == ']') {
                        depth--
                    }
                }
                else { token++; require(token <= 128) { "Invalid backup number or literal" } }
            }
            return count
        }
        override fun close() = source.close()
    }
}
