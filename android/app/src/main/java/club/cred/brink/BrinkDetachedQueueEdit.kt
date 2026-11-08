package club.cred.brink

/** Replay the user's operation against the latest durable queue, retaining concurrent automatic additions. */
internal sealed interface BrinkDetachedQueueEdit {
    data class Add(val ids: List<String>, val next: Boolean) : BrinkDetachedQueueEdit
    data class Remove(val ids: Set<String>) : BrinkDetachedQueueEdit
    data class Move(val id: String, val beforeId: String?) : BrinkDetachedQueueEdit

    fun apply(current: List<String>): List<String> = when (this) {
        is Add -> {
            val accepted = ids.distinct()
            val rest = current.filterNot { it in accepted }
            if (next) accepted + rest else rest + accepted
        }
        is Remove -> current.filterNot { it in ids }
        is Move -> {
            if (id !in current || beforeId == id) current
            else current.toMutableList().apply {
                remove(id)
                add(beforeId?.let(::indexOf)?.takeIf { it >= 0 } ?: size, id)
            }
        }
    }
}
