package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class BrinkBoundedFeedInputStreamTest {
    @Test fun exactBudgetCanReachEofAndZeroLengthReadConsumesNothing() {
        val stream = BrinkBoundedFeedInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3)
        assertEquals(0, stream.read(ByteArray(1), 0, 0))
        assertArrayEquals(byteArrayOf(1, 2, 3), stream.readBytes())
    }
    @Test fun oversizedResponseFailsDuringConsumptionBeforeAnAggregateBufferCanGrow() {
        val stream = BrinkBoundedFeedInputStream(ByteArrayInputStream(ByteArray(100)), 12)
        val buffer = ByteArray(8)
        assertEquals(8, stream.read(buffer))
        assertTrue(runCatching { stream.read(buffer) }.exceptionOrNull() is IOException)
    }
    @Test fun truncatingFeedBudgetEndsTheStreamAndReportsTheCut() {
        val exact = BrinkBoundedFeedInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 3, truncate = true)
        assertArrayEquals(byteArrayOf(1, 2, 3), exact.readBytes())
        assertFalse(exact.truncated)
        val over = BrinkBoundedFeedInputStream(ByteArrayInputStream(ByteArray(100) { it.toByte() }), 12, truncate = true)
        assertEquals(12, over.readBytes().size)
        assertTrue(over.truncated)
        assertEquals(-1, over.read())
        val single = BrinkBoundedFeedInputStream(ByteArrayInputStream(byteArrayOf(1, 2, 3)), 2, truncate = true)
        assertEquals(1, single.read()); assertEquals(2, single.read()); assertEquals(-1, single.read())
        assertTrue(single.truncated)
    }
    @Test fun aFeedCutByTheBudgetKeepsTheEpisodesCompletedBeforeIt() {
        val item = { n: Int -> "<item><guid>g$n</guid><title>Episode $n</title><enclosure url='https://example.com/$n.mp3'/></item>" }
        val xml = "<rss><channel><title>Big</title>" + (1..40).joinToString("") { item(it) } + "</channel></rss>"
        val bytes = xml.toByteArray()
        val budget = xml.indexOf(item(31)) + 20L
        val bounded = BrinkBoundedFeedInputStream(ByteArrayInputStream(bytes), budget, truncate = true)
        val show = Show("show", "Old", "", "", "", R.drawable.vergecast, emptyList(), "https://example.com/feed")
        val parsed = bounded.reader().use { BrinkFeedParser.parse(it, show, null, bounded::truncated) { true } }
        assertTrue(bounded.truncated)
        assertEquals("Big", parsed.title)
        assertEquals((1..30).map { "Episode $it" }.toSet(), parsed.episodes.map(Episode::title).toSet())
        // Without a budget cut, a broken document still fails.
        val broken = xml.substring(0, budget.toInt())
        assertTrue(runCatching { BrinkFeedParser.parse(broken, show) }.exceptionOrNull() is IllegalArgumentException)
    }
}
