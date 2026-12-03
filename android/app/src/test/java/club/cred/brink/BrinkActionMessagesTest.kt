package club.cred.brink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Action feedback counts what changed, in singular or plural, and never says "0 episodes updated". */
class BrinkActionMessagesTest {
    @Test fun countsReadNaturally() {
        assertEquals(BrinkNotice.plural(R.plurals.brink_msg_episodes_archived_5adcaf, 1), brinkEpisodeCount(1, R.plurals.brink_msg_episodes_archived_5adcaf))
        assertEquals(BrinkNotice(listOf(BrinkNotice.Plural(R.plurals.brink_msg_episodes_archived_5adcaf, 3, listOf(3)))),
            brinkEpisodeCount(3, R.plurals.brink_msg_episodes_archived_5adcaf))
        assertEquals(BrinkNotice.text(R.string.brink_msg_nothing_to_change_b0929a), brinkEpisodeCount(0, R.plurals.brink_msg_episodes_archived_5adcaf))
        assertEquals(BrinkNotice.text(R.string.brink_msg_every_episode_is_already_played_ff8704),
            brinkEpisodeCount(0, R.plurals.brink_msg_episodes_marked_as_played_af217e, none = R.string.brink_msg_every_episode_is_already_played_ff8704))
    }
    @Test fun countsInCodeUseTheSingularForOne() {
        assertEquals("1 episode", brinkCount(1, "episode"))
        assertEquals("0 episodes", brinkCount(0, "episode"))
        assertEquals("3 waiting episodes", brinkCount(3, "waiting episode"))
    }
    @Test fun bulkActionsSayWhatTheyDid() {
        assertEquals(BrinkNotice.text(R.string.brink_msg_none_of_these_were_archived_8c757a), brinkBulkSummary(BrinkBulkAction.Unarchive, 0))
        assertEquals(BrinkNotice.plural(R.plurals.brink_msg_episodes_removed_from_up_next_056f4b, 2), brinkBulkSummary(BrinkBulkAction.RemoveFromQueue, 2))
        assertEquals(BrinkNotice.plural(R.plurals.brink_msg_downloads_removed_999218, 1), brinkBulkSummary(BrinkBulkAction.RemoveDownloads, 1))
        assertEquals(BrinkNotice.text(R.string.brink_msg_none_of_these_had_a_download_to_remove_39536b), brinkBulkSummary(BrinkBulkAction.RemoveDownloads, 0))
        assertEquals(BrinkNotice.plural(R.plurals.brink_msg_episodes_marked_as_played_af217e, 4), brinkBulkSummary(BrinkBulkAction.MarkPlayed, 4))
    }
    @Test fun everyBulkActionHasItsOwnCountAndNothingChangedMessage() {
        val counted = BrinkBulkAction.entries.map { (brinkBulkSummary(it, 2).parts.single() as BrinkNotice.Plural).plural }
        assertEquals(counted.size, counted.toSet().size)
        BrinkBulkAction.entries.forEach { assertTrue(brinkBulkSummary(it, 0).parts.single() is BrinkNotice.Text) }
    }
    @Test fun optionalClausesJoinOnlyWhenPresent() {
        val done = BrinkNotice.plural(R.plurals.brink_msg_episodes_archived_5adcaf, 2)
        val skipped = BrinkNotice.plural(R.plurals.brink_msg_skipped_or_unavailable_6a59ba, 1)
        assertEquals(done, done + skipped.takeIf { false })
        assertEquals(done.parts + skipped.parts, (done + skipped).parts)
    }
}
