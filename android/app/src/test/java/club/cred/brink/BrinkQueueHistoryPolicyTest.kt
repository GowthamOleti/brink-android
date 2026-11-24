package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkQueueHistoryPolicyTest {
    @Test fun addingMissingPreservesSnapshotOrderAndSkipsTheCurrentAndQueuedEpisodes() {
        val saved = listOf("saved-first", "already-queued", "playing", "saved-second", "saved-first")
        val waiting = listOf("already-queued", "keep-this")
        assertEquals(listOf("already-queued", "keep-this", "saved-first", "saved-second"),
            waiting + BrinkQueueHistoryPolicy.missing(saved, waiting, "playing"))
        assertTrue(BrinkQueueHistoryPolicy.missing(listOf("playing", "already-queued"), waiting, "playing").isEmpty())
    }
    @Test fun preservesOrderAndEveryIdBeyondTheOldHundredItemBoundary() {
        val ids = (0..150).map { "episode-$it" }
        val pages = BrinkQueueHistoryPolicy.pages(ids)
        assertEquals(listOf(100, 51), pages.map { it.size })
        assertEquals(ids, pages.flatten())
    }
    @Test fun rejectsOversizeAndInvalidInputRatherThanTruncatingOrDeduplicating() {
        assertFalse(BrinkQueueHistoryPolicy.accepts(List(10_001) { "$it" }))
        assertFalse(BrinkQueueHistoryPolicy.accepts(listOf("duplicate", "duplicate")))
        assertFalse(BrinkQueueHistoryPolicy.accepts(listOf(" ")))
        assertFalse(BrinkQueueHistoryPolicy.accepts(listOf("x".repeat(4097))))
        assertFalse(BrinkQueueHistoryPolicy.accepts(List(100) { "$it" + "x".repeat(3000) }))
        assertTrue(BrinkQueueHistoryPolicy.accepts(emptyList()))
    }
    @Test fun pagesBoundBothRowsAndCharactersIncludingLongUnicodeIds() {
        val ids = List(50) { "$it" + "界🎧".repeat(1000) }
        val pages = BrinkQueueHistoryPolicy.pages(ids)
        assertEquals(ids, pages.flatten())
        assertTrue(pages.all { it.size <= 100 && it.sumOf(String::length) <= 16 * 1024 })
    }
    @Test fun digestIsOrderSensitiveAndCannotConfuseConcatenationBoundaries() {
        assertNotEquals(BrinkQueueHistoryPolicy.digest(listOf("ab", "c")), BrinkQueueHistoryPolicy.digest(listOf("a", "bc")))
        assertNotEquals(BrinkQueueHistoryPolicy.digest(listOf("a", "b")), BrinkQueueHistoryPolicy.digest(listOf("b", "a")))
    }
}
