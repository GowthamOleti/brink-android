package club.cred.brink

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.text.Collator
import java.util.Locale

/** iPhone parity for smart playlists: Liked tri-state, Playlist length, Show limits, suggestions and page views. */
class BrinkSmartPlaylistParityTest {
    private val now = 40L * 86_400_000
    private fun episode(id: String, show: String = "show", duration: Long = 1800, published: Long = now - 1000, title: String = id) =
        Episode(id, show, title, show, "", "https://example.com/$id.mp3", duration, "", 0, publishedAt = published, detailsLoaded = false)
    private fun context(followed: Set<String> = setOf("show"), liked: Set<String> = emptySet()) =
        BrinkSmartPlaylistContext(followed, emptyList(), emptySet(), emptySet(), emptySet(), liked, now)
    private fun query(values: List<Episode>, rules: BrinkSmartRules, ctx: BrinkSmartPlaylistContext = context(), limit: Int = 50) =
        BrinkSmartPlaylistEngine.evaluate(values.asSequence(), rules, ctx, limit)

    @Test fun codecRoundTripsNewRulesAndOldJsonStillDecodes() {
        val rules = BrinkSmartRules(excludeLiked = true, playlistMinutes = 90, showLimits = mapOf("a" to 2, "b" to 10))
        val playlist = BrinkSmartPlaylist("id", "Name", rules)
        assertEquals(playlist, BrinkSmartPlaylistCodec.decode(BrinkSmartPlaylistCodec.encode(playlist)))

        val old = BrinkSmartPlaylistCodec.encode(BrinkSmartPlaylist("old", "Old", BrinkSmartRules(likedOnly = true)))
        assertFalse(old.getJSONObject("rules").has("excludeLiked"))
        assertFalse(old.getJSONObject("rules").has("playlistMinutes"))
        assertFalse(old.getJSONObject("rules").has("showLimits"))
        val decoded = BrinkSmartPlaylistCodec.decode(JSONObject(old.toString())).rules
        assertTrue(decoded.likedOnly)
        assertFalse(decoded.excludeLiked)
        assertNull(decoded.playlistMinutes)
        assertTrue(decoded.showLimits.isEmpty())
    }

    @Test fun invalidCombinationsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartRules(likedOnly = true, excludeLiked = true).validated() }
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartRules(playlistMinutes = 10).validated() }
        assertThrows(IllegalArgumentException::class.java) { BrinkSmartRules(showLimits = mapOf("a" to 3)).validated() }
    }

    @Test fun excludeLikedLeavesLikedEpisodesOut() {
        val entries = listOf(episode("liked"), episode("plain"))
        assertEquals(listOf("plain"), query(entries, BrinkSmartRules(excludeLiked = true), context(liked = setOf("liked"))).ids)
    }

    @Test fun showLimitsKeepEachShowsNewestMatches() {
        val entries = (1..5).map { episode("a$it", "a", published = it * 1000L) } + (1..3).map { episode("b$it", "b", published = it * 1000L + 500) }
        val rules = BrinkSmartRules(showLimits = mapOf("a" to 2))
        val result = query(entries, rules, context(setOf("a", "b")))
        assertEquals(listOf("a5", "a4", "b3", "b2", "b1"), result.ids)
        assertEquals(5, result.totalCount)
        // The same cap holds on playlist-grid covers.
        assertEquals(listOf("a5", "a4"), BrinkSmartPlaylistEngine.top(entries.asSequence(),
            mapOf("p" to BrinkSmartRules(showIds = setOf("a"), showLimits = mapOf("a" to 2))), context(setOf("a", "b")), 8).getValue("p").map { it.id })
    }

    @Test fun playlistLengthFillsTheBudgetSkippingWhatDoesNotFit() {
        // 60-minute budget, newest first: 40m fits, 30m doesn't (20m left), unknown length skipped, 10m and 5m fill it.
        val entries = listOf(episode("forty", duration = 2400, published = 5000), episode("thirty", duration = 1800, published = 4000),
            episode("unknown", duration = 0, published = 3000), episode("ten", duration = 600, published = 2000),
            episode("five", duration = 300, published = 1000))
        val result = query(entries, BrinkSmartRules(playlistMinutes = 60), limit = 50)
        assertEquals(listOf("forty", "ten", "five"), result.ids)
        assertEquals(3, result.totalCount)
    }

    @Test fun fitStopsAtTheCountLimit() {
        val ranked = (1..5).map { episode("e$it", duration = 60) }
        assertEquals(listOf("e1", "e2"), BrinkSmartPlaylistEngine.fit(ranked, 3600, 2).map { it.id })
    }

    @Test fun containsRanksWhenMembershipDependsOnOtherMatches() {
        val entries = listOf(episode("new", duration = 3000, published = 3000), episode("old", duration = 3000, published = 1000))
        val rules = BrinkSmartRules(playlistMinutes = 60)
        assertTrue(BrinkSmartPlaylistEngine.contains(entries[0], rules, context()) { entries.asSequence() })
        assertFalse(BrinkSmartPlaylistEngine.contains(entries[1], rules, context()) { entries.asSequence() })
    }

    @Test fun genreSuggestionSkipsGenresThatAlreadyHaveAPlaylist() {
        val history = BrinkSmartPlaylistDefaults.genrePlaylist("History")
        assertEquals("Comedy", BrinkSmartPlaylistDefaults.genreSuggestion(listOf(history), listOf("History", "Comedy")))
        assertEquals(BrinkSmartPlaylistDefaults.FALLBACK_GENRE, BrinkSmartPlaylistDefaults.genreSuggestion(emptyList(), emptyList()))
        assertNull(BrinkSmartPlaylistDefaults.genreSuggestion(listOf(history), listOf("history")))
        assertNull(BrinkSmartPlaylistDefaults.withGenre(listOf(history), "History"))
        assertEquals(2, BrinkSmartPlaylistDefaults.withGenre(listOf(history), "Comedy")?.size)
    }

    @Test fun viewOrderSortsForDisplayAndKeepsUnknownsLast() {
        val rows = listOf(episode("b", "Zeta", duration = 0, published = 0, title = "beta"),
            episode("a", "Alpha", duration = 600, published = 2000, title = "Alpha"),
            episode("c", "Alpha", duration = 1200, published = 1000, title = "gamma"))
        val collator = Collator.getInstance(Locale.ENGLISH)
        fun ids(sort: BrinkPlaylistViewSort) = BrinkPlaylistViewOrder.sorted(rows, sort, collator).map { it.id }
        assertEquals(listOf("b", "a", "c"), ids(BrinkPlaylistViewSort.Playlist))
        assertEquals(listOf("a", "c", "b"), ids(BrinkPlaylistViewSort.Newest))
        assertEquals(listOf("c", "a", "b"), ids(BrinkPlaylistViewSort.Oldest))
        assertEquals(listOf("a", "c", "b"), ids(BrinkPlaylistViewSort.Shortest))
        assertEquals(listOf("c", "a", "b"), ids(BrinkPlaylistViewSort.Longest))
        assertEquals(listOf("a", "b", "c"), ids(BrinkPlaylistViewSort.Title))
        assertEquals(listOf("a", "c", "b"), ids(BrinkPlaylistViewSort.Show))
    }

    @Test fun defaultViewsAreNotStored() {
        val layout = BrinkPlaylistLayout().withView("manual:a", BrinkPlaylistView(showArchived = true))
        assertTrue(layout.view("manual:a").showArchived)
        assertEquals(BrinkPlaylistView(), layout.view("smart:b"))
        assertTrue(layout.withView("manual:a", BrinkPlaylistView()).views.isEmpty())
    }
}
