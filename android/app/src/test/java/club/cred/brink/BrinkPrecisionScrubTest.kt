package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkPrecisionScrubTest {
    private val markers = BrinkChapterScrub(BrinkChapterTimeline(listOf(Chapter(500001L, "Middle")), 1000000L), 400, 4f)
    private val empty = BrinkChapterScrub(BrinkChapterTimeline(emptyList(), 7200000L), 400, 4f)

    @Test fun sensitivityIsContinuousSymmetricAndBounded() {
        assertEquals(1f, brinkScrubRate(24f), 0f)
        assertEquals(.5f, brinkScrubRate(60f), .00001f)
        assertEquals(.25f, brinkScrubRate(-96f), .00001f)
        assertEquals(1f / 32, brinkScrubRate(204f), .00001f)
        assertEquals(1f / 32, brinkScrubRate(-900f), .00001f)
        for (i in 1..240) assertTrue(brinkScrubRate(i.toFloat()) <= brinkScrubRate(i - 1f))
    }

    @Test fun sensitivityChangesOnlyAffectFutureHorizontalMovement() {
        val drag = BrinkPrecisionScrub(.2f, empty)
        drag.move(.2f, 0f)
        drag.move(0f, -96f)
        assertEquals(.4f, drag.fraction, .00001f)
        drag.move(.2f, -96f)
        assertEquals(.45f, drag.fraction, .00001f)
        drag.move(0f, 0f)
        assertEquals(.45f, drag.fraction, .00001f)
        drag.move(-.1f, 0f)
        assertEquals(.35f, drag.fraction, .00001f)
    }

    @Test fun verticalMotionDoesNotDislodgeAMagnetOrLeaveItSticky() {
        val drag = BrinkPrecisionScrub(.45f, markers)
        drag.move(.044f, 0f)
        assertEquals(500001L, drag.held)
        drag.move(0f, -220f)
        assertEquals(500001L, drag.held)
        assertEquals(.500001f, drag.fraction, .0000001f)
        drag.move(-.012f, -220f)
        assertNull(drag.held)
        assertTrue(drag.fraction in 0.499f..0.4999f)
    }

    @Test fun fineMovementCanSnapFromEitherSideAndSeekNearTheMarker() {
        for (direction in listOf(-1f, 1f)) {
            val drag = BrinkPrecisionScrub(.500001f - direction * .001f, markers)
            drag.move(direction * .008f, 204f)
            assertNull(drag.held)
            drag.move(direction * .02f, 204f)
            assertEquals(500001L, drag.held)
        }
    }

    @Test fun reversingAtAnEndpointMovesImmediately() {
        val drag = BrinkPrecisionScrub(.98f, empty)
        drag.move(.2f, 0f)
        assertEquals(1f, drag.fraction, 0f)
        drag.move(-.032f, 204f)
        assertEquals(.999f, drag.fraction, .00001f)
        drag.move(-1f, 0f)
        assertEquals(0f, drag.fraction, 0f)
    }
}
