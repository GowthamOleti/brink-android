package club.cred.brink

import club.cred.brink.thirdparty.PocketCastsSelectionPolicy
import org.junit.Assert.*
import org.junit.Test

class BrinkBulkSelectionTest {
    @Test fun orderedSelectionDeduplicatesAndReselectionMovesToTheEnd() {
        val selected = PocketCastsSelectionPolicy.add(listOf("second"), sequenceOf("first", "second", "third", ""))
        assertEquals(listOf("second", "first", "third"), selected)
        assertEquals(listOf("second", "third"), PocketCastsSelectionPolicy.toggle(selected, "first"))
        assertEquals(listOf("second", "third", "first"), PocketCastsSelectionPolicy.toggle(listOf("second", "third"), "first"))
    }

    @Test fun selectShownStopsReadingAtTheBatchLimitAndKeepsEarlierChoices() {
        var visited = 0
        val candidates = generateSequence(0) { it + 1 }.map { visited++; "episode-$it" }
        val selected = PocketCastsSelectionPolicy.add(listOf("earlier"), candidates)
        assertEquals(100, selected.size)
        assertEquals("earlier", selected.first())
        assertEquals(99, visited)
        assertEquals(selected, PocketCastsSelectionPolicy.add(selected, sequenceOf("later")))
    }

    @Test fun pruningChangedFiltersRetainsOnlyVisibleScopeWithoutReordering() {
        assertEquals(listOf("third", "first"), PocketCastsSelectionPolicy.retain(listOf("third", "second", "first"), setOf("first", "third")))
        assertTrue(PocketCastsSelectionPolicy.retain(listOf("missing"), emptySet()).isEmpty())
    }

    @Test fun closingSelectionDropsItsIdsAndStartingAnotherScopeDoesNotReuseThem() {
        val selection = BrinkEpisodeSelection()
        selection.start("first"); selection.toggle("second")
        assertTrue(selection.active)
        assertEquals(listOf("first", "second"), selection.ids)
        selection.clear()
        assertFalse(selection.active); assertTrue(selection.ids.isEmpty())
        selection.start("new")
        assertEquals(listOf("new"), selection.ids)
    }
}
