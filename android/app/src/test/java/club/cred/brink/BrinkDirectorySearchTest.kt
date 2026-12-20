package club.cred.brink

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class BrinkDirectorySearchTest {
    private val title = "Alkshkool بودكاست الكشكول"
    private val exact = Show("itunes-604064465", title, "Alkshkool", "Games", "", 0, emptyList(),
        "https://feeds.soundcloud.com/users/soundcloud:users:42991650/sounds.rss")
    private val episode = BrinkRemoteEpisode("Kshkool Games 378", title, exact.feedUrl, "378",
        "https://example.com/378.mp3", 0L, 4_524_000L, "", emptyList())

    @Test fun exactShowIsPublishedWhileEpisodesAreStillPending() = runBlocking {
        withTimeout(5000) {
            val pendingEpisodes = CompletableDeferred<List<BrinkRemoteEpisode>>()
            val shown = CompletableDeferred<BrinkDirectoryShows>()
            val answer = async {
                brinkDirectorySearch(title, { BrinkDirectoryShows(listOf(exact)) }, { pendingEpisodes.await() }) {
                    shown.complete(it)
                }
            }
            val ranked = BrinkSearchPolicy.showResults(title, "All", emptyList(), emptySet(), shown.await().rows, null) {}
            assertEquals(listOf(exact), ranked)
            assertFalse(answer.isCompleted)
            pendingEpisodes.complete(listOf(episode))
            assertEquals(listOf(episode), answer.await().episodes)
        }
    }

    @Test fun failedEpisodesLeaveTheValidShowVisible() = runBlocking {
        val emitted = mutableListOf<BrinkDirectoryShows>()
        val answer = brinkDirectorySearch(title, { BrinkDirectoryShows(listOf(exact)) },
            { throw IOException("episode endpoint unavailable") }, { emitted += it })
        assertEquals(listOf(BrinkDirectoryShows(listOf(exact))), emitted)
        assertEquals(emitted.single(), answer.shows)
        assertTrue(answer.episodes.isEmpty())
    }

    @Test fun correctionPublishesShowsBeforeWaitingForTheCorrectedEpisodeRequest() = runBlocking {
        withTimeout(5000) {
            val corrected = CompletableDeferred<List<BrinkRemoteEpisode>>()
            val requested = mutableListOf<String>()
            val shown = CompletableDeferred<BrinkDirectoryShows>()
            val search = async {
                brinkDirectorySearch("Alkshkol", { BrinkDirectoryShows(listOf(exact), "Alkshkool") }, {
                    requested += it
                    if (it == "Alkshkool") corrected.await() else emptyList()
                }) { shown.complete(it) }
            }
            assertEquals("Alkshkool", shown.await().correction)
            assertFalse(search.isCompleted)
            corrected.complete(listOf(episode))
            assertEquals(listOf(episode), search.await().episodes)
            assertEquals(listOf("Alkshkol", "Alkshkool"), requested)
        }
    }

    @Test fun quickQueryAndRegionChangesRejectLateAndRepeatedQueryResponses() {
        val gate = BrinkSearchRequestGate()
        val initial = BrinkDirectorySearchKey("alkshkool", "us")
        val us = BrinkState(searchQuery = initial.query, searchStorefront = "us",
            librarySettings = BrinkLibrarySettings(region = "us"))
        val usTicket = gate.advance()
        assertTrue(initial.canPublish(gate, usTicket, us))

        // A preference change blocks the old response even before Compose launches the replacement search.
        val changedRegion = us.copy(librarySettings = BrinkLibrarySettings(region = "sa"))
        assertFalse(initial.canPublish(gate, usTicket, changedRegion))
        val sa = changedRegion.copy(searchStorefront = "sa")
        val saTicket = gate.advance()
        val saRequest = initial.copy(storefront = "sa")
        assertTrue(saRequest.canPublish(gate, saTicket, sa))
        assertFalse(initial.canPublish(gate, usTicket, sa))

        val newQuery = sa.copy(searchQuery = "history")
        val newTicket = gate.advance()
        assertFalse(saRequest.canPublish(gate, saTicket, newQuery))
        assertTrue(saRequest.copy(query = "history").canPublish(gate, newTicket, newQuery))
        val repeatedTicket = gate.advance()
        assertFalse(saRequest.canPublish(gate, saTicket, sa))
        assertTrue(saRequest.canPublish(gate, repeatedTicket, sa))
    }

    @Test fun splitShowRankingKeepsExactArabicLatinAndSavedFeedResults() {
        val related = exact.copy(id = "related", title = "Alkshkool Extra", feedUrl = "https://example.com/feed")
        val saved = exact.copy(id = "saved")
        for (query in listOf(title, "بودكاست الكشكول", "Alkshkool")) {
            val catalog = listOf(saved)
            val provider = listOf(related, exact)
            val ranked = BrinkSearchPolicy.showResults(query, "All", catalog, emptySet(), provider, null) {}
            assertEquals(BrinkSearchPolicy.results(query, "All", catalog, emptySet(), provider).shows, ranked)
            assertTrue(ranked.contains(saved))
            assertFalse(ranked.contains(exact))
            if (query == title) assertEquals(saved, ranked.first())
        }
    }
    @Test fun typeaheadRanksExactThenPrefixesAndPreservesProviderOrderWithinEachGroup() {
        val suffix = exact.copy(id = "suffix", title = "Listen to Alkshkool", feedUrl = "https://example.com/suffix")
        val firstPrefix = exact.copy(id = "one", title = "Alkshkool Talks", feedUrl = "https://example.com/one")
        val secondPrefix = exact.copy(id = "two", title = "Alkshkool After Hours", feedUrl = "https://example.com/two")
        val standalone = exact.copy(id = "latin", title = "Alkshkool", feedUrl = "https://example.com/latin")
        val rows = listOf(suffix, firstPrefix, secondPrefix, exact, standalone)
        fun rank(query: String) = BrinkSearchPolicy.showResults(query, "All", emptyList(), emptySet(), rows, null) {}.map(Show::id)

        val prefixes = listOf(firstPrefix.id, secondPrefix.id, exact.id, standalone.id, suffix.id)
        for (typed in listOf("Al", "Alk", "Alksh")) assertEquals(prefixes, rank(typed))
        assertEquals(listOf(standalone.id, firstPrefix.id, secondPrefix.id, exact.id, suffix.id), rank("Alkshkool"))
    }

    @Test fun arabicTypeaheadUsesNamesInThePublishedTitleAndKeepsTheSavedIdentity() {
        val oldTitle = exact.copy(id = "saved", title = "Older library name")
        val other = exact.copy(id = "related", title = "حديث عن بودكاست الكشكول", feedUrl = "https://example.com/other")
        val standalone = exact.copy(id = "arabic", title = "بودكاست الكشكول", feedUrl = "https://example.com/arabic")
        val catalog = listOf(oldTitle)
        val rows = listOf(other, exact, standalone)
        fun rank(query: String) = BrinkSearchPolicy.showResults(query, "All", catalog, emptySet(), rows, null) {}.map(Show::id)

        assertEquals(listOf(oldTitle.id, standalone.id, other.id), rank("بودكاست الك"))
        assertEquals(listOf(standalone.id, oldTitle.id, other.id), rank("بودكاست الكشكول"))
        assertEquals(listOf(exact.id), BrinkSearchPolicy.showResults("Alkshkol", "All", listOf(exact), emptySet(),
            emptyList(), null) {}.map(Show::id))
    }
}
