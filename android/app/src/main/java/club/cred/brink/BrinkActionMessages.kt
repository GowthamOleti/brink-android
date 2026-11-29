package club.cred.brink

/** "1 episode archived", "3 episodes archived", or [none] when nothing changed (not "0 episodes updated"). */
internal fun brinkEpisodeCount(count: Int, verb: String, none: String = "Nothing to change"): String = when {
    count <= 0 -> none
    count == 1 -> "1 episode $verb"
    else -> "$count episodes $verb"
}

/** Bulk actions report what each one did, counting only the episodes it changed. */
internal fun brinkBulkSummary(action: BrinkBulkAction, count: Int): String = when (action) {
    BrinkBulkAction.Archive -> brinkEpisodeCount(count, "archived")
    BrinkBulkAction.Unarchive -> brinkEpisodeCount(count, "unarchived", none = "None of these were archived")
    BrinkBulkAction.PlayNext -> brinkEpisodeCount(count, "playing next")
    BrinkBulkAction.PlayLast -> brinkEpisodeCount(count, "added to Up Next")
    BrinkBulkAction.RemoveFromQueue -> brinkEpisodeCount(count, "removed from Up Next", none = "None of these were in Up Next")
    BrinkBulkAction.MarkPlayed -> brinkEpisodeCount(count, "marked as played", none = "These were already played")
    BrinkBulkAction.MarkUnplayed -> brinkEpisodeCount(count, "marked unplayed", none = "None of these were played")
    BrinkBulkAction.Like -> brinkEpisodeCount(count, "liked", none = "These were already liked")
    BrinkBulkAction.Unlike -> brinkEpisodeCount(count, "unliked", none = "None of these were liked")
    BrinkBulkAction.Download -> when {
        count <= 0 -> "These were already downloaded"
        count == 1 -> "1 download added"
        else -> "$count downloads added"
    }
    BrinkBulkAction.RemoveDownloads -> when {
        count <= 0 -> "None of these had a download to remove"
        count == 1 -> "1 download removed"
        else -> "$count downloads removed"
    }
}

/** "1 episode", "3 episodes": English copy written in code, which said "1 episodes". */
internal fun brinkCount(count: Int, one: String, many: String = one + "s"): String = "$count ${if (count == 1) one else many}"
