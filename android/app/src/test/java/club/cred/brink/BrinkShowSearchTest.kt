package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkShowSearchTest {
    private fun episode(id: String, title: String, notes: String = "", published: Long = 0, seconds: Long = 60) =
        Episode(id, "show", title, "Show", notes, "https://example.com/$id.mp3", seconds, "", 0, publishedAt = published)

    @Test
    fun everyWordMustMatchTitleOrNotesIgnoringCaseAndAccents() {
        val rows = sequenceOf(
            episode("a", "Café culture in Paris", published = 3),
            episode("b", "Cities", notes = "A walk through paris cafes", published = 2),
            episode("c", "Paris only", published = 1),
        )
        assertEquals(listOf("a", "b"), BrinkShowSearch.search(rows, "paris CAF", null).map { it.id })
        assertTrue(BrinkShowSearch.search(rows, "p", null).isEmpty())
    }

    @Test
    fun resultsKeepTheNewestMatchesAndFollowTheShowOrder() {
        val rows = (1..250).asSequence().map { episode("e$it", "Episode $it", published = it.toLong(), seconds = it.toLong()) }
        val newest = BrinkShowSearch.search(rows, "episode", BrinkShowEpisodeSort.Newest)
        assertEquals(BrinkShowSearch.LIMIT, newest.size)
        assertEquals("e250", newest.first().id)
        assertEquals("e151", newest.last().id)
        assertEquals("e151", BrinkShowSearch.search(rows, "episode", BrinkShowEpisodeSort.Oldest).first().id)
        assertEquals("e151", BrinkShowSearch.search(rows, "episode", BrinkShowEpisodeSort.Shortest).first().id)
    }

    @Test
    fun queueingUnplayedSkipsPlayedArchivedWaitingAndPlayingAndRunsOldestFirst() {
        val rows = (1..5).asSequence().map { episode("e$it", "E$it", published = it.toLong()) }
        val ids = BrinkShowQueuePolicy.candidates(rows, completed = setOf("e1"), archived = setOf("e2"),
            queued = setOf("e4"), currentId = "e5")
        assertEquals(listOf("e3"), ids)
        val many = (1..150).asSequence().map { episode("m$it", "M$it", published = it.toLong()) }
        val bounded = BrinkShowQueuePolicy.candidates(many, emptySet(), emptySet(), emptySet(), null)
        assertEquals(BrinkShowQueuePolicy.MAX, bounded.size)
        assertEquals("m51", bounded.first())
        assertEquals("m150", bounded.last())
    }

    @Test
    fun hiddenCountsTreatArchivedPlayedEpisodesAsArchived() {
        val counts = BrinkShowHiddenCounts.of(sequenceOf("a", "b", "c", "d"), completed = setOf("a", "b"), archived = setOf("b", "c"))
        assertEquals(BrinkShowHiddenCounts(played = 1, archived = 2), counts)
    }

    @Test
    fun selectionRangesIncludeTheRowAndStopAtTheListEdges() {
        val order = listOf("a", "b", "c", "d")
        assertEquals(listOf("a", "b", "c"), BrinkSelectionRange.of(order, "c", above = true))
        assertEquals(listOf("c", "d"), BrinkSelectionRange.of(order, "c", above = false))
        assertTrue(BrinkSelectionRange.of(order, "z", above = true).isEmpty())
        val selection = BrinkEpisodeSelection().apply { this.order = order; start("d") }
        selection.selectRange("b", above = true, select = true)
        assertEquals(setOf("a", "b", "d"), selection.ids.toSet())
        assertTrue(selection.rangeSelected("b", above = true))
        selection.selectRange("b", above = true, select = false)
        assertEquals(listOf("d"), selection.ids)
    }
}
