package club.cred.brink

import android.content.Context
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Call on IO/the ordered persistence writer. Never capture from playback ticks or drag frames. */
internal object BrinkQueueHistoryStore {
    private val invalidations = java.util.concurrent.atomic.AtomicLong()
    fun invalidationSerial(): Long = invalidations.get()
    private const val PREFIX = "collections-v1/queue-history/"
    private const val ROOT = PREFIX + "root"
    internal interface Records {
        fun read(key: String): String?
        fun write(key: String, value: String)
        fun remove(key: String)
        fun validEpoch(epoch: Long): Boolean
        fun <T> transaction(action: () -> T): T
    }
    private fun repository(context: Context): Repository {
        check(Looper.myLooper() != Looper.getMainLooper()) { "Queue history must run off main" }
        val app = context.applicationContext
        return Repository(object : Records {
            override fun read(key: String) = BrinkStorage.read(app, key)
            override fun write(key: String, value: String) = BrinkStorage.write(app, key, value)
            override fun remove(key: String) = BrinkStorage.removeCollectionRecord(app, key)
            override fun validEpoch(epoch: Long) = !BrinkStorage.restoring && epoch == BrinkStorage.restoreEpoch()
            override fun <T> transaction(action: () -> T): T = BrinkStorage.transaction(app, action)
        })
    }

    /** Best effort: failure/oversize never blocks the original queue edit. Await before editing. */
    fun capture(context: Context, label: String, pendingIds: List<String>, epoch: Long,
        expectedGeneration: String? = null): BrinkQueueHistoryCapture = try {
        repository(context).capture(label, pendingIds, epoch, expectedGeneration)
    } catch (_: Exception) { BrinkQueueHistoryCapture.Failed }

    fun list(context: Context, offset: Int = 0, limit: Int = 8): BrinkQueueHistoryPage = repository(context).list(offset, limit)
    fun loadPage(context: Context, id: String, generation: String, offset: Int = 0, limit: Int = 100): BrinkQueueHistoryIdsPage? =
        repository(context).loadPage(id, generation, offset, limit)
    fun load(context: Context, id: String, generation: String): BrinkQueueHistorySnapshot? = repository(context).load(id, generation)
    fun isCurrent(context: Context, generation: String, epoch: Long): Boolean = repository(context).isCurrent(generation, epoch)
    fun clear(context: Context, epoch: Long, generation: String): Boolean {
        invalidations.incrementAndGet()
        return repository(context).clear(epoch, generation)
    }

    /** Root calls inside replacement/recovery restore transaction; no backup exports history. */
    fun clearForReplacement(context: Context) {
        invalidations.incrementAndGet()
        repository(context).clearForReplacement()
    }

