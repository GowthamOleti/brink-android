package club.cred.brink

/**
 * Automatic additions are opt-in. By default a cap never truncates an existing/manual queue; the
 * explicit "Only add to top" choice lets Play-next releases displace the last queued episode, as upstream.
 */
internal enum class BrinkAutoQueueMode { Off, Next, Last }
internal enum class BrinkAutoQueueLimitBehaviour { StopAdding, OnlyAddToTop }
internal data class BrinkAutoQueueSettings(val limit: Int = 100, val limitBehaviour: BrinkAutoQueueLimitBehaviour = BrinkAutoQueueLimitBehaviour.StopAdding) {
    fun validated(): BrinkAutoQueueSettings = apply { require(limit in 1..500) { "Automatic queue limit must be between 1 and 500" } }
}
internal data class BrinkAutoQueueCommand(
    val token: String, val generation: String, val sequence: Long, val showId: String,
    val episodeId: String, val mode: BrinkAutoQueueMode, val acceptedAt: Long,
) {
    fun validated(): BrinkAutoQueueCommand = apply {
        require(token.isNotBlank() && token.length <= 100 && generation.isNotBlank() && generation.length <= 100)
        require(sequence > 0 && acceptedAt >= 0 && mode != BrinkAutoQueueMode.Off)
        require(showId.isNotBlank() && showId.length <= 4096 && episodeId.isNotBlank() && episodeId.length <= 4096)
    }
}
internal data class BrinkAutoQueueBatch(val generation: String, val revision: Long, val commands: List<BrinkAutoQueueCommand>) {
    fun validated(): BrinkAutoQueueBatch = apply {
        require(generation.isNotBlank() && generation.length <= 100 && revision >= 0 && commands.size <= BrinkAutoQueuePolicy.MAX_BATCH)
        commands.forEach { require(it.validated().generation == generation) { "Queue command belongs to an older library" } }
    }
}
internal data class BrinkAutoQueueMerge(
    val pendingIds: List<String>, val handledTokens: List<String>, val addedIds: List<String>, val nextAnchorId: String? = null,
    /** Existing queue rows displaced by "Only add to top"; always empty for Stop adding. */
    val removedIds: List<String> = emptyList(),
)
internal data class BrinkAutoQueueLedger(val watermark: Long, val seen: List<String>, val saturated: Boolean = false) {
    fun validated(): BrinkAutoQueueLedger = apply {
        require(watermark >= 0 && seen.size <= BrinkAutoQueuePolicy.MAX_BOUNDARY_IDS && seen.distinct().size == seen.size)
        require(seen.all { it.isNotBlank() && it.length <= 4096 })
    }
}
internal data class BrinkAutoQueueReleases(val ledger: BrinkAutoQueueLedger, val releases: List<Episode>)
internal data class BrinkAutoQueueAdmission(val accepted: List<BrinkAutoQueueCommand>, val rejectedTokens: List<String>)
internal data class BrinkAutoQueueEligibility(
    val followed: Set<String>, val completed: Set<String>, val archived: Set<String>, val available: Set<String>,
    val currentId: String? = null, val queuedIds: Set<String> = emptySet(),
    val currentModes: Map<String, BrinkAutoQueueMode>? = null,
    /** Carry only between the batches of one drain, preserving Next acceptance order. */
    val nextAnchorId: String? = null,
)

internal object BrinkAutoQueuePolicy {
    const val MAX_BATCH = 32
    const val MAX_MAILBOX_COMMANDS = 128
    const val MAX_MAILBOX_BYTES = 256 * 1024
    const val MAX_BOUNDARY_IDS = 32
    private const val MAILBOX_ENVELOPE_BYTES = 256
    private val commandOrder = compareBy<BrinkAutoQueueCommand> { it.sequence }.thenBy { it.token }.thenBy { it.episodeId }
    private val episodeOrder = compareBy<Episode> { it.publishedAt }.thenBy { it.id }

