package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Test

/** Action feedback counts what changed, in singular or plural, and never says "0 episodes updated". */
class BrinkActionMessagesTest {
    @Test fun countsReadNaturally() {
        assertEquals("1 episode archived", brinkEpisodeCount(1, "archived"))
        assertEquals("3 episodes archived", brinkEpisodeCount(3, "archived"))
        assertEquals("Nothing to change", brinkEpisodeCount(0, "archived"))
        assertEquals("Every episode is already played", brinkEpisodeCount(0, "marked as played", none = "Every episode is already played"))
    }
    @Test fun countsInCodeUseTheSingularForOne() {
        assertEquals("1 episode", brinkCount(1, "episode"))
        assertEquals("0 episodes", brinkCount(0, "episode"))
        assertEquals("3 waiting episodes", brinkCount(3, "waiting episode"))
    }
    @Test fun bulkActionsSayWhatTheyDid() {
        assertEquals("None of these were archived", brinkBulkSummary(BrinkBulkAction.Unarchive, 0))
        assertEquals("2 episodes removed from Up Next", brinkBulkSummary(BrinkBulkAction.RemoveFromQueue, 2))
        assertEquals("1 download removed", brinkBulkSummary(BrinkBulkAction.RemoveDownloads, 1))
        assertEquals("None of these had a download to remove", brinkBulkSummary(BrinkBulkAction.RemoveDownloads, 0))
        assertEquals("4 episodes marked as played", brinkBulkSummary(BrinkBulkAction.MarkPlayed, 4))
    }
}