    internal class Repository(private val records: Records,
        private val now: () -> Long = System::currentTimeMillis,
        private val token: () -> String = { UUID.randomUUID().toString() }) {
        private data class Entry(val header: BrinkQueueHistoryHeader, val slot: Int, val bank: Int, val sizes: List<Int>, val digest: String) { val pages get() = sizes.size }
        private data class Index(val generation: String = "empty", val next: Int = 0, val entries: List<Entry> = emptyList())
        private fun key(slot: Int, bank: Int, page: Int) = PREFIX + "slot/$slot/$bank/$page"
        private fun index(): Index {
            val raw = records.read(ROOT) ?: return Index()
            require(raw.length <= 32_768)
            val json = JSONObject(raw)
            require(json.getInt("version") == 1)
            val generation = json.getString("generation").also { require(it.isNotBlank() && it.length <= 100) }
            val next = json.getInt("next").also { require(it in 0 until BrinkQueueHistoryPolicy.MAX_ENTRIES) }
            val rows = json.getJSONArray("entries").also { require(it.length() <= BrinkQueueHistoryPolicy.MAX_ENTRIES) }
            val entries = List(rows.length()) { i -> rows.getJSONObject(i).let { row ->
                Entry(BrinkQueueHistoryHeader(row.getString("id").also { require(it.isNotBlank() && it.length <= 100) },
                    row.getString("label").also { require(it.length <= 100) }, row.getLong("at").also { require(it >= 0) },
                    row.getInt("count").also { require(it in 0..BrinkQueueHistoryPolicy.MAX_IDS) }),
                    row.getInt("slot").also { require(it in 0 until BrinkQueueHistoryPolicy.MAX_ENTRIES) },
                    row.getInt("bank").also { require(it in 0..1) },
                    row.getJSONArray("sizes").let { sizes ->
                        require(sizes.length() <= BrinkQueueHistoryPolicy.MAX_PAGES)
                        List(sizes.length()) { sizes.getInt(it).also { size -> require(size in 1..BrinkQueueHistoryPolicy.PAGE_IDS) } }
                            .also { require(it.sum() == row.getInt("count")) }
                    },
                    row.getString("digest").also { require(it.matches(Regex("[a-f0-9]{64}"))) })
            } }
            require(entries.map { it.slot }.distinct().size == entries.size && entries.map { it.header.id }.distinct().size == entries.size)
            return Index(generation, next, entries)
        }
        private fun write(index: Index) {
            val rows = JSONArray()
            index.entries.forEach { entry -> rows.put(JSONObject().put("id", entry.header.id).put("label", entry.header.label)
                .put("at", entry.header.createdAt).put("count", entry.header.count).put("slot", entry.slot).put("bank", entry.bank)
                .put("sizes", JSONArray(entry.sizes)).put("digest", entry.digest)) }
            records.write(ROOT, JSONObject().put("version", 1).put("generation", index.generation).put("next", index.next)
                .put("entries", rows).toString())
        }
        fun capture(label: String, pendingIds: List<String>, epoch: Long, expectedGeneration: String? = null): BrinkQueueHistoryCapture {
            if (!BrinkQueueHistoryPolicy.accepts(pendingIds)) return BrinkQueueHistoryCapture.TooLarge
            return try { records.transaction {
                if (!records.validEpoch(epoch)) return@transaction BrinkQueueHistoryCapture.Stale
                val before = index()
                if (expectedGeneration != null && expectedGeneration != before.generation) return@transaction BrinkQueueHistoryCapture.Stale
                val digest = BrinkQueueHistoryPolicy.digest(pendingIds)
                if (before.entries.firstOrNull()?.let { it.header.count == pendingIds.size && it.digest == digest } == true)
                    return@transaction BrinkQueueHistoryCapture.Duplicate
                val slot = before.next
                // Two fixed banks make publishing copy-on-write even inside an outer library
                // transaction (which has no nested savepoint). A failed optional capture can
                // leave only bounded unreachable pages, never overwrite a live snapshot.
                val bank = 1 - (before.entries.firstOrNull { it.slot == slot }?.bank ?: 1)
                val pages = BrinkQueueHistoryPolicy.pages(pendingIds)
                pages.forEachIndexed { i, ids -> records.write(key(slot, bank, i), JSONArray(ids).toString()) }
                val header = BrinkQueueHistoryHeader(token(), label.trim().take(100).ifBlank { "Queue update" }, now().coerceAtLeast(0), pendingIds.size)
                val entry = Entry(header, slot, bank, pages.map { it.size }, digest)
                write(Index(if (before.generation == "empty") token() else before.generation,
                    (slot + 1) % BrinkQueueHistoryPolicy.MAX_ENTRIES, listOf(entry) + before.entries.filterNot { it.slot == slot }))
                BrinkQueueHistoryCapture.Saved(header)
            } } catch (_: Exception) { BrinkQueueHistoryCapture.Failed }
        }
        fun list(offset: Int = 0, limit: Int = 8): BrinkQueueHistoryPage = records.transaction {
            val index = index(); val start = offset.coerceAtLeast(0); val count = limit.coerceIn(1, 16)
            val rows = index.entries.drop(start).take(count).map { it.header }
            BrinkQueueHistoryPage(index.generation, rows, (start + rows.size).takeIf { it < index.entries.size })
        }
        fun loadPage(id: String, generation: String, offset: Int = 0, limit: Int = 100): BrinkQueueHistoryIdsPage? = records.transaction {
            val index = index()
            if (index.generation != generation) return@transaction null
            val entry = index.entries.firstOrNull { it.header.id == id } ?: return@transaction null
            val start = offset.coerceAtLeast(0); val count = limit.coerceIn(1, BrinkQueueHistoryPolicy.PAGE_IDS)
            val result = ArrayList<String>(count)
            var traversed = 0
            for (page in 0 until entry.pages) {
                if (traversed + entry.sizes[page] <= start) { traversed += entry.sizes[page]; continue }
                val raw = requireNotNull(records.read(key(entry.slot, entry.bank, page)))
                require(raw.length <= BrinkQueueHistoryPolicy.PAGE_CHARS * 6 + 4096)
                val rows = JSONArray(raw)
                require(rows.length() == entry.sizes[page])
                if (traversed + rows.length() > start) for (i in 0 until rows.length()) {
                    if (traversed + i >= start && result.size < count) result += rows.getString(i).also {
                        require(it.isNotBlank() && it.length <= BrinkQueueHistoryPolicy.MAX_ID_CHARS)
                    }
                }
                traversed += rows.length()
                if (result.size == count) break
            }
            val next = (start + result.size).takeIf { it < entry.header.count }
            require(next == null || result.isNotEmpty()) { "Incomplete queue history" }
            BrinkQueueHistoryIdsPage(generation, entry.header, result, next)
        }
        fun load(id: String, generation: String): BrinkQueueHistorySnapshot? = records.transaction {
            var page = loadPage(id, generation) ?: return@transaction null
            val header = page.header; val ids = ArrayList<String>(header.count)
            while (true) {
                ids += page.ids
                val next = page.nextOffset ?: break
                page = requireNotNull(loadPage(id, generation, next))
            }
            require(ids.size == header.count && BrinkQueueHistoryPolicy.accepts(ids))
            val expected = index().entries.first { it.header.id == id }.digest
            require(BrinkQueueHistoryPolicy.digest(ids) == expected) { "Queue history failed integrity validation" }
            BrinkQueueHistorySnapshot(generation, header, ids)
        }
        fun isCurrent(generation: String, epoch: Long): Boolean = records.transaction { records.validEpoch(epoch) && index().generation == generation }
        fun clear(epoch: Long, generation: String): Boolean = records.transaction {
            if (!records.validEpoch(epoch) || index().generation != generation) return@transaction false
            clearForReplacement(); true
        }
        fun clearForReplacement() = records.transaction {
            // Fixed banks bound remnants from interrupted captures. Do not parse optional
            // metadata while replacing a library: corrupt history must not block restore.
            repeat(BrinkQueueHistoryPolicy.MAX_ENTRIES) { slot ->
                repeat(2) { bank -> repeat(BrinkQueueHistoryPolicy.MAX_PAGES) { page -> records.remove(key(slot, bank, page)) } }
            }
            write(Index(token()))
        }
    }
}
