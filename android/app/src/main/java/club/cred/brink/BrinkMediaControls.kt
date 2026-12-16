package club.cred.brink

/** Pocket Casts media notification/Android Auto custom actions; the first entries get the visible slots. */
enum class BrinkMediaAction(val label: String) {
    Speed("Playback speed"), MarkPlayed("Mark as played"), NextEpisode("Next episode"), Archive("Archive"), Like("Like");
    companion object { val defaultOrder: List<BrinkMediaAction> = entries.toList() }
}

/** Player shelf shortcuts. Order is user-chosen; entries absent from the saved list live under More. */
enum class BrinkShelfItem(val label: String) {
    Like("Like"), Bookmark("Bookmark"), Transcript("Transcript"), Chapters("Chapters"), UpNext("Up Next"),
    Notes("Notes"), Download("Download"), Share("Share"), Show("Go to show"), MarkPlayed("Mark as played"),
    // iPhone player More (12-15): appended so saved orders keep their meaning; new entries start under More.
    Playlist("Add to playlist"), Website("Website");
    companion object {
        val defaultOrder: List<BrinkShelfItem> = listOf(Like, Bookmark, Transcript, Chapters, UpNext, Notes, Download)
    }
}

/** Actions on new-episode notifications; Android shows at most three. */
enum class BrinkNewEpisodeAction(val label: String) {
    Play("Play"), PlayNext("Play next"), PlayLast("Play last"), Archive("Archive"), Download("Download");
    companion object {
        const val MAX = 3
        val defaultSelection: List<BrinkNewEpisodeAction> = listOf(Play, PlayNext, Download)
    }
}

/** Ordered enum lists persist as comma-separated names. Device reads are lenient; backups are strict. */
internal object BrinkOrderedChoices {
    fun <E : Enum<E>> encode(values: List<E>): String = values.joinToString(",") { it.name }
    inline fun <reified E : Enum<E>> decode(raw: String?, fallback: List<E>): List<E> {
        if (raw == null) return fallback
        if (raw.isEmpty()) return emptyList()
        return raw.split(',').mapNotNull { name -> enumValues<E>().firstOrNull { it.name == name } }.distinct()
    }
    inline fun <reified E : Enum<E>> strict(names: List<String>): List<E> {
        val values = names.map { name -> enumValues<E>().firstOrNull { it.name == name } ?: throw IllegalArgumentException("Unknown choice $name") }
        require(values.distinct().size == values.size) { "Duplicate choice" }
        return values
    }
    /** Move one entry by [delta] positions, clamped; used by accessible up/down reorder buttons. */
    fun <E> move(values: List<E>, value: E, delta: Int): List<E> {
        val from = values.indexOf(value)
        if (from < 0) return values
        val to = (from + delta).coerceIn(0, values.lastIndex)
        if (to == from) return values
        return values.toMutableList().apply { add(to, removeAt(from)) }
    }
}

internal enum class BrinkMediaSlot { Back, Forward, Overflow }
internal data class BrinkMediaButtonSpec(val slot: BrinkMediaSlot, val action: BrinkMediaAction?, val skip: Boolean = false)

internal object BrinkMediaButtonPolicy {
    /**
     * Back/forward slots carry skip buttons, or previous plus Next episode when the listener prefers
     * track-style buttons. Custom actions follow in the listener's order; Archive and Next episode need
     * a queued episode, because the current episode is never archived in place.
     */
    fun layout(settings: BrinkPlaybackSettings, hasNext: Boolean): List<BrinkMediaButtonSpec> = buildList {
        if (settings.skipButtonsInNotification) {
            add(BrinkMediaButtonSpec(BrinkMediaSlot.Back, null, skip = true))
            add(BrinkMediaButtonSpec(BrinkMediaSlot.Forward, null, skip = true))
        } else {
            add(BrinkMediaButtonSpec(BrinkMediaSlot.Back, null))
            if (hasNext) add(BrinkMediaButtonSpec(BrinkMediaSlot.Forward, BrinkMediaAction.NextEpisode))
        }
        if (settings.mediaActionsVisible) settings.mediaActions.forEach { action ->
            if (!hasNext && (action == BrinkMediaAction.Archive || action == BrinkMediaAction.NextEpisode)) return@forEach
            if (!settings.skipButtonsInNotification && action == BrinkMediaAction.NextEpisode) return@forEach
            add(BrinkMediaButtonSpec(BrinkMediaSlot.Overflow, action))
        }
    }
    private val speeds = listOf(1f, 1.2f, 1.5f, 1.8f, 2f)
    /** Notification speed button cycles 1 → 1.2 → 1.5 → 1.8 → 2 → 1×; custom speeds step to the next preset. */
    fun nextSpeed(current: Float): Float = speeds.firstOrNull { it > current + .01f } ?: 1f
}
