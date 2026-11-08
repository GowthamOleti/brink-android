package club.cred.brink

import java.io.File
import java.io.IOException
import java.io.StringReader
import java.io.StringWriter
import java.io.Writer
import java.util.concurrent.CancellationException
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.xml.sax.InputSource

class BrinkOpmlExportTest {
    private fun subscription(title: String = "Podcast", url: String = "https://example.com/feed.xml", website: String = "") =
        BrinkOpmlExport.Subscription(title, url, website)
    private fun write(vararg subscriptions: BrinkOpmlExport.Subscription): Pair<Int, String> {
        val output = StringWriter()
        return BrinkOpmlExport.write(output, subscriptions.asSequence()) to output.toString()
    }
    private fun outlines(xml: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(InputSource(StringReader(xml))).getElementsByTagName("outline")

    @Test fun escapedUnicodeTitlesAndSignedFeedUrlsSurviveXmlRoundTrip() {
        val title = "News & <ideas> \"quotes\" 'thoughts' 😀 हिन्दी తెలుగు\tpart\nnext"
        val feed = "https://example.com/member/feed?token=one&user=two%2Bthree"
        val website = "https://example.com/podcast?lang=en&topic=ideas"
        val (count, xml) = write(subscription(title, feed, website))
        assertEquals(1, count)
        val row = outlines(xml).item(0).attributes
        assertEquals(title, row.getNamedItem("text").nodeValue)
        assertEquals(title, row.getNamedItem("title").nodeValue)
        assertEquals(feed, row.getNamedItem("xmlUrl").nodeValue)
        assertEquals(website, row.getNamedItem("htmlUrl").nodeValue)
        val file = File.createTempFile("brink-opml-roundtrip-", ".opml")
        try {
            file.writeText(xml, Charsets.UTF_8)
            assertEquals(listOf(feed), BrinkImportFiles.opml(file))
        } finally { file.delete() }
    }

    @Test fun duplicateFeedsAreWrittenOnceAndMissingFeedsDoNotBecomeFakeSubscriptions() {
        val (count, xml) = write(subscription("First"), subscription("Renamed"), subscription("Local files", ""),
            subscription("Other", "http://example.org/feed"))
        assertEquals(2, count)
        assertEquals(2, outlines(xml).length)
        assertEquals("First", outlines(xml).item(0).attributes.getNamedItem("title").nodeValue)
    }

    @Test fun emptyLibraryStillProducesValidPortableOpml() {
        val (count, xml) = write()
        assertEquals(0, count)
        assertEquals(0, outlines(xml).length)
        assertTrue(xml.contains("<opml version=\"2.0\">"))
    }

    @Test fun xmlIllegalTitleCharactersAreReplacedWithoutLosingSupplementaryCharacters() {
        val (_, xml) = write(subscription("Before\u0000\u0001\uD800After 😀"))
        assertEquals("Before\uFFFD\uFFFD\uFFFDAfter 😀", outlines(xml).item(0).attributes.getNamedItem("text").nodeValue)
    }

    @Test fun cancellationStopsLazyHeaderConsumptionAndDoesNotCloseCallerWriter() {
        var consumed = 0
        var checks = 0
        var closed = false
        val output = object : StringWriter() { override fun close() { closed = true; super.close() } }
        val subscriptions = sequence {
            repeat(10_000) { index -> consumed++; yield(subscription(url = "https://example.com/feed/$index")) }
        }
        assertThrows(CancellationException::class.java) {
            BrinkOpmlExport.write(output, subscriptions) { if (++checks == 25) throw CancellationException() }
        }
        assertTrue(consumed in 1..10)
        assertFalse(closed)
        assertFalse(output.toString().endsWith("</opml>\n"))
    }

    @Test fun oversizedFieldsAndNonWebFeedsFailExplicitly() {
        assertThrows(IllegalArgumentException::class.java) { write(subscription(url = "file:///private/audio.mp3")) }
        assertThrows(IllegalArgumentException::class.java) { write(subscription(url = "javascript:alert(1)")) }
        assertThrows(IllegalArgumentException::class.java) { write(subscription(url = "https://")) }
        assertThrows(IllegalArgumentException::class.java) { write(subscription(title = "x".repeat(20_001))) }
        assertThrows(IllegalArgumentException::class.java) { write(subscription(url = "https://example.com/?q=" + "x".repeat(20_001))) }
    }

    @Test fun excessiveSubscriptionCountIsBoundedWithoutCollectingTheWholeSource() {
        var consumed = 0
        val subscriptions = sequence {
            repeat(50_000) { index -> consumed++; yield(subscription(url = "https://example.com/$index")) }
        }
        assertThrows(IllegalArgumentException::class.java) { BrinkOpmlExport.write(StringWriter(), subscriptions) }
        assertEquals(10_001, consumed)
    }

    @Test fun writeFailureIsPropagatedWithoutContinuingToReadEveryHeader() {
        var consumed = 0
        val failing = object : Writer() {
            private var written = 0
            override fun write(chars: CharArray, offset: Int, count: Int) {
                written += count
                if (written > 250) throw IOException("Document provider stopped accepting bytes")
            }
            override fun flush() = Unit
            override fun close() = Unit
        }
        val subscriptions = sequence {
            repeat(1_000) { index -> consumed++; yield(subscription(url = "https://example.com/$index")) }
        }
        assertThrows(IOException::class.java) { BrinkOpmlExport.write(failing, subscriptions) }
        assertTrue(consumed < 5)
    }
}
