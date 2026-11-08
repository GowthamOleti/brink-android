package club.cred.brink

/** Presentation windows never discard cached episodes or start publisher requests. */
internal object BrinkEpisodePaging {
    const val PAGE_SIZE = 40
    fun next(visible: Int, total: Int): Int = (visible.toLong().coerceAtLeast(0) + PAGE_SIZE).coerceAtMost(total.coerceAtLeast(0).toLong()).toInt()
    fun nearEnd(lastVisible: Int, renderedCount: Int): Boolean = renderedCount > 0 && lastVisible >= (renderedCount - 6).coerceAtLeast(0)
}
