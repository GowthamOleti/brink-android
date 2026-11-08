package club.cred.brink

/** Immutable receipt captured with a particular main-thread timeline snapshot. */
internal data class PlaybackAutoQueueReceipt(val generation: String, val restoreEpoch: Long, val tokens: List<String>)

/** Main-thread applied-but-unacknowledged ownership. A failed write must not permit re-addition. */
internal class BrinkAppliedAutoQueueReceipts {
    private var generation: String? = null
    private var epoch = -1L
    private val pending = linkedSetOf<String>()
    fun align(generation: String, epoch: Long) {
        if (this.generation != generation || this.epoch != epoch) {
            pending.clear(); this.generation = generation; this.epoch = epoch
        }
    }
    fun applied(generation: String, epoch: Long, tokens: List<String>) {
        align(generation, epoch)
        require(tokens.distinct().size == tokens.size && tokens.all { it.isNotBlank() && it.length <= 100 })
        pending.addAll(tokens)
        check(pending.size <= BrinkAutoQueuePolicy.MAX_MAILBOX_COMMANDS)
    }
    fun capture(epoch: Long): PlaybackAutoQueueReceipt? {
        if (epoch != this.epoch) { pending.clear(); generation = null; this.epoch = epoch }
        return generation?.takeIf { pending.isNotEmpty() }?.let { PlaybackAutoQueueReceipt(it, epoch, pending.toList()) }
    }
    fun acknowledge(receipt: PlaybackAutoQueueReceipt) {
        if (receipt.generation == generation && receipt.restoreEpoch == epoch) pending.removeAll(receipt.tokens.toSet())
    }
}
