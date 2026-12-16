package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkShowFilterTest {
    @Test fun filterKeysStayTheQueryIdsInPillOrder() {
        // The pills now show translated labels; the query, page memory and selection keys must not change.
        assertEquals(listOf("Episodes", "All episodes", "In progress", "Liked", "Completed", "Archived"), BrinkShowFilter.entries.map { it.key })
        for (filter in BrinkShowFilter.entries) {
            assertEquals(filter.key, BrinkShowEpisodeQuery(filter.key, BrinkShowDisplaySettings(), "test").filter)
        }
        assertEquals(BrinkShowFilter.entries.size, BrinkShowFilter.entries.map { it.label }.toSet().size)
    }
}
