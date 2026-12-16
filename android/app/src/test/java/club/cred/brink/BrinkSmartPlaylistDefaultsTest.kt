package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrinkSmartPlaylistDefaultsTest {
    private val newReleases = BrinkSmartPlaylistDefaults.Template.NewReleases

    @Test fun starterTemplatesUseTheTopGenreAndKeepStableIds() {
        fun show(id: String, vararg genres: String, category: String = "") =
            Show(id, id, "", category, "", 0, emptyList(), genres = genres.toList())
        val shows = listOf(show("one", "Science", "science", "Comedy", "Podcasts"),
            show("two", "science"), show("three", category = "Science"), show("four", "Comedy"))
        val starters = BrinkSmartPlaylistDefaults.starters(shows, "New Releases", "Under 1 Hour")

        assertEquals(listOf("New Releases", "Science", "Under 1 Hour"), starters.map { it.name })
        assertEquals(14, starters[0].rules.releasedWithinDays)
        assertEquals(setOf("Science"), starters[1].rules.genres)
        assertEquals(3600, starters[2].rules.maxDurationSec)
        assertTrue(starters.all { it.rules.status == BrinkSmartStatus.Unfinished })
        assertEquals(starters.map { it.id },
            BrinkSmartPlaylistDefaults.starters(shows.reversed(), "Nouveautés", "Moins d’une heure").map { it.id })
        assertEquals(listOf(starters.first(), starters.last()),
            BrinkSmartPlaylistDefaults.starters(listOf(show("none", "Podcasts")), "New Releases", "Under 1 Hour"))
    }

    @Test fun composerNeedsAnEpisodeRuleToMakeAPlaylistSmart() {
        val default = BrinkPlaylistComposerPolicy.defaultRules
        assertFalse(BrinkPlaylistComposerPolicy.createsSmartPlaylist(default))
        assertFalse(BrinkPlaylistComposerPolicy.createsSmartPlaylist(default.copy(resultLimit = 10, sort = BrinkSmartSort.Oldest)))
        assertTrue(BrinkPlaylistComposerPolicy.createsSmartPlaylist(default.copy(genres = setOf("History"))))
        assertTrue(BrinkPlaylistComposerPolicy.createsSmartPlaylist(default.copy(status = BrinkSmartStatus.Completed)))
    }

    @Test fun aSuggestionSavesUnderItsFixedIdOnceEvenWhenTappedTwice() {
        val first = BrinkSmartPlaylistDefaults.withTemplate(emptyList(), newReleases, " New Releases ")!!
        assertEquals(listOf(BrinkSmartPlaylist("default-smart-new-releases", "New Releases", newReleases.rules)), first)
        assertNull(BrinkSmartPlaylistDefaults.withTemplate(first, newReleases, "New Releases"))
        // An older random-ID copy with the same rules also counts as already there.
        assertNull(BrinkSmartPlaylistDefaults.withTemplate(listOf(BrinkSmartPlaylist("b7", "Fresh", newReleases.rules)), newReleases, "New Releases"))
    }

    @Test fun identicalUntouchedDefaultsCollapseToOneTheSameOnEveryPhone() {
        val mine = BrinkSmartPlaylist("f1", "New Releases", newReleases.rules)
        val theirs = BrinkSmartPlaylist("0a", "New Releases", newReleases.rules)
        val other = BrinkSmartPlaylist("c3", "Long walks", BrinkSmartRules(minDurationSec = 3600))
        assertEquals(listOf(theirs, other), BrinkSmartPlaylistDefaults.withoutDuplicateDefaults(listOf(mine, theirs, other)) { false })
        // The saved order is kept; only the dropped copy leaves.
        assertEquals(listOf(other, theirs), BrinkSmartPlaylistDefaults.withoutDuplicateDefaults(listOf(other, theirs, mine)) { false })
        // The fixed template ID wins over older random IDs.
        val fixed = BrinkSmartPlaylist(newReleases.id, "New Releases", newReleases.rules)
        assertEquals(listOf(fixed), BrinkSmartPlaylistDefaults.withoutDuplicateDefaults(listOf(theirs, fixed)) { false })
    }

    @Test fun customisedOrReferencedPlaylistsAreNeverRemoved() {
        val default = BrinkSmartPlaylist("0a", "New Releases", newReleases.rules)
        val renamed = BrinkSmartPlaylist("0b", "My new releases", newReleases.rules)
        val edited = BrinkSmartPlaylist("0c", "New Releases", newReleases.rules.copy(releasedWithinDays = 7))
        assertNull(BrinkSmartPlaylistDefaults.withoutDuplicateDefaults(listOf(default, renamed, edited)) { false })
        // Two custom lists with identical non-default rules are the listener's own; leave them.
        val custom = BrinkSmartRules(minDurationSec = 60)
        assertNull(BrinkSmartPlaylistDefaults.withoutDuplicateDefaults(
            listOf(BrinkSmartPlaylist("1", "Mine", custom), BrinkSmartPlaylist("2", "Mine", custom))) { false })
        // A copy with a folder colour or auto-download keeps its place; the unreferenced one goes.
        val coloured = BrinkSmartPlaylist("ff", "New Releases", newReleases.rules)
        assertEquals(listOf(coloured), BrinkSmartPlaylistDefaults.withoutDuplicateDefaults(listOf(default, coloured)) { it == "ff" })
    }
}
