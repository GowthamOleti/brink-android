package club.cred.brink

/** Resolve the complete saved ID queue; unavailable records must never silently shrink playback. */
internal object BrinkDetachedPlaybackPlan {
    fun <T : Any> pending(ids: List<String>, selectedId: String, resolve: (String) -> T?, checkActive: () -> Unit): List<T> {
        val result = ArrayList<T>(ids.size)
        for (id in ids) {
            checkActive()
            if (id == selectedId) continue
            result += requireNotNull(resolve(id)) { "An Up Next episode is unavailable. Remove it before starting playback." }
        }
        return result
    }
}
