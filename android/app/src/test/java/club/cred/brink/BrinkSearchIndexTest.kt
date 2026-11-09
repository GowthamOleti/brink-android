package club.cred.brink

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** The slimmed index (no per-episode word sets, per-show reuse) must rank exactly as before. */
class BrinkSearchIndexTest {
    private fun episode(id: String, title: String, body: String = "", published: Long = 0) =
        Episode(id, "show", title, "Brink podcast", body, "https://example.com/$id.mp3", 100, "", 1, publishedAt = published)
    private fun show(id: String, episodes: List<Episode>) = Show(id, "Show $id", "Host", "Technology", "", 1, episodes, "https://example.com/$id")

    @After fun clear() = BrinkSearchPolicy.clearIndex()

    @Test fun allQueryWordsMatchOnlyWholeWordsAcrossFields() {
        val words = episode("words", "Deep learning", "covers neural networks")
        val partial = episode("partial", "Learnings from networking")
        val result = BrinkSearchPolicy.results("networks learning", "All", listOf(show("s", listOf(words, partial))), emptySet(), emptyList(), emptyList())
        assertEquals(listOf("words"), result.episodes.map { it.id })
    }

    @Test fun catalogUpdatesReindexOnlyChangedShowsAndNeverServeStaleText() {
        val a = show("a", listOf(episode("a1", "Quantum basics")))
        val b = show("b", listOf(episode("b1", "Cooking pasta")))
        assertEquals(listOf("a1"), BrinkSearchPolicy.results("quantum", "All", listOf(a, b), emptySet(), emptyList(), emptyList()).episodes.map { it.id })
        val renamed = b.copy(episodes = listOf(episode("b1", "Quantum cooking")))
        val after = BrinkSearchPolicy.results("quantum", "All", listOf(a, renamed), emptySet(), emptyList(), emptyList()).episodes.map { it.id }
        assertEquals(setOf("a1", "b1"), after.toSet())
        assertTrue(BrinkSearchPolicy.results("pasta", "All", listOf(a, renamed), emptySet(), emptyList(), emptyList()).episodes.isEmpty())
        BrinkSearchPolicy.clearIndex()
        assertEquals(setOf("a1", "b1"), BrinkSearchPolicy.results("quantum", "All", listOf(a, renamed), emptySet(), emptyList(), emptyList()).episodes.map { it.id }.toSet())
    }

    @Test fun showOnlyIndexUpgradesToEpisodesWithoutLosingShows() {
        val a = show("a", listOf(episode("a1", "Xylophone")))
        val catalog = listOf(a)
        // One Latin letter searches shows only; the next query must add episodes to the cached index.
        val first = BrinkSearchPolicy.results("s", "All", catalog, emptySet(), emptyList(), emptyList())
        assertEquals(listOf("a"), first.shows.map { it.id })
        assertTrue(first.episodes.isEmpty())
        assertEquals(listOf("a1"), BrinkSearchPolicy.results("xylophone", "All", catalog, emptySet(), emptyList(), emptyList()).episodes.map { it.id })
    }
}
