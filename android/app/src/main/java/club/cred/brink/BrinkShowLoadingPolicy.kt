package club.cred.brink

/** Freshness records successful fetches, including valid empty feeds—not the presence of rows. */
internal object BrinkShowLoadingPolicy {
    /** Cancellation means the page was left, not that the publisher returned an empty feed. */
    fun failureMessage(failure: Throwable): String? = when (failure) {
        is kotlinx.coroutines.CancellationException -> null
        is java.io.IOException -> "This show could not connect to its publisher. Check your connection and retry."
        else -> "This show's feed could not load. Try refreshing again."
    }

    fun refreshSummary(total: Int, updated: Int, alreadyLoading: Int, withoutFeed: Int): String {
        if (total == 0) return "Follow shows to build your feed"
        if (updated == total) return "Your shows are up to date"
        val failed = (total - updated - alreadyLoading - withoutFeed).coerceAtLeast(0)
        return buildList {
            add("Updated $updated of $total shows.")
            if (alreadyLoading > 0) add("$alreadyLoading already refreshing.")
            if (withoutFeed > 0) add(if (withoutFeed == 1) "1 has no publisher feed." else "$withoutFeed have no publisher feed.")
            if (failed > 0) add("Retry unavailable shows.")
        }.joinToString(" ")
    }

    fun shouldFetch(feedUrl: String, lastSuccessMs: Long?, nowMs: Long): Boolean =
        feedUrl.isNotBlank() && (lastSuccessMs == null || nowMs - lastSuccessMs >= 120_000)

    /** Directory identities never replace a saved feed's stable library/resume identity. */
    fun resolveSelection(id: String, catalog: List<Show>, search: List<Show>, discoveries: List<Show>, directoryShow: Show? = null): Show? {
        val candidate = catalog.find { it.id == id } ?: directoryShow?.takeIf { it.id == id }
            ?: search.find { it.id == id } ?: discoveries.find { it.id == id } ?: return null
        return catalog.find { it.id == candidate.id || (candidate.feedUrl.isNotBlank() && it.feedUrl == candidate.feedUrl) } ?: candidate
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
