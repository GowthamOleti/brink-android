package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.io.Reader
import java.io.StringReader

class BrinkFeedStreamingTest {
    private fun show(episodes: List<Episode> = emptyList()) = Show("show", "Old", "", "", "", R.drawable.vergecast, episodes, "https://example.com/feed")
    private fun feed(body: String) = "<rss><channel><title>Show</title><item><guid>g</guid><title>Episode</title><enclosure url='https://example.com/a.mp3'/>$body</item></channel></rss>"
    @Test fun aLargeCdataBodyIsConsumedIncrementallyAndRetainedTextIsBounded() {
        val prefix = "<rss><channel><title>Show</title><item><title>Episode</title><enclosure url='https://example.com/a.mp3'/><description><![CDATA["
        val suffix = "]]></description></item></channel></rss>"
        val generated = RepeatingReader(prefix, 2_000_000, suffix)
        val episode = BrinkFeedParser.parse(generated, show()).episodes.single()
        assertEquals(500_000, episode.description.length)
        assertEquals(200_000, episode.notesHtml.length)
        assertTrue(generated.bodyRead == 2_000_000)
    }
    @Test fun declarationsSplitAcrossOneCharacterReadsAreRejectedBeforeResolution() {
        val xml = "<!DOCTYPE rss [<!ENTITY x SYSTEM 'https://example.invalid/private'>]><rss><channel><title>&x;</title></channel></rss>"
        val oneAtATime = object : StringReader(xml) {
            override fun read(buffer: CharArray, offset: Int, length: Int): Int = super.read(buffer, offset, minOf(length, 1))
        }
        assertTrue(runCatching { BrinkFeedParser.parse(oneAtATime, show()) }.exceptionOrNull() is IllegalArgumentException)
    }
    @Test fun atomNestedMarkupAndMetadataAfterEntriesRemainAvailable() {
        val xml = """<feed xmlns="http://www.w3.org/2005/Atom"><entry><id>g</id><title>Episode</title><link rel="enclosure" href="https://example.com/a.mp3"/><content type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml"><p>00:00 <b>Intro</b></p><p>01:00 Next</p></div></content></entry><title>Late title</title><logo>https://example.com/image.jpg</logo></feed>"""
        val episode = BrinkFeedParser.parse(StringReader(xml), show()).episodes.single()
        assertEquals("Late title", episode.showTitle); assertEquals("https://example.com/image.jpg", episode.artworkUrl)
        assertTrue(episode.notesHtml.contains("<p>00:00 <b>Intro</b></p>"))
        assertEquals(2, BrinkNotesChapterPolicy.parse(episode.notesHtml).size)
    }
    @Test fun indexedIdentityMatchingPreservesTheOriginalFirstMatchingRecordRule() {
        val byGuid = Episode("guid-wins", "show", "Old", "Show", "", "https://example.com/other.mp3", 0, "", 1, guid = "g")
        val byAudio = byGuid.copy(id = "audio-later", audio = "https://example.com/a.mp3", guid = "other")
        val parsed = BrinkFeedParser.parse(feed(""), show(listOf(byGuid, byAudio))).episodes.single()
        assertEquals("guid-wins", parsed.id)
        assertEquals("ba7816bf8f01cfea414140de5dae2223", BrinkFeedParser.stableId("abc"))
    }
    @Test fun overlongOpaqueEpisodeIdentityFailsInsteadOfChangingHistoryKeys() {
        assertTrue(runCatching { BrinkFeedParser.parse(feed("").replace("<guid>g</guid>", "<guid>" + "x".repeat(20_001) + "</guid>"), show()) }.isFailure)
    }
    @Test fun directEnclosureWinsOverEarlierMediaAndAtomAlternatives() {
        val xml = """<rss xmlns:media="http://search.yahoo.com/mrss/"><channel><title>Show</title><item><title>Episode</title><guid>g</guid><media:content url="https://example.com/alternate.mp3" type="audio/mpeg"/><link rel="enclosure" href="https://example.com/linked.mp3"/><enclosure url="https://example.com/canonical.mp3"/></item></channel></rss>"""
        assertEquals("https://example.com/canonical.mp3", BrinkFeedParser.parse(xml, show()).episodes.single().audio)
        val withoutDirect = xml.replace("<enclosure url=\"https://example.com/canonical.mp3\"/>", "")
        assertEquals("https://example.com/linked.mp3", BrinkFeedParser.parse(withoutDirect, show()).episodes.single().audio)
    }
    private class RepeatingReader(private val prefix: String, private val count: Int, private val suffix: String) : Reader() {
        private var position = 0
        var bodyRead = 0; private set
        override fun read(buffer: CharArray, offset: Int, length: Int): Int {
            if (position >= prefix.length + count + suffix.length) return -1
            val amount = minOf(length, prefix.length + count + suffix.length - position)
            repeat(amount) { index ->
                val current = position++
                buffer[offset + index] = when {
                    current < prefix.length -> prefix[current]
                    current < prefix.length + count -> { bodyRead++; 'x' }
                    else -> suffix[current - prefix.length - count]
                }
            }
            return amount
        }
        override fun close() = Unit
    }
}
