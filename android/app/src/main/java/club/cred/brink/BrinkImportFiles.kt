package club.cred.brink

import android.content.Context
import java.io.File
import java.io.InputStream
import java.io.Reader
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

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
    fun opml(file: File, checkActive: () -> Unit = {}, onSubscription: ((url: String, title: String) -> Unit)? = null): List<String> {
        val urls = linkedSetOf<String>()
        var root = false; var characters = 0L
        val factory = SAXParserFactory.newInstance().apply {
            isNamespaceAware = true
            runCatching { setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            // The lexical reader rejects declarations even on Android SAX implementations
            // without Xerces's nonstandard disallow-doctype feature.
        }
        file.bufferedReader().use { source ->
            factory.newSAXParser().parse(InputSource(XmlTagGuard(source, checkActive)), object : DefaultHandler() {
                override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
                    val tag = localName?.takeIf { it.isNotBlank() } ?: qName.orEmpty()
                    if (!root) { require(tag.equals("opml", true)) { "Choose a valid OPML subscriptions file" }; root = true }
                    if (!tag.equals("outline", true)) return
                    val url = attributes.getValue("xmlUrl") ?: return
                    if (!url.startsWith("https://") && !url.startsWith("http://")) return
                    require(url.length <= 20_000) { "An OPML feed URL is too long" }
                    val added = urls.add(url)
                    if (added) characters += url.length
                    require(urls.size <= 10_000 && characters <= BrinkBackupJson.MAX_ENTITY_CHARS) { "This OPML subscription list is too large to import safely" }
                    if (added && onSubscription != null) {
                        val title = sequenceOf(attributes.getValue("title"), attributes.getValue("text"))
                            .filterNotNull().firstOrNull { it.isNotBlank() }.orEmpty().trim().take(160)
                        onSubscription(url, title)
                    }
                }
            })
        }
        require(root) { "Choose a valid OPML subscriptions file" }
        return urls.toList()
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
