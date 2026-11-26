package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

/** Library search must stay bounded on 2–3 GB phones, however short the query or large the library. */
class BrinkSearchBoundTest {
    private fun episode(id: String, title: String, body: String = "", published: Long = 0) =
        Episode(id, "show", title, "Brink podcast", body, "https://example.com/$id.mp3", 100, "", 1, publishedAt = published)
    private fun catalog(episodes: List<Episode>) =
        listOf(Show("show", "Brink podcast", "Host", "Technology", "", 1, episodes, "https://example.com/show"))

    @Test fun keepsOnlyTheBestMatchesButCountsThemAll() {
        val many = (0 until 1_000).map { episode("e$it", "Space notes $it", published = it.toLong()) }
        val result = BrinkSearchPolicy.results("space", "All", catalog(many), emptySet(), emptyList(), emptyList(),
            episodeSource = { many.asSequence() })
        assertEquals(BrinkSearchPolicy.EPISODE_RESULT_LIMIT, result.episodes.size)
        assertEquals(1_000, result.episodeMatches)
        // Same order a full stable sort gives: equal scores, newest first.
        assertEquals((999 downTo 800).map { "e$it" }, result.episodes.map { it.id })
    }

    @Test fun boundedResultsKeepHigherScoresAheadOfRecency() {
        val exact = episode("exact", "space", published = 1)
        val newer = (0 until 500).map { episode("n$it", "Space notes $it", published = 1_000L + it) }
        val all = newer + exact
        val result = BrinkSearchPolicy.results("space", "All", catalog(all), emptySet(), emptyList(), emptyList(),
            episodeSource = { all.asSequence() })
        assertEquals("exact", result.episodes.first().id)
    }

    @Test fun twoLetterQueriesDoNotScanDescriptions() {
        val body = episode("body", "Other topic", "A xylophone special")
        val short = BrinkSearchPolicy.results("xy", "All", catalog(listOf(body)), emptySet(), emptyList(), emptyList(),
            episodeSource = { sequenceOf(body) })
        assertTrue(short.episodes.isEmpty())
        val longer = BrinkSearchPolicy.results("xyl", "All", catalog(listOf(body)), emptySet(), emptyList(), emptyList(),
            episodeSource = { sequenceOf(body) })
        assertEquals(listOf("body"), longer.episodes.map { it.id })
    }
}
