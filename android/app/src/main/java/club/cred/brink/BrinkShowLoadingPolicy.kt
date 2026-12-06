package club.cred.brink

/** Freshness records successful fetches, including valid empty feeds—not the presence of rows. */
internal object BrinkShowLoadingPolicy {
    /** Cancellation means the page was left, not that the publisher returned an empty feed. */
    @androidx.annotation.StringRes
    fun failureMessage(failure: Throwable): Int? = when (failure) {
        is kotlinx.coroutines.CancellationException -> null
        is java.io.IOException -> R.string.brink_ui2_show_connect_failed
        else -> R.string.brink_ui2_show_feed_failed
    }

    /** "Updated 1 of 4 shows · 2 already refreshing · Retry unavailable shows", resolved when shown. */
    fun refreshSummary(total: Int, updated: Int, alreadyLoading: Int, withoutFeed: Int): BrinkNotice {
        if (total == 0) return BrinkNotice.text(R.string.brink_msg_follow_shows_to_build_your_feed_f59dce)
        if (updated == total) return BrinkNotice.text(R.string.brink_msg_your_shows_are_up_to_date_e308cb)
        val failed = (total - updated - alreadyLoading - withoutFeed).coerceAtLeast(0)
        return BrinkNotice.plural(R.plurals.brink_msg_updated_of_shows_9571b8, total, updated, total) +
            BrinkNotice.plural(R.plurals.brink_msg_already_refreshing_38aeb4, alreadyLoading).takeIf { alreadyLoading > 0 } +
            BrinkNotice.plural(R.plurals.brink_msg_have_no_publisher_feed_8523c7, withoutFeed).takeIf { withoutFeed > 0 } +
            BrinkNotice.text(R.string.brink_msg_retry_unavailable_shows_4d0fb5).takeIf { failed > 0 }
    }

    fun shouldFetch(feedUrl: String, lastSuccessMs: Long?, nowMs: Long): Boolean =
        feedUrl.isNotBlank() && (lastSuccessMs == null || nowMs - lastSuccessMs >= 120_000)

    /** Directory identities never replace a saved feed's stable library/resume identity. */
    fun resolveSelection(id: String, catalog: List<Show>, search: List<Show>, discoveries: List<Show>, directoryShow: Show? = null,
        followed: Set<String> = emptySet()): Show? {
        val candidate = catalog.find { it.id == id } ?: directoryShow?.takeIf { it.id == id }
            ?: search.find { it.id == id } ?: discoveries.find { it.id == id } ?: return null
        // A directory row for a saved feed spelled differently (http, a trailing slash) opens the saved show rather
        // than saving a second copy that a follow would then add to the library again.
        return catalog.find { it.id == candidate.id }
            ?: candidate.feedUrl.takeIf { it.isNotBlank() }?.let { BrinkFeedIdentity.find(catalog, it, followed) } ?: candidate
    }

    /**
     * Keep the previous instance of every show whose header decoded unchanged, and the previous list
     * when nothing changed. A refresh re-decodes every header; fresh instances defeat skipping in each
     * show-backed row, so one show's update would otherwise recompose the whole library mid-scroll.
     */
    fun reuseUnchanged(previous: List<Show>, next: List<Show>): List<Show> {
        if (previous === next || previous.isEmpty()) return next
        val byId = HashMap<String, Show>(previous.size * 2)
        for (show in previous) byId[show.id] = show
        var changed = previous.size != next.size
        val merged = next.mapIndexed { index, show ->
            val kept = byId[show.id]?.takeIf { it == show } ?: show
            if (!changed && previous[index] !== kept) changed = true
            kept
        }
        return if (changed) merged else previous
    }

    /** A new directory selection can arrive while an older feed finishes its disk commit. */
    fun preserveNewSelections(committed: List<Show>, visible: List<Show>): List<Show> {
        val committedIds = committed.mapTo(HashSet()) { it.id }
        return committed + visible.filter { it.id !in committedIds }
    }
}
