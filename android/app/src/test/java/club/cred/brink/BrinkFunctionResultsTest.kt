package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

class BrinkFunctionResultsTest {
    private fun episode(id: String) = BrinkFunctionEpisode(id, "Release", "Show", "", 120)

    @Test fun latestSearchResumesAfterLastMatchAndSkipsLocalFiles() {
        val ids = listOf("local-files", "a", "b", "c", "d")
        val first = assistantLatestPage(ids, 0, 2) { if (it == "b") null else episode(it) }
        assertEquals(listOf(episode("a"), episode("c")), first.episodes)
        assertEquals(4, first.nextOffset)
        assertEquals(BrinkFunctionSearchPage(listOf(episode("d")), 0),
            assistantLatestPage(ids, first.nextOffset, 2, ::episode))
    }

    @Test fun sparseSearchBoundsWorkAndHandlesStaleOffsets() {
        val ids = List(100) { it.toString() }
        var calls = 0
        assertEquals(BrinkFunctionSearchPage(emptyList(), 64),
            assistantLatestPage(ids, 0, 10) { calls++; null })
        assertEquals(64, calls)
        assertEquals(BrinkFunctionSearchPage(emptyList(), 0),
            assistantLatestPage(ids, Int.MAX_VALUE, 10, ::episode))
    }

    @Test fun timersRoundUpAndIgnoreInactiveFields() {
        val timer = BrinkSleepTimerState(BrinkSleepMode.Time, deadlineMs = 2001, remainingCount = 3)
        assertEquals(BrinkFunctionTimer("Time", 2, 0), timer.functionTimer(1000))
        assertEquals(BrinkFunctionTimer("Time", 1, 0), timer.functionTimer(1001))
        assertEquals(BrinkFunctionTimer("Time", 0, 0), timer.functionTimer(3000))
        for (mode in listOf(BrinkSleepMode.Episodes, BrinkSleepMode.Chapters)) {
            assertEquals(BrinkFunctionTimer(mode.name, 0, 3), timer.copy(mode = mode).functionTimer(1000))
        }
        assertEquals(BrinkFunctionTimer("Off", 0, 0), timer.copy(mode = BrinkSleepMode.Off).functionTimer(1000))
    }
}
