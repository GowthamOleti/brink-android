package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkFeedParserTest {
    @Test fun rssChapterLinkKeepsEscapedPathAndQueryThroughPlaybackRequest() {
        val xml = """<rss xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel><title>Show</title>
            <item><title>Episode</title><enclosure url="https://example.com/audio.mp3"/>
            <podcast:chapters url="/chapters/a%2Fb.json?key=x%26y%3Dz&amp;sig=a%2Bb%3D" type="application/json+chapters"/>
            </item></channel></rss>"""
        val episode = BrinkFeedParser.parse(xml, show()).episodes.single()
        val link = BrinkChapterArtworkPolicy.resolveUrl(episode.chaptersUrl, episode.feedUrl)!!
        assertEquals("https://example.com/chapters/a%2Fb.json?key=x%26y%3Dz&sig=a%2Bb%3D",
            BrinkRepository.publisherRequestUrl(link))
    }

    @Test fun chapterFilesAcceptClockTimesAndIgnoreInvalidRows() {
        val rows = """[{"startTime":"01:02:03.500"},{"start":"0:15"},{"startTime":"bad"},{"startTime":0}]"""
        assertEquals(listOf(0L, 15000L, 3723500L), BrinkRepository.parseChapters(rows).map { it.startMs })
        assertEquals(4L, BrinkRepository.parseChapters("\uFEFF" + """{"chapters":[{"startTime":4}]}""").single().startMs / 1000)
    }

    @Test fun relativeInlineChapterImageUsesTheFeedAsItsBase() {
        val xml = """<rss xmlns:psc="http://podlove.org/simple-chapters"><channel><title>Show</title><item><title>Episode</title><enclosure url="https://example.com/audio.mp3"/><psc:chapters><psc:chapter start="00:00:00" title="Opening" image="../images/opening.jpg"/></psc:chapters></item></channel></rss>"""
        val original = Show("show", "Show", "", "", "", R.drawable.vergecast, emptyList(), "https://example.com/feeds/show.xml")
        assertEquals("https://example.com/images/opening.jpg", BrinkFeedParser.parse(xml, original).episodes.single().chapters.single().artworkUrl)
    }
    private fun show(episodes: List<Episode> = emptyList()) = Show("fixture", "Old title", "", "", "", 0, episodes, "https://example.com/feed")

    @Test fun timedTranscriptFormatsComeBeforeTheHtmlPageTheFeedListsFirst() {
        // Buzzsprout's order: HTML, JSON, SRT, VTT. Brink keeps the first link that parses.
        val links = """<podcast:transcript url="https://b.example/t" type="text/html"/><podcast:transcript url="https://b.example/t.json" type="application/json"/><podcast:transcript url="https://b.example/t.srt" type="application/x-subrip"/><podcast:transcript url="https://b.example/captions" type="text/vtt"/>"""
        val xml = """<rss xmlns:podcast="https://podcastindex.org/namespace/1.0"><channel><title>Show</title><item><title>Episode</title><enclosure url="https://example.com/audio.mp3"/>$links</item></channel></rss>"""
        assertEquals(listOf("https://b.example/t.json", "https://b.example/captions", "https://b.example/t.srt", "https://b.example/t"),
            BrinkFeedParser.parse(xml, show()).episodes.single().transcriptUrls)
        // Catalogs saved in feed order carry no types; extensions rank them, and links without one keep their place.
        assertEquals(listOf("https://b.example/t.json", "https://b.example/t.vtt?v=2", "https://b.example/t.srt", "https://b.example/t", "https://b.example/page.html"),
            BrinkTranscriptSources.ordered(listOf("https://b.example/t", "https://b.example/page.html", "https://b.example/t.srt", "https://b.example/t.vtt?v=2", "https://b.example/t.json")))
        assertTrue(BrinkTranscriptSources.untimed(listOf(TranscriptCue(0, 0, "Kevin 0:00 Hey Jordan."))))
        assertFalse(BrinkTranscriptSources.untimed(listOf(TranscriptCue(0, 0, "Title"), TranscriptCue(80, 800, "Hey Jordan."))))
    }
    private val rss = """<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd" xmlns:podcast="https://podcastindex.org/namespace/1.0" xmlns:psc="http://podlove.org/simple-chapters"><channel><title>Live &amp; well</title><itunes:author>Publisher</itunes:author><itunes:image href="https://example.com/art.jpg"/><item><title><![CDATA[<b>Episode</b>]]></title><guid>stable-guid</guid><pubDate>Wed, 21 Oct 2026 10:00:00 +0000</pubDate><enclosure url="https://example.com/audio.mp3"/><itunes:duration>1:02:03</itunes:duration><podcast:transcript url="https://example.com/transcript.vtt" type="text/vtt"/><psc:chapters><psc:chapter start="00:01:20" title="Intro"/></psc:chapters></item></channel></rss>"""
    @Test fun rssPreservesPublisherMetadataAndStableIdentity() {
        val result = BrinkFeedParser.parse(rss, show())
        assertEquals("Live & well", result.title)
        assertEquals("Publisher", result.publisher)
        val episode = result.episodes.single()
        assertEquals("Episode", episode.title)
        assertEquals(3723L, episode.durationSeconds)
        assertEquals(80_000L, episode.chapters.single().startMs)
        assertEquals(listOf("https://example.com/transcript.vtt"), episode.transcriptUrls)
        assertTrue(episode.publishedAt > 0)
        assertEquals(episode.id, BrinkFeedParser.parse(rss.replace("<title>Live", "<title>Renamed Live"), show()).episodes.single().id)
    }
    @Test fun showNotesRetainRichMarkupWhileFeedSummariesStayPlain() {
        val rich = rss.replace("<guid>stable-guid</guid>", "<guid>stable-guid</guid><description><![CDATA[<h2>Notes</h2><p>12:34 <b>Chapter</b></p><ul><li>First</li></ul>]]></description>")
        val episode = BrinkFeedParser.parse(rich, show()).episodes.single()
        assertTrue(episode.notesHtml.contains("<b>Chapter</b>"))
        assertTrue(episode.notesHtml.contains("<li>First</li>"))
        assertFalse(episode.description.contains("<b>"))
        assertTrue(episode.description.contains("12:34"))
    }
    @Test fun plainSummariesPreserveUnclosedMarkupAndEmptyAngleBrackets() {
        val unclosed = "<".repeat(100_000)
        assertEquals("Title <> notes $unclosed", BrinkFeedParser.clean("<b>Title</b> <> <i>notes</i> $unclosed"))
    }
    @Test fun plainSummariesDecodeHtmlEntitiesOnce() {
        assertEquals("Now .\") SOURCES: It’s “quoted” — fine… é",
            BrinkFeedParser.clean("Now .\")&nbsp;&nbsp; SOURCES: It&#8217;s &ldquo;quoted&rdquo; &mdash; fine&hellip; &#xE9;"))
        assertEquals("A B", BrinkFeedParser.clean("A&#160;B"))
        // Escaped markup stays text, and unknown or malformed entities are left as written.
        assertEquals("&lt;b&gt; & &bogus; &#xD800; &", BrinkFeedParser.clean("&amp;lt;b&amp;gt; &amp; &bogus; &#xD800; &"))
    }
    @Test fun refreshKeepsExistingLibraryIdWhenAudioMatches() {
        val original = BrinkFeedParser.parse(rss, show()).episodes.single().copy(id = "starter-episode")
        assertEquals("starter-episode", BrinkFeedParser.parse(rss, show(listOf(original))).episodes.single().id)
    }
    @Test fun onlyShowCategoriesSupplyGenresAndMissingFeedGenresKeepDirectoryGenres() {
        val categorized = rss.replace("<item>", """
            <itunes:category text="Society &amp; Culture"><itunes:category text="Documentary"/></itunes:category>
            <category>documentary</category><category>History</category><category>Podcasts</category>
            <item><itunes:category text="Episode-only"/>
        """.trimIndent())
        val original = show().copy(genres = listOf("Technology"))
        assertEquals(listOf("Society & Culture", "Documentary", "History"), BrinkFeedParser.parse(categorized, original).genres)
        assertEquals(listOf("Technology"), BrinkFeedParser.parse(rss, original).genres)
    }
    @Test fun atomEnclosureAndNestedOpmlAreRecognized() {
        val atom = """<feed xmlns="http://www.w3.org/2005/Atom"><title>Atom</title><entry><id>episode-1</id><title>Episode</title><published>2026-10-01T10:00:00Z</published><link rel="enclosure" href="https://example.com/one.mp3"/><summary>Hello</summary></entry></feed>"""
        assertEquals("https://example.com/one.mp3", BrinkFeedParser.parse(atom, show()).episodes.single().audio)
        assertEquals(listOf("https://example.com/feed"), BrinkFeedParser.parseOpml("""<opml><body><outline text="Folder"><outline xmlUrl="https://example.com/feed"/><outline xmlUrl="https://example.com/feed"/><outline xmlUrl="file:///private"/></outline></body></opml>"""))
    }
    @Test(expected = IllegalArgumentException::class) fun rejectsExternalEntityDocuments() {
        BrinkFeedParser.parse("""<!DOCTYPE rss [<!ENTITY x SYSTEM "file:///etc/passwd">]><rss><channel><title>&x;</title></channel></rss>""", show())
    }
    @Test fun websitesAndNonFeedXmlAreRejected() {
        for (xml in listOf("<html><title>A website</title></html>", "<opml><body/></opml>", "<rss><title>No channel</title></rss>", "<RDF><channel/></RDF>")) {
            assertTrue(xml, runCatching { BrinkFeedParser.parse(xml, show()) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
    @Test fun nonOpmlDocumentsCannotImportSubscriptions() {
        for (xml in listOf("<html><outline xmlUrl=\"https://example.com/feed\"/></html>", "<rss><channel/></rss>")) {
            assertTrue(xml, runCatching { BrinkFeedParser.parseOpml(xml) }.exceptionOrNull() is IllegalArgumentException)
        }
    }
    @Test fun emptyChannelIsEmptyRatherThanInventedEpisodes() {
        assertTrue(BrinkFeedParser.parse("<rss><channel><title>Empty</title></channel></rss>", show()).episodes.isEmpty())
    }
    @Test fun podloveInlineChapterImageIsSeparateFromItsWebPage() {
        val xml = rss.replace("title=\"Intro\"", "title=\"Intro\" href=\"https://example.com/article\" image=\"https://example.com/chapter.jpg\"")
        val show = Show("show", "Show", "", "", "", R.drawable.vergecast, emptyList(), "https://example.com/feed")
        val chapter = BrinkFeedParser.parse(xml, show).episodes.single().chapters.single()
        assertEquals("https://example.com/article", chapter.url)
        assertEquals("https://example.com/chapter.jpg", chapter.artworkUrl)
    }

    @Test fun relativePublisherArtworkResolvesAgainstItsOwnFeed() {
        val xml = """<rss xmlns:itunes="http://www.itunes.com/dtds/podcast-1.0.dtd"><channel><title>News</title><itunes:image href="../show.jpg"/><item><title>One</title><guid>one</guid><enclosure url="https://example.com/one.mp3"/><itunes:image href="art/episode.jpg"/></item><item><title>Two</title><guid>two</guid><enclosure url="https://example.com/two.mp3"/></item></channel></rss>"""
        val original = Show("news", "News", "", "", "", R.drawable.vergecast, emptyList(), "https://example.com/feeds/news.xml")
        val parsed = BrinkFeedParser.parse(xml, original)
        assertEquals("https://example.com/show.jpg", parsed.artworkUrl)
        assertEquals("https://example.com/feeds/art/episode.jpg", parsed.episodes.first { it.guid == "one" }.artworkUrl)
        assertEquals(parsed.artworkUrl, parsed.episodes.first { it.guid == "two" }.artworkUrl)
        assertEquals(R.drawable.brink_podcast_placeholder, parsed.artwork)
    }

}
