package club.cred.brink

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal data class BrinkQueueName(val id: String, val name: String, val count: Int = 0)
internal data class BrinkQueueIndex(val active: String = "main", val revision: String = "initial",
    val entries: List<BrinkQueueName> = listOf(BrinkQueueName("main", "")), val mixOrigin: String? = null) {
    fun edit(id: String?, name: String?): BrinkQueueIndex {
        val title = name?.trim()
        if (title != null) require(title.length in 1..60 && entries.none { it.id != id && it.name.equals(title, true) })
        val next = when {
            id == null -> {
                require(entries.size < 16)
                entries + BrinkQueueName(UUID.randomUUID().toString(), requireNotNull(title))
            }
            title == null -> {
                require(id != active && entries.any { it.id == id })
                entries.filterNot { it.id == id }
            }
            else -> {
                require(entries.any { it.id == id })
                entries.map { if (it.id == id) it.copy(name = title) else it }
            }
        }
        return copy(entries = next, revision = UUID.randomUUID().toString(),
            mixOrigin = mixOrigin?.takeIf { origin -> next.any { it.id == origin } })
    }

    /** The reserved ID keeps a user's same-named queue separate from the replaceable mix. */
    fun withCommute(name: String): BrinkQueueIndex {
        if (entries.any { it.id == BrinkNamedQueues.COMMUTE }) return this
        require(entries.size < 16)
        val title = generateSequence(1) { it + 1 }.map { if (it == 1) name else "$name ($it)" }
            .first { candidate -> entries.none { it.name.equals(candidate, true) } }
        return copy(entries = entries + BrinkQueueName(BrinkNamedQueues.COMMUTE, title))
    }

    fun switched(id: String, outgoing: List<String>): BrinkQueueIndex {
        require(id != active && entries.any { it.id == id } && BrinkQueueHistoryPolicy.accepts(outgoing))
        return BrinkQueueIndex(id, UUID.randomUUID().toString(), entries.map {
            when (it.id) {
                active -> it.copy(count = outgoing.size)
                id -> it.copy(count = 0)
                else -> it
            }
        }, mixOrigin = active.takeIf { id == BrinkNamedQueues.COMMUTE })
    }
}

/** Only parked queues own ID lists. The active queue always lives in the playback timeline. */
internal object BrinkNamedQueues {
    const val COMMUTE = "commute-mix"
    private const val PREFIX = "collections-v1/named-queues/"
    val changes = MutableStateFlow(0L)
    data class Swap(val revision: String, val epoch: Long, val id: String, val current: String?,
        val outgoing: List<String>, val incoming: List<String>, val newMix: Boolean = false)
    private val pending = AtomicReference<Swap?>()

    fun index(app: Context): BrinkQueueIndex {
        val root = BrinkStorage.read(app, PREFIX + "index")?.let(::JSONObject) ?: return BrinkQueueIndex()
        val rows = root.getJSONArray("entries")
        require(rows.length() in 1..16)
        return BrinkQueueIndex(root.getString("active"), root.getString("revision"), List(rows.length()) {
            val row = rows.getJSONObject(it)
            BrinkQueueName(row.getString("id"), row.getString("name"), row.getInt("count"))
        }, mixOrigin = root.optString("mixOrigin").takeIf { it.isNotBlank() }).also { index ->
            require(index.entries.count { it.id == index.active } == 1)
            require(index.entries.distinctBy { it.id }.size == index.entries.size)
            require(index.entries.all { it.count in 0..BrinkQueueHistoryPolicy.MAX_IDS })
        }
    }

    private fun write(app: Context, index: BrinkQueueIndex) {
        val entries = JSONArray()
        index.entries.forEach { entries.put(JSONObject().put("id", it.id).put("name", it.name).put("count", it.count)) }
        BrinkStorage.write(app, PREFIX + "index", JSONObject().put("active", index.active)
            .put("revision", index.revision).put("mixOrigin", index.mixOrigin).put("entries", entries).toString())
        BrinkStorage.onCommit { changes.update { it + 1 } }
    }

    fun edit(app: Context, epoch: Long, revision: String, id: String?, name: String?) = BrinkStorage.transaction(app) {
        check(!BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch() && pending.get() == null)
        val old = index(app)
        check(old.revision == revision)
        val next = old.edit(id, name)
        if (id != null && name == null) BrinkStorage.removeCollectionRecord(app, PREFIX + id)
        write(app, next)
        next
    }

    fun read(app: Context, revision: String, id: String): List<String> = BrinkStorage.transaction(app) {
        val index = index(app)
        check(index.revision == revision && id != index.active)
        val target = index.entries.single { it.id == id }
        if (target.count == 0) return@transaction emptyList()
        val rows = JSONArray(checkNotNull(BrinkStorage.read(app, PREFIX + id)))
        check(rows.length() == target.count)
        List(rows.length()) { rows.getString(it) }.also { require(BrinkQueueHistoryPolicy.accepts(it)) }
    }

    /** Rebuilding a mix should still exclude the queue that was active before the first mix. */
    fun parkedBeforeMix(app: Context): List<String> = BrinkStorage.transaction(app) {
        val queues = index(app)
        val origin = queues.mixOrigin ?: return@transaction emptyList()
        read(app, queues.revision, origin)
    }

    fun validateMix(ids: List<String>, current: String?, outgoing: List<String>) {
        require(ids.size in 1..8 && BrinkQueueHistoryPolicy.accepts(ids) && BrinkQueueHistoryPolicy.accepts(outgoing))
        check(current !in ids && outgoing.none { it in ids })
    }

    fun mixActive(app: Context): Boolean = pending.get()?.id == COMMUTE || index(app).active == COMMUTE

    fun arm(swap: Swap) {
        require(!swap.newMix || (swap.id == COMMUTE && swap.current != null && swap.incoming.size < 8))
        require(BrinkQueueHistoryPolicy.accepts(swap.outgoing))
        check(pending.compareAndSet(null, swap))
    }
    fun disarm(swap: Swap) { pending.compareAndSet(swap, null) }

    /** Called inside the service's playback transaction, including identical or empty tails. */
    fun commitMatching(app: Context, snapshot: PlaybackSnapshot) {
        val swap = pending.get() ?: return
        if (snapshot.currentId != swap.current || snapshot.queue != swap.incoming ||
            swap.epoch != BrinkStorage.restoreEpoch() || BrinkStorage.restoring) return
        val old = index(app)
        if (old.revision != swap.revision) return
        val queues = if (swap.newMix) old.withCommute(app.getString(R.string.brink_commute)) else old
        val next = if (swap.newMix && old.active == COMMUTE) {
            old.copy(revision = UUID.randomUUID().toString())
        } else {
            queues.switched(swap.id, swap.outgoing).also {
                BrinkStorage.write(app, PREFIX + old.active, JSONArray(swap.outgoing).toString())
            }
        }
        BrinkStorage.removeCollectionRecord(app, PREFIX + swap.id)
        write(app, next)
        BrinkStorage.onCommit { disarm(swap) }
    }
}
