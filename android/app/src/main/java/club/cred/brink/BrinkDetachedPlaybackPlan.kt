package club.cred.brink

/** Resolve the complete saved ID queue; unavailable records must never silently shrink playback. */
internal object BrinkDetachedPlaybackPlan {
    fun <T : Any> pending(ids: List<String>, selectedId: String, resolve: (String) -> T?, checkActive: () -> Unit): List<T> {
        val result = ArrayList<T>(ids.size)
        for (id in ids) {
            checkActive()
            if (id == selectedId) continue
            result += resolve(id) ?: throw BrinkUserArgumentFailure(R.string.brink_ui2_up_next_episode_unavailable)
        }
        return result
    }
}
