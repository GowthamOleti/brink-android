package club.cred.brink

/**
 * Automatic additions are opt-in. At the cap, "Only add to top" can replace a provisional
 * automatic Play Later entry from the same batch. Persisted rows have no ownership marker to
 * distinguish automatic additions from listener intent, so none can be removed.
 */
internal enum class BrinkAutoQueueMode { Off, Next, Last }
internal enum class BrinkAutoQueueLimitBehaviour { StopAdding, OnlyAddToTop }
internal data class BrinkAutoQueueSettings(val limit: Int = 100, val limitBehaviour: BrinkAutoQueueLimitBehaviour = BrinkAutoQueueLimitBehaviour.StopAdding) {
    fun validated(): BrinkAutoQueueSettings = apply { require(limit in 1..MAX_LIMIT) { "Automatic queue limit must be between 1 and 500" } }
    val off: Boolean get() = limit == OFF
    companion object {
        const val MAX_LIMIT = 500
        /**
         * iPhone Up Next Limit "Off". It is stored as the old 500 ceiling, so saved rules, backups and older
         * builds read it unchanged and Up Next stays bounded on low-memory phones.
         */
        const val OFF = MAX_LIMIT
        /** iPhone choices; an older saved value such as 200 stays selectable beside them. */
        val choices = listOf(OFF, 10, 25, 50, 100, 250)
        fun choices(current: Int): List<Int> = if (current in choices) choices else choices + current
    }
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
    /** Existing queue rows displaced by a plan. Current plans cannot prove ownership and leave this empty. */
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
    val showLimits: Map<String, Int> = emptyMap(),
    val queuedShowCounts: Map<String, Int> = emptyMap(),
)