    /** Null means first successful enable/re-enable refresh: establish a baseline, add nothing. */
    fun releases(previous: BrinkAutoQueueLedger?, episodes: List<Episode>, now: Long): BrinkAutoQueueReleases {
        require(now >= 0)
        previous?.validated()
        val byId = HashMap<String, Episode>()
        for (episode in episodes) if (episode.publishedAt in 1..now) {
            val before = byId[episode.id]
            if (before == null || episode.publishedAt > before.publishedAt) byId[episode.id] = episode
        }
        val published = byId.values
        val watermark = maxOf(previous?.watermark ?: 0, published.maxOfOrNull { it.publishedAt } ?: 0)
        val boundary = java.util.TreeSet<String>()
        if (previous?.watermark == watermark) boundary.addAll(previous.seen)
        // Keep at most one extra ID to detect overflow; do not retain an unbounded tie set.
        for (episode in published) if (episode.publishedAt == watermark) {
            boundary.add(episode.id)
            if (boundary.size > MAX_BOUNDARY_IDS + 1) boundary.pollLast()
        }
        val saturated = boundary.size > MAX_BOUNDARY_IDS || previous?.let { it.watermark == watermark && it.saturated } == true
        val ledger = BrinkAutoQueueLedger(watermark, boundary.sorted().take(MAX_BOUNDARY_IDS), saturated)
        val fresh = if (previous == null) emptyList() else published.filter { episode ->
            (episode.publishedAt > previous.watermark || episode.publishedAt == previous.watermark && !previous.saturated) &&
                episode.id !in previous.seen
        }.sortedWith(episodeOrder)
        return BrinkAutoQueueReleases(ledger, fresh)
    }

    fun eligible(releases: List<Episode>, showId: String, mode: BrinkAutoQueueMode, context: BrinkAutoQueueEligibility): List<Episode> {
        if (mode == BrinkAutoQueueMode.Off) return emptyList()
        return releases.asSequence().filter { it.showId == showId && allowed(showId, it.id, context) && it.id !in context.queuedIds }
            .distinctBy { it.id }.sortedWith(episodeOrder).toList()
    }

    /** Every token is handled even when stale/ineligible/full; full queues never refill later. */
    fun merge(batch: BrinkAutoQueueBatch, pendingIds: List<String>, settings: BrinkAutoQueueSettings,
        context: BrinkAutoQueueEligibility): BrinkAutoQueueMerge {
        batch.validated(); settings.validated()
        val existing = pendingIds.toHashSet()
        val used = existing.toMutableSet().apply { context.currentId?.let(::add) }
        var slots = (settings.limit - existing.size).coerceAtLeast(0)
        val handled = linkedSetOf<String>()
        val next = ArrayList<String>()
        val last = ArrayList<String>()
        val removed = LinkedHashSet<String>()
        var evictFrom = pendingIds.size - 1
        for (command in batch.commands.sortedWith(commandOrder)) {
            if (!handled.add(command.token)) continue
            if (!allowed(command.showId, command.episodeId, context) || command.episodeId in used) continue
            if (slots == 0) {
                if (settings.limitBehaviour != BrinkAutoQueueLimitBehaviour.OnlyAddToTop || command.mode != BrinkAutoQueueMode.Next) continue
                // Displace the queue's last row: newest automatic Play-last first, then existing rows from the end.
                if (last.isNotEmpty()) last.removeAt(last.lastIndex)
                else {
                    while (evictFrom >= 0 && pendingIds[evictFrom] == context.nextAnchorId) evictFrom--
                    if (evictFrom < 0) continue
                    removed.add(pendingIds[evictFrom--])
                }
                used.add(command.episodeId); next.add(command.episodeId)
                continue
            }
            used.add(command.episodeId); slots--
            if (command.mode == BrinkAutoQueueMode.Next) next.add(command.episodeId) else last.add(command.episodeId)
        }
        val kept = if (removed.isEmpty()) pendingIds else pendingIds.filterNot { it in removed }
        val anchorAt = context.nextAnchorId?.let(kept::indexOf)?.takeIf { it >= 0 }
        val insertAt = anchorAt?.plus(1) ?: 0
        val result = if (next.isEmpty() && last.isEmpty()) kept else buildList {
            addAll(kept.subList(0, insertAt)); addAll(next)
            addAll(kept.subList(insertAt, kept.size)); addAll(last)
        }
        return BrinkAutoQueueMerge(result, handled.toList(), next + last,
            next.lastOrNull() ?: context.nextAnchorId?.takeIf { it in existing }, removed.toList())
    }

