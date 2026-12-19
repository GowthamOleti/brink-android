package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkShowReleasePolicyTest {
    private fun episode(id: String, date: Long) = Episode(id, "show", id, "Show", "", "https://example.com/$id.mp3", 60, "", 1, publishedAt = date)
    @Test fun enablingAlertsBaselinesHistoryAndOnlyNewDatedReleasesAlertLater() {
        val baseline = BrinkShowReleasePolicy.advance(null, listOf(episode("old", 100)), 500)
        assertTrue(baseline.second.isEmpty())
        val next = BrinkShowReleasePolicy.advance(baseline.first, listOf(episode("old", 100), episode("new", 600), episode("backfill", 50), episode("undated", 0), episode("future", 2000)), 1000)
        assertEquals(listOf("new"), next.second.map { it.id })
        assertEquals(600L, next.first.watermark)
        assertTrue(BrinkShowReleasePolicy.advance(next.first, listOf(episode("new", 600)), 1000).second.isEmpty())
        assertEquals(listOf("future"), BrinkShowReleasePolicy.advance(next.first, listOf(episode("future", 2000)), 2000).second.map { it.id })
    }
    @Test fun trimmedFeedsCannotRegressWatermarkAndLedgerStaysBounded() {
        val result = BrinkShowReleasePolicy.advance(BrinkReleaseLedger(1000, listOf("retained")), (1..100).map { episode("$it", it.toLong()) }, 2000)
        assertEquals(1000L, result.first.watermark)
        assertEquals(listOf("retained"), result.first.seen)
        assertTrue(result.second.isEmpty())
    }
    @Test fun differentEpisodeAtTheSameTimestampAlertsOnceWithoutReplayingItsSibling() {
        val first = episode("first", 100)
        val baseline = BrinkShowReleasePolicy.advance(null, listOf(first), 500).first
        val next = BrinkShowReleasePolicy.advance(baseline, listOf(first, episode("second", 100)), 500)
        assertEquals(listOf("second"), next.second.map { it.id })
        assertTrue(BrinkShowReleasePolicy.advance(next.first, listOf(first, episode("second", 100)), 500).second.isEmpty())
    }
    @Test fun oversizedTimestampTiesCloseTheirBoundaryWithoutRepeatedEvictedAlerts() {
        val tied = (1..40).map { episode("$it", 100) }
        val first = BrinkShowReleasePolicy.advance(BrinkReleaseLedger(50, emptyList()), tied, 500)
        assertEquals(40, first.second.size)
        assertEquals(32, first.first.seen.size)
        assertTrue(first.first.saturated)
        assertTrue(BrinkShowReleasePolicy.advance(first.first, tied.reversed(), 500).second.isEmpty())
        val trimmed = BrinkShowReleasePolicy.advance(first.first, tied.takeLast(5), 500)
        assertTrue(trimmed.first.saturated)
        assertTrue(BrinkShowReleasePolicy.advance(trimmed.first, tied, 500).second.isEmpty())
        val newer = BrinkShowReleasePolicy.advance(trimmed.first, tied + episode("newer", 101), 500)
        assertEquals(listOf("newer"), newer.second.map { it.id })
        assertFalse(newer.first.saturated)
    }
    @Test fun fourFeedBudgetRotatesWithoutStarvingTheRemainingShows() {
        val ids = (0..8).map(Int::toString)
        assertEquals(listOf("0", "1", "2", "3"), BrinkShowReleasePolicy.batch(ids, 0))
        assertEquals(listOf("4", "5", "6", "7"), BrinkShowReleasePolicy.batch(ids, 4))
        assertEquals(listOf("8", "0", "1", "2"), BrinkShowReleasePolicy.batch(ids, 8))
        assertEquals(listOf("only"), BrinkShowReleasePolicy.batch(listOf("only"), 3))
        assertTrue(BrinkShowReleasePolicy.batch(emptyList(), 1).isEmpty())
    }
    @Test fun alertPassesCoverALibraryWithinHoursAndStaySmallOnLowMemoryPhones() {
        val ids = (0 until 70).map(Int::toString)
        val size = BrinkShowReleasePolicy.passSize(constrained = false)
        // Three half-hour passes reach every one of 70 shows.
        val seen = (0 until 3).flatMap { BrinkShowReleasePolicy.batch(ids, it * size, size) }.toSet()
        assertEquals(ids.toSet(), seen)
        assertEquals(ids.take(5), BrinkShowReleasePolicy.batch(ids.take(5), 0, size))
        assertTrue(BrinkShowReleasePolicy.passSize(constrained = true) < size)
        assertEquals(1, BrinkShowReleasePolicy.passParallelism(constrained = true))
    }
}
