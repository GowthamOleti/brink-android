package club.cred.brink

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject
import java.io.*
import java.math.BigDecimal
import java.security.MessageDigest

/**
 * Streaming v1 JSON. A backup file has no size limit of its own: files are streamed to and from disk and parsed record
 * by record into SQLite, bounded only by free storage ([RESERVED_FREE_BYTES]). Single records are parsed in memory,
 * so their bounds scale with this phone's app heap. Limits reject, never prune.
 */
internal object BrinkBackupJson {
    /** Storage a backup always leaves free for the rest of the phone while it is staged, compressed or downloaded. */
    const val RESERVED_FREE_BYTES = 256L * 1024 * 1024
    /** How often a growing backup file re-checks free storage. */
    private const val SPACE_CHECK_BYTES = 4L * 1024 * 1024
    private val heap = Runtime.getRuntime().maxMemory().coerceAtLeast(64L shl 20)
    /**
     * Largest single record (one episode, or one metadata field such as listening progress). About 4 MiB on a 256 MiB
     * app heap: tens of thousands of resume points. Older builds accepted 2 MiB.
     */
    val MAX_ENTITY_CHARS: Int = (heap / 64).coerceIn(2L shl 20, 16L shl 20).toInt()
    val MAX_METADATA_CHARS: Int = MAX_ENTITY_CHARS * 2
    private val MAX_NODES: Int = (heap / 1024).coerceIn(100_000L, 1_000_000L).toInt()
    class Budget(var remaining: Int = MAX_ENTITY_CHARS, var nodes: Int = MAX_NODES) {
        fun take(count: Int) { remaining -= count; nodes--; brinkRequire(remaining >= 0 && nodes >= 0, R.string.brink_ui2_backup_record_too_large_kept) }
    }

