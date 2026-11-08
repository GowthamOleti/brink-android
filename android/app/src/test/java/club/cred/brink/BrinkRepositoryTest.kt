package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkRepositoryTest {
    @Test fun subtitleCuesPreserveTimesAndStripMarkup() {
        val cues = BrinkRepository.parseTranscript("WEBVTT\n\n1\n00:00:01.200 --> 00:00:03.400\n<v Speaker>Hello <b>there</b>\n\n2\n00:00:05.000 --> 00:00:06.000\nSecond cue\n")
        assertEquals(2, cues.size)
        assertEquals(1200L, cues[0].startMs)
        assertEquals(3400L, cues[0].endMs)
        assertEquals("Hello there", cues[0].text)
        assertEquals("Second cue", cues[1].text)
    }
    @Test fun srtCommaTimecodesAreSupported() {
        val cue = BrinkRepository.parseTranscript("1\n00:01:02,050 --> 00:01:05,000\nA caption\n").single()
        assertEquals(62_050L, cue.startMs)
        assertEquals(65_000L, cue.endMs)
    }
    @Test fun catalogCodecRetainsRichMetadataAndNormalizesUnknownResources() {
        val episode = Episode("episode", "show", "Title", "Show", "Notes", "https://example.com/audio.mp3", 42, "Date", 123456,
            "https://example.com/episode.jpg", "https://example.com/feed", "guid", 1234,
            listOf("https://example.com/text.vtt"), listOf(Chapter(1000, "Intro", "https://example.com/chapter", "https://example.com/chapter.jpg")), "https://example.com/episode", "https://example.com/chapters.json")
        val show = Show("show", "Show", "Publisher", "Tech", "Description", 123456, listOf(episode), "https://example.com/feed", "https://example.com/show.jpg")
        val restored = BrinkRepository.readShow(BrinkRepository.writeShow(show))
        assertEquals(show.copy(artwork = R.drawable.brink_podcast_placeholder, episodes = listOf(episode.copy(artwork = R.drawable.brink_podcast_placeholder))), restored)
    }
    @Test fun podcastIndexChapterImagesKeepTheirOwnWebLinksAndLegacyChapterDataStillReads() {
        val chapters = BrinkRepository.parseChapters("""{"chapters":[{"startTime":0,"title":"Opening","url":"https://example.com/article","img":"https://example.com/opening.jpg"},{"startTime":60,"title":"Topic","imageurl":"https://example.com/topic.jpg"}]}""")
        assertEquals("https://example.com/article", chapters[0].url)
        assertEquals("https://example.com/opening.jpg", chapters[0].artworkUrl)
        assertEquals("https://example.com/topic.jpg", chapters[1].artworkUrl)
        assertEquals("", BrinkRepository.parseChapters("""{"chapters":[{"startTime":0,"title":"Legacy"}]}""").single().artworkUrl)
    }
    @Test fun emptyTranscriptDoesNotProduceAReaderRow() {
        assertTrue(BrinkRepository.parseTranscript("  ").isEmpty())
    }
    @Test fun chapterImageAliasesAndObjectUrlsResolveWithoutTreatingWebLinksAsArtwork() {
        val chapters = BrinkRepository.parseChapters("""{"chapters":[
            {"startTime":0,"img":{"url":"../one.jpg"}},
            {"startTime":1,"image":{"url":"/two.jpg"}},
            {"startTime":2,"imageUrl":"https://cdn.example.com/three.jpg"},
            {"startTime":3,"img":"file:///private.jpg","imageurl":{"url":"four.jpg"}},
            {"startTime":4,"url":"https://example.com/article","image":{"url":"javascript:bad"}}
        ]}""", "https://example.com/chapters/episode.json")
        assertEquals(listOf("https://example.com/one.jpg", "https://example.com/two.jpg", "https://cdn.example.com/three.jpg",
            "https://example.com/chapters/four.jpg", ""), chapters.map { it.artworkUrl })
        assertEquals("https://example.com/article", chapters.last().url)
    }
}
