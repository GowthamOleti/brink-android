package club.cred.brink

/**
 * The rows a page last showed, so its first frame on the next visit is not empty. Pages read their rows off
 * disk when composed; starting from nothing flashed skeletons and threw away the saved scroll position
 * (an empty list cannot restore it), so opening an episode and pressing Back put the page at the top.
 *
 * Bounded to a handful of pages of episode previews and small per-show facts, never rich bodies. Keys include the restore epoch,
 * so a restored backup never shows the previous library.
 */
internal object BrinkPageMemory {
    private val pages = android.util.LruCache<String, Any>(24)

    fun key(page: String): String = "${BrinkStorage.restoreEpoch()}|$page"

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> get(key: String): T? = pages.get(key) as? T

    fun <T> remember(key: String, value: T): T {
        if (value != null) pages.put(key, value)
        return value
    }

    fun clear() { pages.evictAll(); BrinkShowPageMemory.clear() }

    /** Called from the Inbox's memory callbacks: drop everything once the system is short of memory. */
    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) clear()
    }
}
