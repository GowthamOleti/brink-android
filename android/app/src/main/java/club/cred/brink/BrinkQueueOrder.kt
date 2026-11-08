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