    /** Producer budget: reserve existing queue/mailbox IDs without rewriting either collection. */
    fun admit(mailbox: List<BrinkAutoQueueCommand>, proposed: List<BrinkAutoQueueCommand>, settings: BrinkAutoQueueSettings,
        pendingIds: List<String>, currentId: String? = null, maxCommands: Int = MAX_MAILBOX_COMMANDS,
        maxBytes: Int = MAX_MAILBOX_BYTES): BrinkAutoQueueAdmission {
        settings.validated()
        require(maxCommands in 0..MAX_MAILBOX_COMMANDS && maxBytes in MAILBOX_ENVELOPE_BYTES..MAX_MAILBOX_BYTES)
        (mailbox + proposed).forEach { it.validated() }
        val generation = mailbox.firstOrNull()?.generation ?: proposed.firstOrNull()?.generation
        require((mailbox + proposed).all { it.generation == generation }) { "Cannot mix queue command generations" }
        val reserved = pendingIds.toMutableSet().apply { currentId?.let(::remove); addAll(mailbox.map { it.episodeId }.filter { it != currentId }) }
        val usedIds = reserved.toMutableSet().apply { currentId?.let(::add) }
        val tokens = mailbox.mapTo(HashSet()) { it.token }
        val accepted = ArrayList<BrinkAutoQueueCommand>()
        val rejected = linkedSetOf<String>()
        var bytes = MAILBOX_ENVELOPE_BYTES.toLong() + mailbox.sumOf { estimatedCommandBytes(it).toLong() }
        for (command in proposed.sortedWith(commandOrder)) {
            val size = estimatedCommandBytes(command)
            if (!tokens.add(command.token)) continue
            val displaces = settings.limitBehaviour == BrinkAutoQueueLimitBehaviour.OnlyAddToTop && command.mode == BrinkAutoQueueMode.Next
            if (command.episodeId in usedIds || (reserved.size >= settings.limit && !displaces) ||
                mailbox.size + accepted.size >= maxCommands || bytes + size > maxBytes) {
                rejected.add(command.token); continue
            }
            accepted.add(command); usedIds.add(command.episodeId); reserved.add(command.episodeId); bytes += size
        }
        return BrinkAutoQueueAdmission(accepted, rejected.toList())
    }

    /** Conservative UTF-8 JSON size including field names/commas; no serialized payload copy. */
    fun estimatedCommandBytes(command: BrinkAutoQueueCommand): Int {
        command.validated()
        return 128 + listOf(command.token, command.generation, command.showId, command.episodeId, command.mode.name).sumOf(::escapedBytes) +
            command.sequence.toString().length + command.acceptedAt.toString().length
    }

    private fun allowed(showId: String, id: String, context: BrinkAutoQueueEligibility): Boolean =
        showId in context.followed && id in context.available && id != context.currentId &&
            id !in context.completed && id !in context.archived &&
            (context.currentModes == null || context.currentModes[showId]?.let { it != BrinkAutoQueueMode.Off } == true)

    private fun escapedBytes(value: String): Int {
        var total = 0; var index = 0
        while (index < value.length) {
            val char = value[index++]
            total += when {
                char == '"' || char == '\\' -> 2
                char.code < 0x20 -> 6
                Character.isHighSurrogate(char) && index < value.length && Character.isLowSurrogate(value[index]) -> { index++; 4 }
                Character.isSurrogate(char) -> 6
                char.code <= 0x7F -> 1
                char.code <= 0x7FF -> 2
                else -> 3
            }
        }
        return total
    }
}
