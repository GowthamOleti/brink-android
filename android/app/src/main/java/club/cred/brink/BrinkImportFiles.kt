package club.cred.brink

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.Reader
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXParseException
import org.xml.sax.helpers.DefaultHandler

internal data class BrinkOpmlSkips(val duplicates: Int = 0, val invalid: Int = 0) {
    val total: Int get() = duplicates + invalid
}

internal data class BrinkOpmlRead(val urls: List<String>, val skipped: BrinkOpmlSkips)

/** Incoming bytes are spooled before inspection. Neither malformed JSON nor OPML becomes a whole string. */
internal object BrinkImportFiles {
    fun copy(context: Context, input: InputStream, checkActive: () -> Unit): File {
        val file = File.createTempFile("brink-library-import-", ".data", context.cacheDir)
        try { file.outputStream().use { BrinkBackupJson.copy(input, it, checkActive = checkActive) }; return file }
        catch (failure: Throwable) { file.delete(); throw failure }
    }
    fun isJson(file: File): Boolean = file.bufferedReader().use { input ->
        var char: Int
        do { char = input.read() } while (char >= 0 && (char.toChar().isWhitespace() || char == 0xFEFF))
        char == '{'.code
    }
    fun opml(file: File, checkActive: () -> Unit = {}, onSubscription: ((url: String, title: String) -> Unit)? = null): List<String> =
        readOpml(file, checkActive, onSubscription).urls

    fun readOpml(file: File, checkActive: () -> Unit = {}, onSubscription: ((url: String, title: String) -> Unit)? = null): BrinkOpmlRead =
        file.bufferedReader().use { readOpml(it, checkActive, onSubscription) }

    fun readOpml(source: Reader, checkActive: () -> Unit = {}, onSubscription: ((url: String, title: String) -> Unit)? = null): BrinkOpmlRead {
        val urls = linkedSetOf<String>()
        var duplicates = 0
        var invalid = 0
        var root = false
        var characters = 0L
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            // The lexical reader rejects declarations even on Android SAX implementations
            // without Xerces's nonstandard disallow-doctype feature.
        }
        val handler = object : DefaultHandler() {
            override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                val tag = localName?.takeIf { it.isNotBlank() } ?: qName.orEmpty()
                if (!root) { brinkRequire(tag.equals("opml", true), R.string.brink_ui2_opml_invalid_file); root = true }
                if (!tag.equals("outline", true)) return
                val raw = (0 until attributes.length).firstNotNullOfOrNull { index ->
                    attributes.getValue(index).takeIf {
                        (attributes.getLocalName(index).ifBlank { attributes.getQName(index) }).equals("xmlUrl", true)
                    }
                }
                val kind = attributes.getValue("type")
                if (raw == null && !kind.equals("rss", true) && !kind.equals("atom", true)) return
                characters += raw?.length ?: 0
                val url = raw?.takeIf { it.length <= 20_000 }?.let(BrinkFeedParser::opmlFeedUrl)
                val added = when {
                    url == null -> { invalid++; false }
                    urls.add(url) -> true
                    else -> { duplicates++; false }
                }
                brinkRequire(urls.size + duplicates + invalid <= 10_000 && characters <= BrinkBackupJson.MAX_ENTITY_CHARS,
                    R.string.brink_ui2_opml_import_too_large)
                if (added && url != null && onSubscription != null) {
                    val title = sequenceOf(attributes.getValue("title"), attributes.getValue("text"))
                        .filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(160)
                    onSubscription(url, title)
                }
            }
        }
        try {
            factory.newSAXParser().parse(InputSource(XmlTagGuard(source, checkActive)), handler)
        } catch (malformed: SAXParseException) {
            throw BrinkUserArgumentFailure(R.string.brink_ui2_opml_invalid_file).apply { initCause(malformed) }
        }
        brinkRequire(root, R.string.brink_ui2_opml_invalid_file)
        return BrinkOpmlRead(urls.toList(), BrinkOpmlSkips(duplicates, invalid))
    }
    private class XmlTagGuard(private val source: Reader, private val checkActive: () -> Unit) : Reader() {
        private var inTag = false; private var length = 0; private var quote: Char? = null
        private val prefix = StringBuilder(12)
        override fun read(buffer: CharArray, offset: Int, count: Int): Int {
            checkActive()
            val read = source.read(buffer, offset, count)
            if (read > 0) for (index in offset until offset + read) {
                val char = buffer[index]
                if (!inTag && char == '<') { inTag = true; length = 0; prefix.setLength(0) }
                if (!inTag) continue
                length++; require(length <= 65536) { "An OPML tag is too large to import safely" }
                if (prefix.length < 12) {
                    prefix.append(char)
                    require(!prefix.toString().equals("<!DOCTYPE", true) && !prefix.toString().equals("<!ENTITY", true)) { "Unsupported OPML document declarations" }
                }
                if (quote != null) { if (char == quote) quote = null }
                else if (char == '\'' || char == '"') quote = char
                else if (char == '>') inTag = false
            }
            return read
        }
        override fun close() = source.close()
    }
}
