package club.cred.brink

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BrinkAutoQueueWorkerTest {
    private fun show(id: String) = Show(id, "Podcast $id", "", "", "", 0,
        listOf(Episode("$id-episode", id, "Episode", "Podcast $id", "", "https://example.com/$id.mp3", 60, "", 0, publishedAt = 100)),
        "https://example.com/$id.xml")
    private class Host(ids: List<String>) : BrinkAutoQueueFeedRunner.Host {
        var generation = "library"
        var rules = 1L
        var epoch = 1L
        val active = ids.toMutableSet()
        var planValue: BrinkAutoQueueRunPlan? = BrinkAutoQueueRunPlan(epoch, generation, rules, ids)
        val loaded = mutableListOf<String>()
        val fetched = mutableListOf<String>()
        val committed = mutableListOf<Show>()
        var missing = emptySet<String>()
        var rejectCommit = false
        var afterLoad: (String) -> Unit = {}
        var fetch: suspend (Show) -> Show = { it }
        override suspend fun plan() = planValue
        override suspend fun isCurrent(plan: BrinkAutoQueueRunPlan, showId: String) =
            plan.epoch == epoch && plan.generation == generation && plan.rulesRevision == rules && showId in active
        override suspend fun loadShow(showId: String): Show? {
            loaded += showId; afterLoad(showId)
            return if (showId in missing) null else Show(showId, "Podcast $showId", "", "", "", 0, emptyList(), "https://example.com/$showId.xml")
        }
        override suspend fun refresh(show: Show): Show { fetched += show.id; return fetch(show) }
        override suspend fun commit(plan: BrinkAutoQueueRunPlan, fetched: Show): Boolean {
            if (rejectCommit || !isCurrent(plan, fetched.id)) return false
            committed += fetched
            return true
        }
    }

    @Test fun rotatingBatchIsDeterministicBoundedAndEventuallyVisitsEveryActiveShow() {
        val active = (0..10).map { "show-${it.toString().padStart(2, '0')}" }.reversed()
        var cursor = 0
        val visited = linkedSetOf<String>()
        repeat(3) {
            val (selected, next) = BrinkAutoQueueWorkPolicy.select(active, cursor)
            assertEquals(4, selected.size)
            assertEquals(selected.size, selected.distinct().size)
            visited.addAll(selected); cursor = next
        }
        assertEquals(active.toSet(), visited)
        assertEquals(listOf("show-10", "show-00", "show-01", "show-02"), BrinkAutoQueueWorkPolicy.select(active, 10).first)
        assertEquals(emptyList<String>() to 0, BrinkAutoQueueWorkPolicy.select(emptyList(), 500))
    }

    @Test fun cachedNotModifiedFeedStillCommitsItsSuccessfulFirstRefreshBaseline() = runBlocking {
        val host = Host(listOf("one", "two"))
        val result = BrinkAutoQueueFeedRunner(host).run()
        assertEquals(2, result.attempted)
        assertEquals(2, result.committed)
        assertEquals(listOf("one", "two"), host.fetched)
        assertEquals(listOf("one", "two"), host.committed.map { it.id })
    }

    @Test fun aFailedPublisherDoesNotStarveTheRemainingBatch() = runBlocking {
        val host = Host(listOf("bad", "good", "other", "last"))
        host.fetch = { if (it.id == "bad") throw IOException("Unavailable publisher") else it }
        val result = BrinkAutoQueueFeedRunner(host).run()
        assertEquals(4, result.attempted)
        assertEquals(3, result.committed)
        assertEquals(1, result.failed)
        assertEquals(listOf("good", "other", "last"), host.committed.map { it.id })
    }

    @Test fun disableOrUnfollowDuringFetchCannotPublishItsResult() = runBlocking {
        val host = Host(listOf("one", "two"))
        host.fetch = { host.active.remove(it.id); it }
        val result = BrinkAutoQueueFeedRunner(host).run()
        assertTrue(result.stale)
        assertEquals(listOf("one"), host.fetched)
        assertTrue(host.committed.isEmpty())
    }

    @Test fun ruleRevisionAndLibraryReplacementInvalidateInFlightPublisherResponses() = runBlocking {
        for (change in listOf<(Host) -> Unit>({ it.rules++ }, { it.epoch++ }, { it.generation = "replacement" })) {
            val host = Host(listOf("one", "two"))
            host.fetch = { fetched -> change(host); fetched }
            assertTrue(BrinkAutoQueueFeedRunner(host).run().stale)
            assertTrue(host.committed.isEmpty())
        }
    }

    @Test fun changeWhileReadingHeaderAvoidsStartingTheNetworkRequest() = runBlocking {
        val host = Host(listOf("one"))
        host.afterLoad = { host.rules++ }
        assertTrue(BrinkAutoQueueFeedRunner(host).run().stale)
        assertTrue(host.fetched.isEmpty())
    }

    @Test fun transactionRejectStopsTheOldPlanInsteadOfFetchingMoreShows() = runBlocking {
        val host = Host(listOf("one", "two")); host.rejectCommit = true
        val result = BrinkAutoQueueFeedRunner(host).run()
        assertTrue(result.stale)
        assertEquals(listOf("one"), host.fetched)
        assertTrue(host.committed.isEmpty())
    }

    @Test fun missingShowDoesNotFetchOrPreventOtherOptedInShowsFromUpdating() = runBlocking {
        val host = Host(listOf("missing", "good")); host.missing = setOf("missing")
        val result = BrinkAutoQueueFeedRunner(host).run()
        assertEquals(1, result.missing)
        assertEquals(listOf("good"), host.fetched)
        assertEquals(1, result.committed)
    }

    @Test fun cancellationPropagatesWithoutPublicationOrContinuingTheBatch() = runBlocking {
        val host = Host(listOf("one", "two")); host.fetch = { throw CancellationException("Stopped") }
        try {
            BrinkAutoQueueFeedRunner(host).run()
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertEquals(listOf("one"), host.fetched)
        assertTrue(host.committed.isEmpty())
    }

    @Test fun unexpectedPublisherIdentityNeverWritesAnotherShowsCatalogue() = runBlocking {
        val host = Host(listOf("one", "two")); host.fetch = { show("foreign") }
        val result = BrinkAutoQueueFeedRunner(host).run()
        assertEquals(2, result.failed)
        assertTrue(host.committed.isEmpty())
    }

    @Test fun emptyOrInactivePlanDoesNotReadHeadersOrUseNetwork() = runBlocking {
        val empty = Host(emptyList()); empty.planValue = null
        assertEquals(BrinkAutoQueueRunResult(), BrinkAutoQueueFeedRunner(empty).run())
        assertTrue(empty.loaded.isEmpty())
        val disabled = Host(listOf("one")); disabled.active.clear()
        assertTrue(BrinkAutoQueueFeedRunner(disabled).run().stale)
        assertTrue(disabled.loaded.isEmpty())
    }
}
