package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkChapterScrubTest {
    private val chapters = listOf(Chapter(0, "Start"), Chapter(500001, "Middle"),
        Chapter(500500, "Too close"), Chapter(900000, "End"))
    private val timeline = BrinkChapterTimeline(chapters, 1000000)
    private val scrub = BrinkChapterScrub(timeline, 400, 4f)

    @Test fun magneticBreaksMatchVisibleGapsAndRetainExactTime() {
        assertEquals(listOf(.500001f, .9f), scrub.breaks)
        assertEquals(500001L, scrub.magnet(.493f, null))
        assertEquals(500001L, scrub.magnet(.507f, null))
        assertEquals("Middle", timeline.at(scrub.magnet(.501f, null)!!).current?.title)
    }

    @Test fun holdsAgainstSmallReversalsButReleasesForFreeSeeking() {
        assertNull(scrub.magnet(.513f, null))
        assertEquals(500001L, scrub.magnet(.513f, 500001L))
        assertNull(scrub.magnet(.52f, 500001L))
        assertEquals(900000L, scrub.magnet(.905f, 500001L))
        assertNull(scrub.magnet(0f, null))
        assertNull(scrub.magnet(1f, null))
    }

    @Test fun noSnapsBeforeMeasurementOrWithUnknownDuration() {
        assertNull(BrinkChapterScrub(timeline, 0, 4f).magnet(.5f, null))
        assertNull(BrinkChapterScrub(BrinkChapterTimeline(chapters, 0), 400, 4f).magnet(.5f, null))
        assertNull(BrinkChapterScrub(BrinkChapterTimeline(emptyList(), 10), 400, 4f).magnet(.5f, null))
    }
}
