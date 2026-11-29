package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkShowLoadingPolicyTest {
    @Test fun successfulEmptyOrPopulatedFeedDoesNotFetchAgainInsideTheFreshnessWindow() {
        assertFalse(BrinkShowLoadingPolicy.shouldFetch("https://example.com/feed", 0, 119_999))
        assertTrue(BrinkShowLoadingPolicy.shouldFetch("https://example.com/feed", 0, 120_000))
    }
    @Test fun completingAnOlderRefreshDoesNotWithdrawANewlyOpenedDirectoryShow() {
        val old = Show("a", "Old title", "", "", "", 1, emptyList())
        val refreshed = old.copy(title = "Refreshed title")
        val selected = old.copy(id = "b", title = "Newly opened directory show")
        assertEquals(listOf(refreshed, selected), BrinkShowLoadingPolicy.preserveNewSelections(listOf(refreshed), listOf(old, selected)))
    }
    @Test fun selectingDirectoryMetadataPreservesTheExistingFeedIdentityAndEpisodes() {
        val episode = Episode("saved-episode", "saved-id", "Episode", "Show", "", "https://example.com/audio", 100, "", 1)
        val saved = Show("saved-id", "Show", "", "", "", 1, listOf(episode), "https://example.com/feed")
        val directory = saved.copy(id = "directory-id", episodes = emptyList())
        assertSame(saved, BrinkShowLoadingPolicy.resolveSelection("directory-id", listOf(saved), listOf(directory), emptyList()))
        assertSame(saved, BrinkShowLoadingPolicy.resolveSelection(directory.id, listOf(saved), emptyList(), emptyList(), directory))
    }
    @Test fun brandNewEmptyDirectoryShowCanBeSelectedBeforeItsPublisherFetch() {
        val directory = Show("new-id", "Show", "", "", "", 1, emptyList(), "https://example.com/feed")
        assertSame(directory, BrinkShowLoadingPolicy.resolveSelection(directory.id, emptyList(), listOf(directory), emptyList()))
        assertNull(BrinkShowLoadingPolicy.resolveSelection("missing", emptyList(), listOf(directory), emptyList()))
    }
    @Test fun cancellationIsNotReportedAsAnEmptyOrFailedPublisherFeed() {
        assertNull(BrinkShowLoadingPolicy.failureMessage(kotlinx.coroutines.CancellationException("Left page")))
        assertNotNull(BrinkShowLoadingPolicy.failureMessage(java.io.IOException("private provider details")))
        assertFalse(BrinkShowLoadingPolicy.failureMessage(java.io.IOException("private provider details"))!!.contains("private provider details"))
    }
    @Test fun failedOrNeverLoadedFeedRemainsRetryableAndLocalShowsDoNotFetch() {
        assertTrue(BrinkShowLoadingPolicy.shouldFetch("https://example.com/feed", null, 1))
        assertFalse(BrinkShowLoadingPolicy.shouldFetch("", null, 1))
    }

    @Test fun batchRefreshDistinguishesInFlightShowsFromPublisherFailures() {
        assertEquals("Your shows are up to date", BrinkShowLoadingPolicy.refreshSummary(3, 3, 0, 0))
        assertEquals("Updated 1 of 4 shows. 2 already refreshing. Retry unavailable shows.",
            BrinkShowLoadingPolicy.refreshSummary(4, 1, 2, 0))
        assertEquals("Updated 0 of 2 shows. 2 already refreshing.", BrinkShowLoadingPolicy.refreshSummary(2, 0, 2, 0))
        assertEquals("Updated 0 of 1 shows. 1 has no publisher feed.", BrinkShowLoadingPolicy.refreshSummary(1, 0, 0, 1))
    }

    @Test fun refreshedHeadersKeepUnchangedShowInstancesAndTheListWhenNothingChanged() {
        val a = Show("a", "A", "", "", "About A", 1, emptyList(), "https://example.com/a")
        val b = Show("b", "B", "", "", "About B", 1, emptyList(), "https://example.com/b")
        val previous = listOf(a, b)
        val decodedAgain = listOf(a.copy(), b.copy())
        assertSame(previous, BrinkShowLoadingPolicy.reuseUnchanged(previous, decodedAgain))

        val retitled = b.copy(title = "B, updated")
        val merged = BrinkShowLoadingPolicy.reuseUnchanged(previous, listOf(a.copy(), retitled))
        assertEquals(listOf(a, retitled), merged)
        assertSame(a, merged[0])
        assertSame(retitled, merged[1])
    }
    @Test fun reuseFollowsTheNewOrderAndDropsRemovedShows() {
        val a = Show("a", "A", "", "", "", 1, emptyList())
        val b = Show("b", "B", "", "", "", 1, emptyList())
        val c = Show("c", "C", "", "", "", 1, emptyList())
        val merged = BrinkShowLoadingPolicy.reuseUnchanged(listOf(a, b, c), listOf(c.copy(), a.copy()))
        assertEquals(listOf(c, a), merged)
        assertSame(c, merged[0])
        assertSame(a, merged[1])
        // A loaded show in state is not equal to its header-only decode, so the fresh header wins.
        val episode = Episode("e", "a", "Episode", "A", "", "https://example.com/audio", 100, "", 1)
        val header = a.copy()
        assertSame(header, BrinkShowLoadingPolicy.reuseUnchanged(listOf(a.copy(episodes = listOf(episode))), listOf(header))[0])
    }

}
