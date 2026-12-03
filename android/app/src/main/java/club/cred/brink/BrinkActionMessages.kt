package club.cred.brink

import androidx.annotation.PluralsRes
import androidx.annotation.StringRes

/** "1 episode archived", "3 episodes archived", or [none] when nothing changed (not "0 episodes updated"). */
internal fun brinkEpisodeCount(count: Int, @PluralsRes changed: Int, @StringRes none: Int = R.string.brink_msg_nothing_to_change_b0929a): BrinkNotice =
    if (count <= 0) BrinkNotice.text(none) else BrinkNotice.plural(changed, count)

/** Bulk actions report what each one did, counting only the episodes it changed. */
internal fun brinkBulkSummary(action: BrinkBulkAction, count: Int): BrinkNotice = when (action) {
    BrinkBulkAction.Archive -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_archived_5adcaf)
    BrinkBulkAction.Unarchive -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_unarchived_887c5d, none = R.string.brink_msg_none_of_these_were_archived_8c757a)
    BrinkBulkAction.PlayNext -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_playing_next_0b2a36)
    BrinkBulkAction.PlayLast -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_added_to_up_next_604ed3)
    BrinkBulkAction.RemoveFromQueue -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_removed_from_up_next_056f4b, none = R.string.brink_msg_none_of_these_were_in_up_next_35de40)
    BrinkBulkAction.MarkPlayed -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_marked_as_played_af217e, none = R.string.brink_msg_these_were_already_played_de8420)
    BrinkBulkAction.MarkUnplayed -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_marked_unplayed_36f2b0, none = R.string.brink_msg_none_of_these_were_played_aa3656)
    BrinkBulkAction.Like -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_liked_a2d6c5, none = R.string.brink_msg_these_were_already_liked_91b8e4)
    BrinkBulkAction.Unlike -> brinkEpisodeCount(count, R.plurals.brink_msg_episodes_unliked_612f55, none = R.string.brink_msg_none_of_these_were_liked_b6e44f)
    BrinkBulkAction.Download -> brinkEpisodeCount(count, R.plurals.brink_msg_downloads_added_b4f733, none = R.string.brink_msg_these_were_already_downloaded_56f310)
    BrinkBulkAction.RemoveDownloads -> brinkEpisodeCount(count, R.plurals.brink_msg_downloads_removed_999218, none = R.string.brink_msg_none_of_these_had_a_download_to_remove_39536b)
}

/** "1 episode", "3 episodes": English copy written in code, which said "1 episodes". */
internal fun brinkCount(count: Int, one: String, many: String = one + "s"): String = "$count ${if (count == 1) one else many}"
