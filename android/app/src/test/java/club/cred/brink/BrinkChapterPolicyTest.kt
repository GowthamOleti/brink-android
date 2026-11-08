package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkChapterPolicyTest {
    private val chapters = listOf(Chapter(0, "Opening"), Chapter(60_000, "Main discussion"), Chapter(180_000, "Closing"))
    @Test fun exactBoundarySelectsNewChapterAndArrowsSeekActualNeighbours() {
        val timeline = BrinkChapterTimeline(chapters, 240_000)
        val before = timeline.at(59_999)
        assertEquals("Opening", before.current?.title); assertNull(before.previous)
        assertEquals(60_000L, before.next?.startMs)
        val boundary = timeline.at(60_000)
        assertEquals("Main discussion", boundary.current?.title)
        assertEquals(0L, boundary.previous?.startMs); assertEquals(180_000L, boundary.next?.startMs)
        assertEquals(0f, boundary.elapsed, 0f); assertEquals(1f, boundary.remaining, 0f)
    }
    @Test fun chapterElapsedAndRemainingUseChapterRatherThanWholeEpisodeDuration() {
        val middle = BrinkChapterTimeline(chapters, 240_000).at(120_000)
        assertEquals(.5f, middle.elapsed, .0001f); assertEquals(.5f, middle.remaining, .0001f)
    }
    @Test fun finalChapterClampsAtDurationAndHasNoNextAction() {
        val end = BrinkChapterTimeline(chapters, 240_000).at(Long.MAX_VALUE)
        assertEquals("Closing", end.current?.title); assertNull(end.next)
        assertEquals(1f, end.elapsed, 0f); assertEquals(0f, end.remaining, 0f)
        assertEquals(60_000L, end.previous?.startMs)
    }
    @Test fun beforeFirstMarkerKeepsNextActionPointingAtTheFirstRealChapter() {
        val before = BrinkChapterTimeline(listOf(Chapter(10_000, "First"), Chapter(20_000, "Second")), 30_000).at(5_000)
        assertNull(before.current); assertNull(before.previous); assertEquals(10_000L, before.next?.startMs)
        assertEquals(.5f, before.elapsed, .0001f)
    }
    @Test fun unknownFinalDurationNeverInventsAProgressPercentage() {
        val last = BrinkChapterTimeline(chapters, 0).at(200_000)
        assertEquals("Closing", last.current?.title); assertFalse(last.hasKnownDuration)
        assertEquals(0f, last.elapsed, 0f); assertEquals(0f, last.remaining, 0f)
        assertNull(last.next); assertEquals(60_000L, last.previous?.startMs)
    }
    @Test fun markersAreSortedDeduplicatedAndExcludedOutsideTheKnownEpisode() {
        val timeline = BrinkChapterTimeline(listOf(Chapter(120_000, "End marker"), Chapter(-1, "Bad"),
            Chapter(60_000, "Second"), Chapter(0, "First"), Chapter(60_000, "Duplicate")), 120_000)
        assertEquals(listOf("First", "Second"), timeline.chapters.map { it.title })
        assertEquals("First", timeline.at(-99).current?.title)
    }
    @Test fun emptyTimelineHasNoNavigationOrFakeProgress() {
        val empty = BrinkChapterTimeline(emptyList(), 0).at(40_000)
        assertNull(empty.current); assertNull(empty.previous); assertNull(empty.next)
        assertFalse(empty.hasKnownDuration); assertEquals(0f, empty.elapsed, 0f)
        assertFalse(BrinkChapterTimeline(emptyList(), 120_000).at(40_000).hasKnownDuration)
    }
}
