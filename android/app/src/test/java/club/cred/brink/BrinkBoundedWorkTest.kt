package club.cred.brink

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class BrinkBoundedWorkTest {
    @Test fun restoredFeedRefillUsesLowerConcurrencyWithoutChangingOrdinaryRefresh() {
        val standard = BrinkDeviceProfile(constrained = false, imageCacheBytes = 0)
        val constrained = BrinkDeviceProfile(constrained = true, imageCacheBytes = 0)
        assertEquals(6, brinkFeedParallelism(standard, restoringBackup = false))
        assertEquals(3, brinkFeedParallelism(constrained, restoringBackup = false))
        assertEquals(2, brinkFeedParallelism(standard, restoringBackup = true))
        assertEquals(1, brinkFeedParallelism(constrained, restoringBackup = true))
    }

    @Test fun neverRunsMoreThanTheLimitAndRunsEveryItem() = runBlocking {
        var running = 0; var peak = 0; val done = mutableListOf<Int>()
        forEachBounded((1..20).toList(), 3) { item ->
            running++; peak = maxOf(peak, running)
            delay((20 - item).toLong())
            running--; done += item
        }
        assertEquals(3, peak)
        assertEquals((1..20).toSet(), done.toSet())
    }

    @Test fun orderedResultsArriveInInputOrderWhileWorkOverlaps() = runBlocking {
        var running = 0; var peak = 0
        val seen = mutableListOf<Int>()
        forEachOrderedBounded((1..15).toList(), 4, map = { item ->
            running++; peak = maxOf(peak, running)
            delay(((item * 7) % 11).toLong() * 3)
            running--; item * 10
        }) { seen += it }
        assertEquals((1..15).map { it * 10 }, seen)
        assertTrue("work overlapped", peak > 1)
        assertTrue("limit held", peak <= 4)
    }

    @Test fun aFailureStopsTheRestAndReachesTheCaller() = runBlocking {
        try {
            forEachBounded((1..10).toList(), 2) { if (it == 3) error("boom") else delay(5) }
            fail("expected the failure")
        } catch (expected: IllegalStateException) { assertEquals("boom", expected.message) }
    }
}