internal object BrinkAutoQueuePolicy {
    const val MAX_BATCH = 32
    const val MAX_MAILBOX_COMMANDS = 128
    const val MAX_MAILBOX_BYTES = 256 * 1024
    const val MAX_BOUNDARY_IDS = 32
    const val MAX_SHOW_LIMIT = 50
    /** iPhone's autoQueueMaximumReleaseAge. */
    const val MAX_RELEASE_AGE_MS = 14L * 24 * 60 * 60 * 1000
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
        // Releases older than 14 days are settled, never queued: a phone left unrefreshed for weeks must not flood Up Next.
        val freshAfter = now - MAX_RELEASE_AGE_MS
        val fresh = if (previous == null) emptyList() else published.filter { episode ->
            (episode.publishedAt > previous.watermark || episode.publishedAt == previous.watermark && !previous.saturated) &&
                episode.id !in previous.seen && episode.publishedAt > freshAfter
        }.sortedWith(episodeOrder)
        return BrinkAutoQueueReleases(ledger, fresh)
    }

    fun eligible(releases: List<Episode>, showId: String, mode: BrinkAutoQueueMode, context: BrinkAutoQueueEligibility): List<Episode> {
        if (mode == BrinkAutoQueueMode.Off) return emptyList()
        // YouTube videos play only in the embedded player, never from the audio queue.
        return releases.asSequence().filter { it.showId == showId && allowed(showId, it.id, context) && it.id !in context.queuedIds &&
            !BrinkYouTubeFeedUrl.isWatch(it) }
            .distinctBy { it.id }.sortedWith(episodeOrder).toList()
    }

    /** Keep only the newest releases that still fit inside a show's per-show Up Next cap. */
    fun capForShow(candidates: List<Episode>, showId: String, showLimit: Int?, alreadyQueuedOrPending: Int): List<Episode> {
        if (showLimit == null) return candidates
        require(showLimit in 1..MAX_SHOW_LIMIT) { "Per-show Up Next limit must be between 1 and $MAX_SHOW_LIMIT" }
        val remaining = (showLimit - alreadyQueuedOrPending.coerceAtLeast(0)).coerceAtLeast(0)
        if (remaining == 0) return emptyList()
        val showCandidates = candidates.filter { it.showId == showId }.sortedWith(episodeOrder)
        return if (showCandidates.size <= remaining) showCandidates else showCandidates.takeLast(remaining)
    }

    /** Every token is handled even when stale/ineligible/full; full queues never refill later. */
    fun merge(batch: BrinkAutoQueueBatch, pendingIds: List<String>, settings: BrinkAutoQueueSettings,
        context: BrinkAutoQueueEligibility): BrinkAutoQueueMerge {
        batch.validated(); settings.validated()
        val existing = pendingIds.toHashSet()
        val used = existing.toMutableSet().apply { context.currentId?.let(::add) }
        var slots = (settings.limit - existing.size).coerceAtLeast(0)
        val perShowCount = context.queuedShowCounts.toMutableMap()
        val handled = linkedSetOf<String>()
        val next = ArrayList<String>()
        val last = ArrayList<BrinkAutoQueueCommand>()
        for (command in batch.commands.sortedWith(commandOrder)) {
            if (!handled.add(command.token)) continue
            if (!allowed(command.showId, command.episodeId, context) || command.episodeId in used) continue
            val showLimit = context.showLimits[command.showId]
            val displaces = slots == 0 && canReplaceProvisionalLast(settings, command, last.size)
            val currentShowCount = (perShowCount[command.showId] ?: 0) -
                if (displaces && last.last().showId == command.showId) 1 else 0
            if (showLimit != null && currentShowCount >= showLimit) continue
            if (slots == 0) {
                if (!displaces) continue
                val removed = last.removeAt(last.lastIndex)
                perShowCount[removed.showId] = ((perShowCount[removed.showId] ?: 0) - 1).coerceAtLeast(0)
            } else {
                slots--
            }
            used.add(command.episodeId)
            perShowCount[command.showId] = (perShowCount[command.showId] ?: 0) + 1
            if (command.mode == BrinkAutoQueueMode.Next) next.add(command.episodeId) else last.add(command)
        }
        val lastIds = last.map { it.episodeId }
        val anchorAt = context.nextAnchorId?.let(pendingIds::indexOf)?.takeIf { it >= 0 }
        val insertAt = anchorAt?.plus(1) ?: 0
        val result = if (next.isEmpty() && lastIds.isEmpty()) pendingIds else buildList {
            addAll(pendingIds.subList(0, insertAt)); addAll(next)
            addAll(pendingIds.subList(insertAt, pendingIds.size)); addAll(lastIds)
        }
        return BrinkAutoQueueMerge(result, handled.toList(), next + lastIds,
            next.lastOrNull() ?: context.nextAnchorId?.takeIf { it in existing })
    }

    /** Producer budget: reserve existing queue/mailbox IDs without rewriting either collection. */
    fun admit(mailbox: List<BrinkAutoQueueCommand>, proposed: List<BrinkAutoQueueCommand>, settings: BrinkAutoQueueSettings,
        pendingIds: List<String>, currentId: String? = null, maxCommands: Int = MAX_MAILBOX_COMMANDS,
        maxBytes: Int = MAX_MAILBOX_BYTES, showLimits: Map<String, Int> = emptyMap(),
        queuedShowCounts: Map<String, Int> = emptyMap()): BrinkAutoQueueAdmission {
        settings.validated()
        require(maxCommands in 0..MAX_MAILBOX_COMMANDS && maxBytes in MAILBOX_ENVELOPE_BYTES..MAX_MAILBOX_BYTES)
        (mailbox + proposed).forEach { it.validated() }
        val generation = mailbox.firstOrNull()?.generation ?: proposed.firstOrNull()?.generation
        require((mailbox + proposed).all { it.generation == generation }) { "Cannot mix queue command generations" }
        val usedIds = pendingIds.toMutableSet()
        if (currentId != null) usedIds.remove(currentId)
        var slots = (settings.limit - usedIds.size).coerceAtLeast(0)
        currentId?.let(usedIds::add)
        val perShowCount = queuedShowCounts.toMutableMap()
        val stagedLast = ArrayList<BrinkAutoQueueCommand>()
        // Reconstruct the provisional slots in acceptance order. Already-persisted rows
        // or commands that cannot fit do not authorize an over-cap admission.
        for ((index, command) in mailbox.sortedWith(commandOrder).withIndex()) {
            if (index % MAX_BATCH == 0) stagedLast.clear()
            if (!usedIds.add(command.episodeId)) continue
            if (slots > 0) {
                slots--
                if (command.mode == BrinkAutoQueueMode.Last) stagedLast.add(command)
                perShowCount[command.showId] = (perShowCount[command.showId] ?: 0) + 1
            } else if (canReplaceProvisionalLast(settings, command, stagedLast.size)) {
                val removed = stagedLast.removeAt(stagedLast.lastIndex)
                perShowCount[removed.showId] = ((perShowCount[removed.showId] ?: 0) - 1).coerceAtLeast(0)
                perShowCount[command.showId] = (perShowCount[command.showId] ?: 0) + 1
            }
        }
        val tokens = mailbox.mapTo(HashSet()) { it.token }
        val accepted = ArrayList<BrinkAutoQueueCommand>()
        val rejected = linkedSetOf<String>()
        var bytes = MAILBOX_ENVELOPE_BYTES.toLong() + mailbox.sumOf { estimatedCommandBytes(it).toLong() }
        for (command in proposed.sortedWith(commandOrder)) {
            val size = estimatedCommandBytes(command)
            if (!tokens.add(command.token)) continue
            // The service commits each bounded batch. An earlier batch's rows will be
            // persisted and unavailable for replacement when this command is drained.
            if ((mailbox.size + accepted.size) % MAX_BATCH == 0) stagedLast.clear()
            val showLimit = showLimits[command.showId]
            val displaces = slots == 0 && canReplaceProvisionalLast(settings, command, stagedLast.size)
            val currentShowCount = (perShowCount[command.showId] ?: 0) -
                if (displaces && stagedLast.last().showId == command.showId) 1 else 0
            val overShowLimit = showLimit != null && currentShowCount >= showLimit
            if (command.episodeId in usedIds || overShowLimit || (slots == 0 && !displaces) ||
                mailbox.size + accepted.size >= maxCommands || bytes + size > maxBytes) {
                rejected.add(command.token); continue
            }
            if (displaces) {
                val removed = stagedLast.removeAt(stagedLast.lastIndex)
                perShowCount[removed.showId] = ((perShowCount[removed.showId] ?: 0) - 1).coerceAtLeast(0)
            } else {
                slots--
                if (command.mode == BrinkAutoQueueMode.Last) stagedLast.add(command)
            }
            perShowCount[command.showId] = (perShowCount[command.showId] ?: 0) + 1
            accepted.add(command); usedIds.add(command.episodeId); bytes += size
        }
        return BrinkAutoQueueAdmission(accepted, rejected.toList())
    }

    private fun canReplaceProvisionalLast(settings: BrinkAutoQueueSettings, command: BrinkAutoQueueCommand, count: Int): Boolean =
        count > 0 && settings.limitBehaviour == BrinkAutoQueueLimitBehaviour.OnlyAddToTop && command.mode == BrinkAutoQueueMode.Next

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
