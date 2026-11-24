package club.cred.brink

/** The storage and transport boundary for an opt-in sync profile. No account or network is opened here. */
internal data class BrinkSyncUpdate(val episodeId: String, val field: Field, val value: Long?, val counter: Long, val replicaId: String) {
    enum class Field { Liked, ProgressMs, Completed }
    init {
        require(episodeId.isNotBlank() && episodeId.length <= 512)
        require(replicaId.length in 1..64 && replicaId.all { it.isLetterOrDigit() || it == '-' })
        require(counter in 1 until Long.MAX_VALUE)
        require(value == null || if (field == Field.ProgressMs) value in 0..Long.MAX_VALUE else value in 0..1)
    }
    val key get() = episodeId to field
}

internal data class BrinkSyncSnapshot(
    val clock: Long = 0,
    val values: Map<Pair<String, BrinkSyncUpdate.Field>, BrinkSyncUpdate> = emptyMap(),
    val pending: Map<Pair<String, BrinkSyncUpdate.Field>, BrinkSyncUpdate> = emptyMap(),
    val commit: Long = 0,
)

internal interface BrinkSyncPersistence {
    fun load(scope: String, replicaId: String): BrinkSyncSnapshot
    /** Persist the values and journal in one transaction or throw. */
    fun save(scope: String, replicaId: String, previous: BrinkSyncSnapshot, snapshot: BrinkSyncSnapshot)
}

/** One replica per account partition. Playback and queue state are never overwritten by this boundary. */
internal class BrinkLocalSyncReplica(
    private val scope: String,
    private val replicaId: String,
    private val persistence: BrinkSyncPersistence,
) {
    companion object {
        const val MAX_BATCH = 128
        const val MAX_FIELDS = 4_096
        private val revision = compareBy<BrinkSyncUpdate> { it.counter }.thenBy { it.replicaId }
    }
    init { require(scope.isNotBlank() && scope.length <= 128) }
    private var state = persistence.load(scope, replicaId).also {
        require(it.values.size <= MAX_FIELDS && it.pending.size <= MAX_FIELDS)
    }

    @Synchronized fun put(episodeId: String, field: BrinkSyncUpdate.Field, value: Long?) {
        val update = BrinkSyncUpdate(episodeId, field, value, state.clock + 1, replicaId)
        check(update.key in state.values || state.values.size < MAX_FIELDS) { "Local sync partition is full" }
        persist(state.copy(clock = update.counter, values = state.values + (update.key to update),
            pending = state.pending + (update.key to update)))
    }

    @Synchronized fun get(episodeId: String, field: BrinkSyncUpdate.Field) = state.values[episodeId to field]?.value
    @Synchronized fun outbound(): List<BrinkSyncUpdate> = state.pending.values.sortedWith(revision).take(MAX_BATCH)

    /** Acknowledge exact sent revisions, not whatever happens to be pending when the request returns. */
    @Synchronized fun acknowledge(sent: List<BrinkSyncUpdate>) {
        require(sent.size <= MAX_BATCH)
        val stillPending = state.pending.toMutableMap()
        for (update in sent) if (stillPending[update.key] == update) stillPending.remove(update.key)
        if (stillPending != state.pending) persist(state.copy(pending = stillPending.toMap()))
    }

    /** Drop stale/wrong-partition messages; deletion markers participate in conflict resolution. */
    @Synchronized fun receive(remoteScope: String, updates: List<BrinkSyncUpdate>): Boolean {
        if (remoteScope != scope || updates.size > MAX_BATCH) return false
        val merged = state.values.toMutableMap()
        val pending = state.pending.toMutableMap()
        var clock = state.clock
        for (incoming in updates) {
            clock = maxOf(clock, incoming.counter)
            val local = merged[incoming.key]
            if (local != null && revision.compare(incoming, local) <= 0) continue
            if (local == null && merged.size >= MAX_FIELDS) return false
            merged[incoming.key] = incoming
            // An offline edit whose conflict was decided by a newer remote edit cannot return later.
            pending.remove(incoming.key)
        }
        if (clock != state.clock || merged != state.values || pending != state.pending)
            persist(BrinkSyncSnapshot(clock, merged.toMap(), pending.toMap()))
        return true
    }

    private fun persist(next: BrinkSyncSnapshot) {
        val committed = next.copy(commit = Math.addExact(state.commit, 1))
        persistence.save(scope, replicaId, state, committed)
        state = committed
    }
}
