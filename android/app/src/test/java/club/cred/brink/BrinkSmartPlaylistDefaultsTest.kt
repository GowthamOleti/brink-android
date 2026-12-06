package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BrinkSmartPlaylistDefaultsTest {
    private val newReleases = BrinkSmartPlaylistDefaults.Template.NewReleases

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
