package club.cred.brink

import org.junit.Assert.*
import org.junit.Test

class BrinkHeadphoneControlPolicyTest {
    @Test fun configuredTimeSkipsClampToTheAvailableTimeline() {
        assertEquals(0L, BrinkHeadphoneControlPolicy.seekTarget(BrinkHeadphoneAction.SkipBack, 5_000, 60_000, 15, 45))
        assertEquals(60_000L, BrinkHeadphoneControlPolicy.seekTarget(BrinkHeadphoneAction.SkipForward, 30_000, 60_000, 15, 45))
        assertEquals(75_000L, BrinkHeadphoneControlPolicy.seekTarget(BrinkHeadphoneAction.SkipForward, 30_000, -1, 15, 45))
    }
    @Test fun bookmarkActionNeverProducesASeekOrOverflow() {
        assertNull(BrinkHeadphoneControlPolicy.seekTarget(BrinkHeadphoneAction.AddBookmark, 15_000, 60_000, 30, 30))
        assertEquals(Long.MAX_VALUE, BrinkHeadphoneControlPolicy.seekTarget(BrinkHeadphoneAction.SkipForward, Long.MAX_VALUE - 1, -1, 30, 30))
        assertEquals(0L, BrinkHeadphoneControlPolicy.seekTarget(BrinkHeadphoneAction.SkipBack, -1, -1, 30, 30))
    }
}
