package club.cred.brink

import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class BrinkDetachedPlaybackPlanTest {
    @Test fun resolvesAll151SavedIdsIncludingAutomaticItemsAbsentFromTheUIWindow() {
        val ids = (1..151).map { "episode-$it" }
        val resolved = mutableListOf<String>()
        assertEquals(ids.filterNot { it == "episode-72" }, BrinkDetachedPlaybackPlan.pending(ids, "episode-72", {
            resolved += it; it
        }, {}))
        assertTrue("episode-151" in resolved)
    }
    @Test fun aMissingQueuedRecordFailsRatherThanReturningATruncatedTimeline() {
        assertThrows(IllegalArgumentException::class.java) {
            BrinkDetachedPlaybackPlan.pending(listOf("a", "missing", "b"), "selected", { it.takeUnless { it == "missing" } }, {})
        }
    }
    @Test fun cancellationStopsResolvingBeforeAnotherRecordIsRead() {
        val resolved = mutableListOf<String>()
        assertThrows(CancellationException::class.java) {
            BrinkDetachedPlaybackPlan.pending(listOf("a", "b", "c"), "selected", { resolved += it; it }, {
                if (resolved.isNotEmpty()) throw CancellationException()
            })
        }
        assertEquals(listOf("a"), resolved)
    }
}
