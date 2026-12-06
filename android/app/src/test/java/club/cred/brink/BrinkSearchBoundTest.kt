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
        val result = BrinkSearchPolicy.results("space", "All", catalog(many), emptySet(), emptyList(),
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
        val result = BrinkSearchPolicy.results("space", "All", catalog(all), emptySet(), emptyList(),
            episodeSource = { all.asSequence() })
        assertEquals("exact", result.episodes.first().id)
    }

    @Test fun twoLetterQueriesDoNotScanDescriptions() {
        val body = episode("body", "Other topic", "A xylophone special")
        val short = BrinkSearchPolicy.results("xy", "All", catalog(listOf(body)), emptySet(), emptyList(),
            episodeSource = { sequenceOf(body) })
        assertTrue(short.episodes.isEmpty())
        val longer = BrinkSearchPolicy.results("xyl", "All", catalog(listOf(body)), emptySet(), emptyList(),
            episodeSource = { sequenceOf(body) })
        assertEquals(listOf("body"), longer.episodes.map { it.id })
    }

    @Test fun theEpisodeIndexRanksExactlyAsStreamingDoes() {
        val words = listOf("space", "notes", "rocket", "Caf\u00E9", "don\u2019t", "hard fork", "launch", "orbit")
        val random = java.util.Random(11)
        fun text(n: Int) = List(n) { words[random.nextInt(words.size)] }.joinToString(" ")
        val other = Show("other", "Other show", "Someone", "News", "", 1, emptyList(), "https://example.com/other")
        val all = (0 until 600).map {
            val show = if (it < 200) "other" else "show"
            Episode("e$it", show, text(3), if (show == "other") "Other show" else "Brink podcast", text(12),
                "https://example.com/$it.mp3", 100, "", 1, publishedAt = random.nextInt(50).toLong())
        }
        val shows = catalog(all.filter { it.showId == "show" }) + other.copy(episodes = all.filter { it.showId == "other" })
        // Catalog order: one show's episodes, then the next show's.
        val index = BrinkSearchPolicy.buildEpisodeIndex(1, 1, listOf(BrinkSearchPolicy.EpisodeShow("other", "a"),
            BrinkSearchPolicy.EpisodeShow("show", "a")), { id -> all.asSequence().filter { it.showId == id } })
        try {
            for (query in listOf("space", "rocket launch", "cafe", "dont", "hardfork", "or", "brink", "orbit notes")) {
                for (category in listOf("All", "News")) {
                    val streamed = BrinkSearchPolicy.results(query, category, shows, emptySet(), emptyList(),
                        episodeSource = { all.asSequence() })
                    var reads = 0
                    val indexed = BrinkSearchPolicy.results(query, category, shows, emptySet(), emptyList(),
                        episodeSource = { error("The index answers without reading the library") }, episodeIndex = index,
                        readEpisodes = { refs -> reads = refs.size; refs.map { ref -> all.filter { it.showId == ref.showId }[ref.position] } })
                    assertEquals("$query/$category", streamed.episodes.map { it.id }, indexed.episodes.map { it.id })
                    assertEquals("$query/$category", streamed.episodeMatches, indexed.episodeMatches)
                    assertTrue(reads <= BrinkSearchPolicy.EPISODE_RESULT_LIMIT)
                }
            }
        } finally { BrinkSearchPolicy.clearIndex() }
    }

    @Test fun anIndexPastItsBudgetFallsBackToStreaming() {
        val all = (0 until 50).map { episode("e$it", "Space notes $it", "A long description of space") }
        val index = BrinkSearchPolicy.buildEpisodeIndex(1, 1, listOf(BrinkSearchPolicy.EpisodeShow("show", "a")),
            { all.asSequence() }, maxChars = 200)
        try {
            assertTrue(index.overflow)
            val result = BrinkSearchPolicy.results("space", "All", catalog(all), emptySet(), emptyList(),
                episodeSource = { all.asSequence() }, episodeIndex = index, readEpisodes = { error("Overflowed indexes are not read") })
            assertEquals(50, result.episodeMatches)
        } finally { BrinkSearchPolicy.clearIndex() }
    }

    @Test fun aRebuildReadsOnlyTheShowsWhoseEpisodesChanged() {
        val a = (0 until 5).map { Episode("a$it", "a", "Alpha $it", "A", "", "https://example.com/a$it.mp3", 1, "", 1) }
        val b = (0 until 5).map { Episode("b$it", "b", "Beta $it", "B", "", "https://example.com/b$it.mp3", 1, "", 1) }
        val read = ArrayList<String>()
        fun build(library: Long, bVersion: String, bEpisodes: List<Episode>) = BrinkSearchPolicy.buildEpisodeIndex(library, 1,
            listOf(BrinkSearchPolicy.EpisodeShow("a", "1"), BrinkSearchPolicy.EpisodeShow("b", bVersion)),
            { id -> read += id; (if (id == "a") a else bEpisodes).asSequence() })
        try {
            build(1, "1", b)
            assertEquals(listOf("a", "b"), read)
            read.clear()
            val newer = b + Episode("b5", "b", "Beta new", "B", "", "https://example.com/b5.mp3", 1, "", 1)
            val index = build(2, "2", newer)
            assertEquals(listOf("b"), read)
            assertEquals((a + newer).map { BrinkSearchPolicy.normalizedText(it.title) }, index.titles.toList())
            assertEquals(BrinkSearchPolicy.EpisodeRef("b", "2", 5), index.ref(10))
            assertEquals(listOf(0, 5), index.starts.toList())
            assertSame(index, BrinkSearchPolicy.episodeIndex(2, 1))
            assertNull(BrinkSearchPolicy.episodeIndex(2, 2))
        } finally { BrinkSearchPolicy.clearIndex() }
    }

    @Test fun descriptionsAreSearchedThroughTheirOpeningOnly() {
        val filler = List(60) { "word" }.joinToString(" ")
        val early = episode("early", "One", "Guest Ada Lovelace joins. $filler")
        val late = episode("late", "Two", "$filler and guest Grace Hopper")
        val all = listOf(early, late)
        assertTrue(BrinkSearchPolicy.searchedDescription(late.description).length <= BrinkSearchPolicy.DESCRIPTION_SEARCH_LENGTH)
        assertFalse(BrinkSearchPolicy.searchedDescription(late.description).endsWith("wor"))
        for (query in listOf("lovelace", "hopper")) {
            val result = BrinkSearchPolicy.results(query, "All", catalog(all), emptySet(), emptyList(), episodeSource = { all.asSequence() })
            assertEquals(query, if (query == "lovelace") listOf("early") else emptyList(), result.episodes.map { it.id })
        }
    }
}
