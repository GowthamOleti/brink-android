package club.cred.brink

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.Reader
import java.lang.ref.WeakReference
import java.math.BigDecimal
import java.security.MessageDigest
import java.util.UUID

/** Incremental catalog: metadata and ordered ID pages are separate from individual episode bodies.
 * All startup consumers share one lightweight immutable preview graph. Full bodies are read only
 * for a selected episode or a streaming backup frame. Legacy input rows/files remain untouched. */
internal data class BrinkEpisodePreviewPage(val episodes: List<Episode>, val nextOffset: Int, val total: Int, val generation: Long)

internal object BrinkCatalogStore {
    private const val PREFIX = "catalog-v3/"
    private const val ROOT = PREFIX + "root"
    private const val PAGE_SIZE = 128
    private data class Cached(val path: String, val root: String, val shows: WeakReference<List<Show>>)
    private data class CachedIds(val path: String, val root: String, val ids: List<String>, val members: Set<String>)
    @Volatile private var cachedIds: CachedIds? = null
    @Volatile private var cached: Cached? = null
    @Volatile var lastSaveWrittenRows: Int = 0
        private set
    fun clearMemory() { cached = null; cachedIds = null }
    private fun path(context: Context) = context.getDatabasePath("brink-library.db").absolutePath
    private fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        return CharArray(bytes.size * 2).also { chars -> bytes.forEachIndexed { index, byte ->
            val value = byte.toInt() and 255; chars[index * 2] = digits[value ushr 4]; chars[index * 2 + 1] = digits[value and 15]
        } }.concatToString()
    }
    private fun digest(value: String) = hex(MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8)))
    private fun showKey(id: String) = PREFIX + "show/" + digest(id)
    private fun episodeKey(slot: String, id: String) = PREFIX + "episode/" + slot + "/" + digest(id)
    private fun previewKey(slot: String, id: String) = PREFIX + "preview/" + slot + "/" + digest(id)
    private fun indexKey(id: String) = PREFIX + "index/" + digest(id)
    private fun idsKey(slot: String, page: Int) = PREFIX + "ids/" + slot + "/" + page
    private fun document(context: Context, key: String): JSONObject =
        JSONObject(BrinkStorage.read(context, key) ?: error("A saved catalog record is missing"))
    private fun root(context: Context): JSONObject = document(context, ROOT).also { require(it.getInt("version") == 3) { "Unsupported catalog version" } }
    private fun pages(value: JSONObject, name: String): Int = value.getInt(name).also { require(it in 0..1_000_000) { "Invalid catalog page count" } }

    fun showIds(context: Context): List<String> {
        val raw = BrinkStorage.read(context, ROOT) ?: error("Catalog manifest is missing")
        cachedIds?.takeIf { it.path == path(context) && it.root == raw }?.let { return it.ids }
        val manifest = JSONObject(raw)
        require(manifest.getInt("version") == 3) { "Unsupported catalog version" }
        val ids = buildList {
            repeat(pages(manifest, "showPages")) { page ->
                val rows = JSONArray(BrinkStorage.read(context, PREFIX + "shows/" + page) ?: error("A catalog ID page is missing"))
                repeat(rows.length()) { add(rows.getString(it)) }
            }
        }
        cachedIds = CachedIds(path(context), raw, ids, ids.toSet())
        return ids
    }
    fun containsShow(context: Context, id: String): Boolean {
        if (!BrinkStorage.hasRecord(context, ROOT)) return false
        showIds(context)
        return id in requireNotNull(cachedIds).members
    }
    fun header(context: Context, showId: String): JSONObject = document(context, showKey(showId)).getJSONObject("header")
    fun episodeIds(context: Context, showId: String): Sequence<String> = sequence {
        val stored = document(context, showKey(showId))
        val slot = stored.getString("slot")
        repeat(pages(stored, "episodePages")) { page ->
            val ids = JSONArray(BrinkStorage.read(context, idsKey(slot, page)) ?: error("A saved episode page is missing"))
            repeat(ids.length()) { yield(ids.getString(it)) }
        }
    }
    /** Bounded browse records for maintenance; skip directly to ID pages using stored counts. */
    fun previewPage(context: Context, offset: Int, limit: Int = 128): BrinkEpisodePreviewPage = BrinkStorage.transaction(context) {
        require(limit in 1..128)
        if (!BrinkStorage.hasRecord(context, ROOT)) return@transaction BrinkEpisodePreviewPage(emptyList(), 0, 0, BrinkStorage.playbackRevision().library)
        val shows = showIds(context)
        val total = shows.sumOf { document(context, showKey(it)).getInt("episodeCount").toLong().also { count -> require(count >= 0) } }
            .also { require(it <= Int.MAX_VALUE) }.toInt()
        val start = offset.coerceIn(0, total)
        var skip = start
        val result = ArrayList<Episode>(limit)
        for (showId in shows) {
            val stored = document(context, showKey(showId))
            val count = stored.getInt("episodeCount")
            if (skip >= count) { skip -= count; continue }
            appendPreviews(context, stored, skip, limit - result.size, result)
            skip = 0
            if (result.size == limit) break
        }
        BrinkEpisodePreviewPage(result, start + result.size, total, BrinkStorage.playbackRevision().library)
    }
    fun showPreviewPage(context: Context, showId: String, offset: Int, limit: Int = 128): BrinkEpisodePreviewPage = BrinkStorage.transaction(context) {
        require(limit in 1..128)
        if (!BrinkStorage.hasRecord(context, showKey(showId))) return@transaction BrinkEpisodePreviewPage(emptyList(), 0, 0, BrinkStorage.playbackRevision().library)
        val stored = document(context, showKey(showId))
        val total = stored.getInt("episodeCount").also { require(it >= 0) }
        val start = offset.coerceIn(0, total)
        val result = ArrayList<Episode>(limit)
        appendPreviews(context, stored, start, limit, result)
        BrinkEpisodePreviewPage(result, start + result.size, total, BrinkStorage.playbackRevision().library)
    }
    fun showEpisodeVersion(context: Context, showId: String): String = BrinkStorage.transaction(context) {
        if (!BrinkStorage.hasRecord(context, showKey(showId))) "" else document(context, showKey(showId)).getString("idVersion")
    }
    private fun appendPreviews(context: Context, stored: JSONObject, offset: Int, limit: Int, result: MutableList<Episode>) {
        if (limit <= 0) return
        val slot = stored.getString("slot")
        val header = stored.getJSONObject("header")
        val end = minOf(stored.getInt("episodeCount").toLong(), offset.toLong() + limit).toInt()
        var at = offset
        while (at < end) {
            val ids = JSONArray(BrinkStorage.read(context, idsKey(slot, at / PAGE_SIZE)) ?: error("A saved episode page is missing"))
            while (at < end && at % PAGE_SIZE < ids.length()) {
                val id = ids.getString(at % PAGE_SIZE)
                result.add(BrinkCatalogCodec.episode(document(context, previewKey(slot, id)), header, detailsLoaded = false))
                at++
                if (at % PAGE_SIZE == 0) break
            }
            check(at >= end || at % PAGE_SIZE == 0) { "A saved episode page is incomplete" }
        }
    }

    fun forEachEpisode(context: Context, showId: String, action: (JSONObject) -> Unit) {
        val slot = document(context, showKey(showId)).getString("slot")
        episodeIds(context, showId).forEach { id -> action(document(context, episodeKey(slot, id))) }
    }
    private fun reference(context: Context, id: String): JSONObject? {
        val raw = BrinkStorage.read(context, indexKey(id)) ?: return null
        val index = JSONObject(raw)
        if (index.getString("id") != id || !containsShow(context, index.getString("showId"))) return null
        val show = document(context, showKey(index.getString("showId")))
        return index.takeIf { it.getString("idVersion") == show.getString("idVersion") && it.getString("slot") == show.getString("slot") }
    }
    fun containsEpisode(context: Context, id: String, excludeLocalFiles: Boolean = true): Boolean =
        reference(context, id)?.let { !excludeLocalFiles || it.getString("showId") != "local-files" } ?: false
    fun preview(context: Context, id: String): Episode? = BrinkStorage.transaction(context) {
        val index = reference(context, id) ?: return@transaction null
        BrinkCatalogCodec.episode(document(context, previewKey(index.getString("slot"), id)),
            header(context, index.getString("showId")), detailsLoaded = false)
    }

    fun episode(context: Context, id: String): Episode? = BrinkStorage.transaction(context) {
        val index = reference(context, id) ?: return@transaction null
        val body = document(context, episodeKey(index.getString("slot"), id))
        BrinkCatalogCodec.episode(body, header(context, index.getString("showId")), detailsLoaded = true)
    }

    fun load(context: Context): List<Show>? = BrinkStorage.transaction(context) {
        if (!BrinkStorage.hasRecord(context, ROOT)) {
            check(!BrinkStorage.hasRecord(context, "catalog-format") && !BrinkStorage.hasCatalogRecords(context)) {
                "The saved catalog manifest is missing. Its records have been kept for recovery."
            }
            val sources: List<() -> Reader?> = when {
                BrinkStorage.hasRecord(context, "catalog") -> listOf(
                    { BrinkStorage.recordReader(context, "catalog") }, { BrinkStorage.recordReader(context, "catalog-last-good") })
                BrinkStorage.hasRecord(context, "catalog-last-good") -> listOf({ BrinkStorage.recordReader(context, "catalog-last-good") })
                File(context.filesDir, "catalog-v2.json").exists() -> listOf({ File(context.filesDir, "catalog-v2.json").bufferedReader() })
                else -> return@transaction null
            }
            var failure: Exception? = null
            var migrated = false
            for (source in sources) {
                val reader = source() ?: continue
                try {
                    reader.use { migrate(context, it) }
                    migrated = true
                    break
                } catch (error: Exception) {
                    // A nested caller may already own the transaction. The root is published only
                    // at the end; erase staged rows before trying the known-good legacy input.
                    BrinkStorage.removeCatalogRecords(context)
                    failure = error
                }
            }
            check(migrated) { "Your saved catalog could not be read. Its original records have been kept for recovery. ${failure?.javaClass?.simpleName.orEmpty()}" }
        }
        val rawRoot = BrinkStorage.read(context, ROOT) ?: error("Catalog publication is missing")
        cached?.takeIf { it.path == path(context) && it.root == rawRoot }?.shows?.get()?.let { return@transaction it }
        val shows = showIds(context).map { id ->
            val stored = document(context, showKey(id))
            val metadata = stored.getJSONObject("header")
            val slot = stored.getString("slot")
            val episodes = episodeIds(context, id).map { episodeId ->
                check(BrinkStorage.hasRecord(context, episodeKey(slot, episodeId))) { "A saved episode body is missing" }
                val preview = document(context, previewKey(slot, episodeId))
                BrinkCatalogCodec.episode(preview, metadata, detailsLoaded = false)
            }.toList()
            BrinkCatalogCodec.show(metadata, episodes)
        }
        cached = Cached(path(context), rawRoot, WeakReference(shows))
        shows
    }

    /** Background refresh reads only one show's bounded browse records. */
    fun show(context: Context, id: String): Show? = BrinkStorage.transaction(context) {
        if (!BrinkStorage.hasRecord(context, showKey(id))) return@transaction null
        val stored = document(context, showKey(id))
        val header = stored.getJSONObject("header")
        val slot = stored.getString("slot")
        BrinkCatalogCodec.show(header, episodeIds(context, id).map {
            BrinkCatalogCodec.episode(document(context, previewKey(slot, it)), header, detailsLoaded = false)
        }.toList())
    }

    /** Merge new publisher IDs into the latest committed show without rewriting other shows or old bodies. */
    fun addReleases(context: Context, incoming: Show) = BrinkStorage.transaction(context) {
        val stored = document(context, showKey(incoming.id))
        val ids = episodeIds(context, incoming.id).toList()
        val known = ids.toHashSet()
        val additions = incoming.episodes.filter { it.id !in known }
        if (additions.isEmpty()) return@transaction
        val allShows = showIds(context)
        replace(context) { writer ->
            allShows.forEach { id ->
                if (id != incoming.id) writer.keepShow(id)
                else {
                    val target = writer.beginShow(stored.getString("slot"))
                    additions.forEach { target.episode(BrinkCatalogCodec.episode(it)) }
                    ids.forEach(target::keepEpisode)
                    target.finish(stored.getJSONObject("header"))
                }
            }
        }
    }

    fun save(context: Context, shows: List<Show>) = BrinkStorage.transaction(context) {
        lastSaveWrittenRows = 0
        if (!BrinkStorage.hasRecord(context, ROOT) && !BrinkStorage.restoring &&
            (BrinkStorage.hasRecord(context, "catalog") || BrinkStorage.hasRecord(context, "catalog-last-good") ||
                BrinkStorage.hasRecord(context, "catalog-format") || BrinkStorage.hasCatalogRecords(context) || File(context.filesDir, "catalog-v2.json").exists())) load(context)
        val oldRoot = BrinkStorage.read(context, ROOT)
        val previous = cached?.takeIf { it.path == path(context) && it.root == oldRoot }?.shows?.get()
        if (previous != null && previous.size == shows.size && previous.indices.all { previous[it] === shows[it] } &&
            oldRoot?.let { JSONObject(it).optInt("retentionVersion") == 1 } == true) return@transaction
        val oldShows = previous?.associateBy { it.id }.orEmpty()
        val writer = ReplacementWriter(context)
        shows.forEach { show ->
            val old = oldShows[show.id]
            if (old === show && BrinkStorage.hasRecord(context, showKey(show.id))) writer.keepShow(show.id)
            else if (old != null && old.episodes === show.episodes && BrinkStorage.hasRecord(context, showKey(show.id))) {
                writer.keepShow(show.id, BrinkCatalogCodec.header(show))
            } else {
                val stored = BrinkStorage.read(context, showKey(show.id))?.let(::JSONObject)
                val target = writer.beginShow(stored?.getString("slot"))
                val oldEpisodes = old?.episodes?.associateBy { it.id }.orEmpty()
                show.episodes.forEach { episode ->
                    val exists = BrinkStorage.hasRecord(context, episodeKey(target.slot, episode.id))
                    if (exists && (!episode.detailsLoaded || oldEpisodes[episode.id] === episode)) target.keepEpisode(episode.id)
                    else target.episode(BrinkCatalogCodec.episode(episode))
                }
                target.finish(BrinkCatalogCodec.header(show))
            }
        }
        val published = writer.finish()
        lastSaveWrittenRows = writer.writtenRows
        // Never cache incoming rich publisher objects as the startup graph. load() will create
        // previews once, and both the UI and service then reuse that same graph.
        if (published != oldRoot) cached = null
    }

    /** Remove a bounded batch of private files while preserving every other show and episode body. */
    internal fun removeLocalEpisodes(context: Context, ids: Set<String>) = BrinkStorage.transaction(context) {
        require(ids.size <= 32)
        if (ids.isEmpty() || !containsShow(context, "local-files")) return@transaction
        val source = document(context, showKey("local-files"))
        val slot = source.getString("slot")
        replace(context) { writer ->
            showIds(context).forEach { id ->
                if (id != "local-files") writer.keepShow(id)
                else {
                    val target = writer.beginShow(slot)
                    episodeIds(context, id).forEach { episodeId ->
                        if (episodeId !in ids) target.keepEpisode(episodeId)
                    }
                    // Keep an empty Files collection as a valid catalogue node; no user data is synthesized.
                    target.finish(source.getJSONObject("header"))
                }
            }
        }
    }

    /** Streaming import/copy API. The whole replacement rolls back with its outer transaction. */
    fun replace(context: Context, action: (ReplacementWriter) -> Unit) = BrinkStorage.transaction(context) {
        val writer = ReplacementWriter(context)
        action(writer)
        writer.finish()
        cached = null
    }
    class ReplacementWriter internal constructor(private val context: Context) {
        init { BrinkStorage.beginCatalogReachability(context) }
        private val shows = ArrayList<String>()
        private val seenShows = HashSet<String>()
        private var changed = false
        internal var writtenRows = 0
            private set
        private var openShows = 0
        internal fun write(name: String, value: String, slot: String? = null) {
            if (BrinkStorage.writeCatalogRecord(context, name, value)) { changed = true; writtenRows++ }
            if (slot == null) BrinkStorage.markCatalogLive(context, name) else BrinkStorage.markCatalogMember(context, slot, name)
        }
        fun beginShow(slot: String? = null): ShowWriter {
            openShows++
            val selected = slot ?: UUID.randomUUID().toString()
            BrinkStorage.clearCatalogMembership(context, selected)
            return ShowWriter(this, context, selected)
        }
        private fun addShow(id: String) { require(seenShows.add(id)) { "Duplicate saved show ID" }; shows += id }
        fun keepShow(id: String, replacementHeader: JSONObject? = null) {
            val stored = document(context, showKey(id))
            val slot = stored.getString("slot")
            val version = stored.getString("idVersion")
            addShow(id)
            if (replacementHeader != null) { stored.put("header", replacementHeader); write(showKey(id), stored.toString(), slot) }
            if (!BrinkStorage.reuseCatalogMembership(context, slot, version)) {
                // A restored/older database may not yet have an auxiliary membership cache.
                // Rebuild from bounded ID pages once, without loading an episode body.
                BrinkStorage.clearCatalogMembership(context, slot)
                BrinkStorage.markCatalogMember(context, slot, showKey(id))
                repeat(pages(stored, "episodePages")) { page ->
                    val pageKey = idsKey(slot, page)
                    BrinkStorage.markCatalogMember(context, slot, pageKey)
                    val ids = JSONArray(BrinkStorage.read(context, pageKey) ?: error("Episode ID page is missing"))
                    repeat(ids.length()) { at ->
                        val episodeId = ids.getString(at)
                        listOf(episodeKey(slot, episodeId), previewKey(slot, episodeId), indexKey(episodeId)).forEach { name ->
                            BrinkStorage.markCatalogMember(context, slot, name)
                        }
                    }
                }
                BrinkStorage.sealCatalogMembership(context, slot, version)
            }
        }
        internal fun publishShow(id: String, metadata: JSONObject, slot: String) {
            addShow(id); write(showKey(id), metadata.toString(), slot); openShows--
        }
        internal fun finish(): String {
            check(openShows == 0) { "An imported catalog show was not completed" }
            shows.chunked(PAGE_SIZE).forEachIndexed { page, ids -> write(PREFIX + "shows/" + page, JSONArray(ids).toString()) }
            val old = BrinkStorage.read(context, ROOT)
            if (changed || old == null || JSONObject(old).optInt("showCount", -1) != shows.size || JSONObject(old).optInt("retentionVersion") != 1) {
                val manifest = JSONObject().put("version", 3).put("showPages", (shows.size + PAGE_SIZE - 1) / PAGE_SIZE)
                    .put("showCount", shows.size).put("retentionVersion", 1).put("generation", UUID.randomUUID().toString()).toString()
                if (BrinkStorage.writeCatalogRecord(context, ROOT, manifest)) writtenRows++
                if (!BrinkStorage.hasRecord(context, "catalog-format")) BrinkStorage.write(context, "catalog-format", "3")
                BrinkStorage.markCatalogLive(context, ROOT)
                BrinkStorage.collectCatalogGarbage(context)
                return manifest
            }
            BrinkStorage.markCatalogLive(context, ROOT)
            BrinkStorage.collectCatalogGarbage(context)
            return old
        }
    }
    class ShowWriter internal constructor(private val owner: ReplacementWriter, private val context: Context, internal val slot: String) {
        private val pendingIds = ArrayList<String>(PAGE_SIZE)
        private val seen = HashSet<String>()
        private val idDigest = MessageDigest.getInstance("SHA-256")
        private var page = 0
        private var count = 0
        private var finished = false
        private fun add(id: String) {
            check(!finished)
            require(seen.add(id)) { "Duplicate saved episode ID" }
            pendingIds += id
            idDigest.update(id.toByteArray(Charsets.UTF_8)); idDigest.update(0)
            count++
            if (pendingIds.size == PAGE_SIZE) flush()
        }
        private fun flush() {
            if (pendingIds.isEmpty()) return
            owner.write(idsKey(slot, page++), JSONArray(pendingIds).toString(), slot)
            pendingIds.clear()
        }
        fun episode(json: JSONObject) {
            val id = json.getString("id")
            BrinkCatalogCodec.episode(json, JSONObject(), detailsLoaded = true) // Validate one frame only.
            add(id)
            owner.write(episodeKey(slot, id), json.toString(), slot)
            owner.write(previewKey(slot, id), BrinkCatalogCodec.preview(json).toString(), slot)
        }
        internal fun keepEpisode(id: String) {
            add(id)
            BrinkStorage.markCatalogMember(context, slot, episodeKey(slot, id))
            BrinkStorage.markCatalogMember(context, slot, previewKey(slot, id))
        }
        fun finish(header: JSONObject) {
            flush(); check(!finished); finished = true
            val showId = header.getString("id")
            val clean = BrinkCatalogCodec.header(BrinkCatalogCodec.show(header, emptyList()))
            val version = hex(idDigest.digest())
            val stored = JSONObject().put("header", clean).put("slot", slot).put("episodePages", page).put("episodeCount", count).put("idVersion", version)
            owner.publishShow(showId, stored, slot)
            repeat(page) { index ->
                val ids = JSONArray(BrinkStorage.read(context, idsKey(slot, index)) ?: error("Episode ID page is missing"))
                repeat(ids.length()) { at ->
                    val id = ids.getString(at)
                    owner.write(indexKey(id), JSONObject().put("id", id).put("showId", showId).put("slot", slot).put("idVersion", version).toString(), slot)
                }
            }
            BrinkStorage.sealCatalogMembership(context, slot, version)
        }
    }

    private fun migrate(context: Context, source: Reader) {
        val bounded = CatalogFrameReader(source)
        val json = JsonReader(bounded)
        replace(context) { writer ->
            json.beginArray()
            while (json.hasNext()) {
                val target = writer.beginShow()
                val header = JSONObject()
                json.beginObject()
                while (json.hasNext()) {
                    val name = json.nextName()
                    if (name == "episodes") {
                        json.beginArray()
                        while (json.hasNext()) { bounded.resetFrame(); target.episode(readObject(json)) }
                        json.endArray()
                    } else { bounded.resetFrame(); header.put(name, readValue(json)) }
                }
                json.endObject(); target.finish(header)
            }
            json.endArray()
            require(json.peek() == JsonToken.END_DOCUMENT) { "Unexpected catalog content" }
        }
    }
    private fun readObject(reader: JsonReader, depth: Int = 0): JSONObject {
        require(depth <= 32) { "Legacy catalog nesting exceeds the safe migration budget" }
        val value = JSONObject(); reader.beginObject()
        while (reader.hasNext()) value.put(reader.nextName(), readValue(reader, depth + 1))
        reader.endObject(); return value
    }
    private fun readValue(reader: JsonReader, depth: Int = 0): Any {
        require(depth <= 32) { "Legacy catalog nesting exceeds the safe migration budget" }
        return when (reader.peek()) {
            JsonToken.BEGIN_OBJECT -> readObject(reader, depth)
            JsonToken.BEGIN_ARRAY -> JSONArray().apply {
                reader.beginArray(); while (reader.hasNext()) put(readValue(reader, depth + 1)); reader.endArray()
            }
            JsonToken.STRING -> reader.nextString()
            JsonToken.NUMBER -> BigDecimal(reader.nextString())
            JsonToken.BOOLEAN -> reader.nextBoolean()
            JsonToken.NULL -> { reader.nextNull(); JSONObject.NULL }
            else -> error("Invalid saved catalog JSON")
        }
    }

}

/** Bounds one legacy entity before JsonReader.nextString allocates an unbounded token. */
private class CatalogFrameReader(private val source: Reader) : Reader() {
    private var consumed = 0
    fun resetFrame() { consumed = 0 }
    override fun read(target: CharArray, offset: Int, length: Int): Int {
        check(consumed < 512 * 1024) { "A legacy catalog entity exceeds the safe migration budget; original data was retained" }
        val count = source.read(target, offset, minOf(length, 512 * 1024 - consumed))
        if (count > 0) consumed += count
        return count
    }
    override fun close() = source.close()
}
