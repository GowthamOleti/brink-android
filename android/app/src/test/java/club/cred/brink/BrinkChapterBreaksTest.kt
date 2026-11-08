package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkChapterBreaksTest {
    @Test fun boundariesUseSortedUniqueInteriorTimestamps() {
        val source = listOf(Chapter(500, "B"), Chapter(0, "Start"), Chapter(500, "Duplicate"),
            Chapter(-1, "Invalid"), Chapter(1000, "End"), Chapter(2000, "Outside"), Chapter(250, "A"))
        assertEquals(listOf(.25f, .5f), brinkChapterBreaks(source, 1000))
    }
    @Test fun unknownDurationDoesNotInventPositions() {
        assertTrue(brinkChapterBreaks(listOf(Chapter(500, "A")), 0).isEmpty())
    }
}
