package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** Pure guards for the work-avoidance rules in performance-sensitive paths. */
class BrinkPerformanceGuardsTest {
    @Test fun aDownloadWaitingOnlyForASlotBacksOffToFifteenMinutes() {
        var delay = BrinkDownloadAutomation.QUEUE_DRAIN_DELAY_SECONDS
        val delays = List(7) { BrinkDownloadAutomation.nextQueueDrainDelay(delay, admitted = 0, recovering = false).also { delay = it } }
        assertEquals(listOf(60L, 120L, 240L, 480L, 900L, 900L, 900L), delays)
    }

    @Test fun anAdmissionOrRecoveryKeepsTheShortQueueSuccessor() {
        assertEquals(30L, BrinkDownloadAutomation.nextQueueDrainDelay(900, admitted = 1, recovering = false))
        assertEquals(30L, BrinkDownloadAutomation.nextQueueDrainDelay(900, admitted = 0, recovering = true))
    }

    @Test fun monochromeSchemesAreSharedSoThemeConsumersCanSkip() {
        assertSame(monochromeColors(true), monochromeColors(true))
        assertSame(monochromeColors(false), monochromeColors(false))
        assertNotSame(monochromeColors(true), monochromeColors(false))
    }

    private fun publishedAt(date: String): Long {
        val xml = """<rss><channel><title>Show</title><item><title>Episode</title><guid>g</guid><pubDate>$date</pubDate><enclosure url="https://example.com/a.mp3"/></item></channel></rss>"""
        return BrinkFeedParser.parse(xml, Show("show", "Show", "", "", "", 0, emptyList(), "https://example.com/feed")).episodes.single().publishedAt
    }

    @Test fun rssAndIsoDatesBothParseWhicheverParserRunsFirst() {
        val expected = Instant.parse("2026-10-21T10:00:00Z").toEpochMilli()
        assertEquals(expected, publishedAt("Wed, 21 Oct 2026 10:00:00 +0000"))
        assertEquals(expected, publishedAt("21 Oct 2026 10:00:00 +0000"))
        assertEquals(expected, publishedAt("2026-10-21T10:00:00Z"))
        assertEquals(0L, publishedAt("not a date"))
    }

    @Test fun posterSummaryPlainTextFastPathNormalizesWhitespace() {
        assertEquals("Hello world from Brink", BrinkEpisodePosterSummary("  Hello\n\tworld   from Brink  "))
    }
}
