package club.cred.brink

/** Resolve a drag against the current pending queue; an auto-advanced/current item cannot move. */
internal object BrinkQueueOrder {
    fun move(queue: List<String>, id: String, targetIndex: Int): List<String> {
        val from = queue.indexOf(id)
        if (from < 0 || queue.size < 2) return queue
        val to = targetIndex.coerceIn(queue.indices)
        if (from == to) return queue
        return queue.toMutableList().apply { add(to, removeAt(from)) }
    }
}

/** Only retain the moved episode's neighbours, never a snapshot that could overwrite later edits. */
internal data class BrinkQueueDrop(
    val id: String, val playing: String, val epoch: Long,
    val previous: String?, val following: String?,
) {
    companion object {
        fun capture(id: String, playing: String, epoch: Long, pending: List<String>): BrinkQueueDrop? {
            val index = pending.indexOf(id)
            if (id == playing || index == 0) return null
            return BrinkQueueDrop(id, playing, epoch, pending.getOrNull(index - 1),
                if (index < 0) null else pending.getOrNull(index + 1))
        }
    }

    // -1 removes a newly inserted episode. Null means playback or another edit superseded the drop.
    fun undoIndex(current: String?, generation: Long, pending: List<String>): Int? {
        if (current != playing || generation != epoch || pending.firstOrNull() != id) return null
        if (previous == null) return -1
        val before = pending.indexOf(previous)
        if (before >= 0) return before // Moving the first item shifts its old neighbour one slot left.
        return following?.let { pending.indexOf(it) }?.takeIf { it > 0 }?.minus(1) ?: pending.lastIndex
    }
}