    /**
     * The same accounting [readValue] applies, run before a backup is written, so a backup this phone writes is one it
     * can restore. Numbers count a little extra: their written form can differ slightly from [Any.toString].
     */
    fun measure(value: Any?, budget: Budget, depth: Int = 0) {
        if (depth > 32) throw TooLarge(R.string.brink_ui2_backup_data_nested)
        budget.take(1)
        when (value) {
            is JSONObject -> value.keys().forEach { key -> budget.take(key.length); measure(value.get(key), budget, depth + 1) }
            is JSONArray -> for (index in 0 until value.length()) measure(value.get(index), budget, depth + 1)
            is String -> budget.take(value.length)
            is Number -> budget.take(value.toString().length + 4)
        }
    }
    fun reader(input: InputStream): JsonReader = JsonReader(TokenGuardReader(InputStreamReader(input, Charsets.UTF_8))).apply { isLenient = false }
    fun readValue(reader: JsonReader, budget: Budget = Budget(), depth: Int = 0): Any {
        brinkRequire(depth <= 32, R.string.brink_ui2_backup_json_nested)
        budget.take(1)
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> JSONObject().apply {
                reader.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName(); budget.take(name.length)
                    brinkRequire(!has(name), R.string.brink_ui2_backup_duplicate_fields)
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
            else -> brinkFail(R.string.brink_ui2_backup_invalid_json)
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
        val text = CharLimitWriter(MAX_ENTITY_CHARS)
        JsonWriter(text).use { writeValue(it, value) }
        return text.toString()
    }
    internal fun tooLarge(maximum: Long) = BrinkNotice.text(R.string.brink_ui2_backup_transfer_limit, maximum / (1024 * 1024))

    /** A size limit, not a fault: retrying the same library soon cannot succeed, so automatic backup backs off. */
    open class TooLarge(override val notice: BrinkNotice, cause: Throwable? = null) :
        IllegalArgumentException(null as String?, cause), BrinkLocalizedFailure {
        constructor(maximum: Long) : this(tooLarge(maximum))
        constructor(@androidx.annotation.StringRes text: Int, cause: Throwable? = null) : this(BrinkNotice.text(text), cause)
    }
    class OutOfSpace : TooLarge(R.string.brink_ui2_backup_out_of_space)

    /** A writer-side size check: the library is fine, it is only too large to back up here. */
    fun requireFits(fits: Boolean, @androidx.annotation.StringRes text: Int) { if (!fits) throw TooLarge(text) }

    /** Fails before a write would leave less than [RESERVED_FREE_BYTES] free on [directory]'s volume. */
    fun requireSpace(directory: File, incoming: Long = 0) {
        if (directory.brinkFreeBytes() - incoming.coerceAtLeast(0) < RESERVED_FREE_BYTES) throw OutOfSpace()
    }

    /** Lets a file grow as large as the phone allows, re-checking free storage every [SPACE_CHECK_BYTES]. */
    class SpaceGuardOutputStream(out: OutputStream, private val directory: File) : FilterOutputStream(out) {
        private var sinceCheck = 0L
        init { requireSpace(directory) }
        override fun write(value: Int) { reserve(1); out.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) { reserve(length); out.write(bytes, offset, length) }
        private fun reserve(bytes: Int) {
            sinceCheck += bytes
            if (sinceCheck >= SPACE_CHECK_BYTES) { sinceCheck = 0; requireSpace(directory) }
        }
    }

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
    fun gzip(source: File, target: File, checkActive: () -> Unit = {}): Long {
        source.inputStream().use { input ->
            SpaceGuardOutputStream(target.outputStream(), checkNotNull(target.absoluteFile.parentFile)).use { raw ->
                java.util.zip.GZIPOutputStream(raw, 8192).use { copy(input, it, checkActive = checkActive) }
            }
        }
        return target.length()
    }

    fun copy(input: InputStream, output: OutputStream, maxBytes: Long = Long.MAX_VALUE, checkActive: () -> Unit = {}): Long {
        val buffer = ByteArray(8192); var bytes = 0L
        while (true) {
            checkActive()
            val count = input.read(buffer); if (count < 0) break
            bytes += count
            if (bytes > maxBytes) throw TooLarge(maxBytes)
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
    /** An exact or protocol bound, such as a Drive response or a file of known length. */
    class ByteLimitOutputStream(out: OutputStream, private val maximum: Long) : FilterOutputStream(out) {
        private var count = 0L
        override fun write(value: Int) { reserve(1); out.write(value) }
        override fun write(bytes: ByteArray, offset: Int, length: Int) { reserve(length); out.write(bytes, offset, length) }
        private fun reserve(bytes: Int) { count += bytes; if (count > maximum) throw TooLarge(maximum) }
    }
    /**
     * Collects one record's JSON in a plain StringBuilder. StringWriter's StringBuffer takes a lock per token, and
     * Writer's default String path copies each token into a char array first; a sync writes every episode this way.
     */
    private class CharLimitWriter(private val maximum: Int) : Writer() {
        private val text = StringBuilder()
        private fun take(count: Int) { brinkRequire(text.length + count <= maximum, R.string.brink_ui2_backup_record_too_large) }
        override fun write(buffer: CharArray, offset: Int, length: Int) { take(length); text.appendRange(buffer, offset, offset + length) }
        override fun write(value: String, offset: Int, length: Int) { take(length); text.append(value, offset, offset + length) }
        override fun write(value: Int) { take(1); text.append(value.toChar()) }
        override fun flush() = Unit
        override fun close() = Unit
        override fun toString(): String = text.toString()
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
                    brinkRequire(token <= 3_000_000, R.string.brink_ui2_backup_text_too_large)
                    if (escaped) escaped = false else if (char == '\\') escaped = true else if (char == '"') { quoted = false; token = 0 }
                } else if (char == '"') { quoted = true; token = 0 }
                else if (char.isWhitespace() || char in ",:{}[]") {
                    token = 0
                    if (char == '{' || char == '[') {
                        brinkRequire(++depth <= 64, R.string.brink_ui2_backup_json_nested)
                    } else if (char == '}' || char == ']') {
                        depth--
                    }
                }
                else { token++; brinkRequire(token <= 128, R.string.brink_ui2_backup_invalid_literal) }
            }
            return count
        }
        override fun close() = source.close()
    }
}
