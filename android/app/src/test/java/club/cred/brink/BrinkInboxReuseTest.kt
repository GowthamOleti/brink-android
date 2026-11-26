package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

/** Republishing identical releases keeps instances so Inbox rows and heroes can skip recomposition. */
class BrinkInboxReuseTest {
    private fun episode(id: String, title: String = "Episode $id") =
        Episode(id, "show", title, "Show", "", "https://example.com/$id.mp3", 60, "", 0, publishedAt = id.hashCode().toLong())

    @Test fun identicalRefreshReturnsThePreviousList() {
        val previous = listOf(episode("a"), episode("b"))
        val refreshed = listOf(episode("a"), episode("b"))
        assertSame(previous, BrinkInboxPolicy.reuseUnchanged(previous, refreshed))
    }

    @Test fun onlyChangedEpisodesGetNewInstances() {
        val previous = listOf(episode("a"), episode("b"))
        val merged = BrinkInboxPolicy.reuseUnchanged(previous, listOf(episode("a"), episode("b", "Renamed"), episode("c")))
        assertSame(previous[0], merged[0])
        assertNotSame(previous[1], merged[1])
        assertEquals("Renamed", merged[1].title)
        assertEquals(listOf("a", "b", "c"), merged.map { it.id })
    }

    @Test fun reorderingKeepsInstancesButNotTheList() {
        val previous = listOf(episode("a"), episode("b"))
        val merged = BrinkInboxPolicy.reuseUnchanged(previous, listOf(episode("b"), episode("a")))
        assertNotSame(previous, merged)
        assertSame(previous[1], merged[0])
        assertSame(previous[0], merged[1])
    }

    @Test fun firstSnapshotIsUsedAsIs() {
        val next = listOf(episode("a"))
        assertSame(next, BrinkInboxPolicy.reuseUnchanged(null, next))
    }
}
