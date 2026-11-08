package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkNotesChapterPolicyTest {
    @Test fun htmlParagraphsBreaksAndLinkedTimestampsPreserveChapterBoundaries() {
        val html = "<p><a href='#t=0'>00:00</a> Opening &amp; introductions</p><p>01:20 – First topic<br/>1:02:03 Final thoughts</p>"
        val chapters = BrinkNotesChapterPolicy.parse(html, 4_000_000)
        assertEquals(listOf(0L, 80_000L, 3_723_000L), chapters.map { it.startMs })
        assertEquals(listOf("Opening & introductions", "First topic", "Final thoughts"), chapters.map { it.title })
    }
    @Test fun invalidTimesDuplicateStartsAndMarkersBeyondEpisodeAreExcluded() {
        val text = "01:30 Second\n00:00 First\n00:00 Duplicate\n5:99 Bad seconds\n1:60:20 Bad minutes\n03:00 End marker\n4:00 Beyond end\n12:3 Incomplete"
        val chapters = BrinkNotesChapterPolicy.parse(text, 180_000)
        assertEquals(listOf("First", "Second"), chapters.map { it.title })
    }
    @Test fun publisherChaptersTakePrecedenceAndPlainNotesAreUsedOnlyWhenHtmlIsAbsent() {
        val publisher = listOf(Chapter(0, "Publisher marker", artworkUrl = "https://example.com/chapter.jpg"))
        assertEquals(publisher, BrinkNotesChapterPolicy.resolve(publisher, "00:10 HTML marker", "00:20 Plain marker", 60_000))
        assertEquals("HTML marker", BrinkNotesChapterPolicy.resolve(emptyList(), "<p>00:10 HTML marker</p>", "00:20 Plain marker", 60_000).single().title)
        assertEquals("Plain marker", BrinkNotesChapterPolicy.resolve(emptyList(), "", "00:20 Plain marker", 60_000).single().title)
    }
    @Test fun numericEntitiesAndBulletedMarkersWorkWithoutReadingScriptContent() {
        val chapters = BrinkNotesChapterPolicy.parse("<script>00:05 Hidden code</script><ul><li>[01&#58;20] Real topic</li><li>• 02:00 Next</li></ul>", 300_000)
        assertEquals(listOf(80_000L, 120_000L), chapters.map { it.startMs })
        assertTrue(BrinkNotesChapterPolicy.parse("No timestamp here\n00:10\n00:20 ---").isEmpty())
    }
}
