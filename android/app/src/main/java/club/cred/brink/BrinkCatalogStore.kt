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
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** Incremental catalog: startup reads headers and screens fetch previews in pages. Full bodies are
 * read for episode details or streaming backup frames. Legacy input rows and files stay intact. */
internal data class BrinkEpisodePreviewPage(val episodes: List<Episode>, val nextOffset: Int, val total: Int, val generation: Long)

internal data class BrinkEpisodeBrowseKey(val id: String, val title: String, val publishedAt: Long,
    val durationSeconds: Long, val seasonNumber: Int?, val audio: String, val guid: String,
    val episodeNumber: Int? = null) {
    companion object {
        fun decode(row: JSONObject) = BrinkEpisodeBrowseKey(row.getString("id"), row.getString("title"),
            row.optLong("publishedAt"), row.optLong("duration"), (row.opt("seasonNumber") as? Number)?.let { value ->
                value.toInt().takeIf { it > 0 && it.toDouble() == value.toDouble() }
            }, row.getString("audio"), row.optString("guid"), BrinkCatalogCodec.episodeNumber(row))
    }
}

internal object BrinkCatalogStore {
    private const val PREFIX = "catalog-v3/"
    private const val ROOT = PREFIX + "root"
    private const val PAGE_SIZE = 128
    private data class Cached(val path: String, val root: String, val shows: WeakReference<List<Show>>)
    private data class CachedIds(val path: String, val root: String, val ids: List<String>, val members: Set<String>)
    private data class PreviewWindow(val slot: String, val endOffset: Int)
    private data class PreviewDirectory(val path: String, val root: String, val windows: List<PreviewWindow>) {
        val total: Int get() = windows.lastOrNull()?.endOffset ?: 0
    }
    @Volatile private var cachedIds: CachedIds? = null
    @Volatile private var cached: Cached? = null
    @Volatile private var previewDirectory: PreviewDirectory? = null
    @Volatile internal var lastPreviewDirectoryHeaderReads: Int = 0
        private set
    @Volatile var lastSaveWrittenRows: Int = 0
        private set
    fun clearMemory() { cached = null; cachedIds = null; previewDirectory = null }
    private fun path(context: Context) = context.getDatabasePath("brink-library.db").absolutePath
    private fun hex(bytes: ByteArray): String {
        val digits = "0123456789abcdef"
        return CharArray(bytes.size * 2).also { chars -> bytes.forEachIndexed { index, byte ->
            val value = byte.toInt() and 255; chars[index * 2] = digits[value ushr 4]; chars[index * 2 + 1] = digits[value and 15]
        } }.concatToString()
    }
    private fun digest(value: String) = BrinkDigests.sha256Hex(value)
    private fun showKey(id: String) = PREFIX + "show/" + digest(id)
    internal val localFilesRecord: String by lazy { showKey("local-files") }
    private fun episodeKey(slot: String, id: String) = PREFIX + "episode/" + slot + "/" + digest(id)
    private fun previewKey(slot: String, id: String) = PREFIX + "preview/" + slot + "/" + digest(id)
    private fun indexKey(id: String) = PREFIX + "index/" + digest(id)
    private fun idsKey(slot: String, page: Int) = PREFIX + "ids/" + slot + "/" + page
    private fun idPage(context: Context, slot: String, page: Int): JSONArray =
        JSONArray(BrinkStorage.read(context, idsKey(slot, page)) ?: error("A saved episode page is missing"))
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
    internal fun isPresent(context: Context): Boolean = BrinkStorage.hasRecord(context, ROOT)

    /** Where a saved show's rows live, so a replacement can rewrite it in place and skip rows that did not change. */
    internal fun savedSlot(context: Context, showId: String): String? =
        BrinkStorage.read(context, showKey(showId))?.let { JSONObject(it).optString("slot").ifEmpty { null } }

    /**
     * Portable library rows leave out publisher text a feed can supply again ([BrinkBackupSnapshot.refetchableFields]).
     * When this phone already saved the same episode in [slot], keep that text instead of blanking the notes until a full
     * feed refresh, and keep the saved key order so an unchanged row compares equal and is not rewritten. Call it before
     * the replacement writes this episode's row.
     */
    internal fun withSavedText(context: Context, slot: String, row: JSONObject): JSONObject {
        val fields = BrinkBackupSnapshot.refetchableFields
        if (fields.all(row::has)) return row
        val saved = BrinkStorage.read(context, episodeKey(slot, row.getString("id")))?.let(::JSONObject) ?: return row
        if (fields.none(saved::has)) return row
        val merged = JSONObject()
        saved.keys().forEach { key ->
            when {
                row.has(key) -> merged.put(key, row.get(key))
                key in fields -> merged.put(key, saved.get(key))
            }
        }
        row.keys().forEach { key -> if (!merged.has(key)) merged.put(key, row.get(key)) }
        return merged
    }

    /**
     * True when [withSavedText] and a rewrite would leave this episode's saved row in [slot] as it is, so a replacement
     * can keep the row instead of re-encoding, re-compressing and comparing it on disk.
     */
    internal fun matchesSaved(context: Context, slot: String, row: JSONObject): Boolean {
        val saved = BrinkStorage.read(context, episodeKey(slot, row.getString("id")))?.let(::JSONObject) ?: return false
        val fields = BrinkBackupSnapshot.refetchableFields
        if (fields.all(row::has) || fields.none(saved::has)) {
            if (saved.length() != row.length()) return false
        } else {
            // Left-out publisher text comes from the saved row; every other saved field must still be in the row.
            for (key in saved.keys()) if (!row.has(key) && key !in fields) return false
        }
        for (key in row.keys()) {
            if (!saved.has(key)) return false
            val a = row.get(key); val b = saved.get(key)
            // Compared as a rewrite would store them: the same JSON type and the same text.
            val same = when {
                a is Number || b is Number -> a is Number && b is Number && a.toString() == b.toString()
                a is JSONObject || b is JSONObject -> a is JSONObject && b is JSONObject && a.toString() == b.toString()
                a is JSONArray || b is JSONArray -> a is JSONArray && b is JSONArray && a.toString() == b.toString()
                else -> a == b
            }
            if (!same) return false
        }
        return true
    }

    /** True when the episode's index already names [showId] at [slot] and [version], as a rewrite of that show would. */
    internal fun indexMatches(context: Context, id: String, showId: String, slot: String, version: String): Boolean =
        BrinkStorage.read(context, indexKey(id))?.let(::JSONObject)?.let {
            it.optString("id") == id && it.optString("showId") == showId && it.optString("slot") == slot && it.optString("idVersion") == version
        } == true

    /** A saved show's ID version, which changes whenever its episode list does. */
    internal fun savedIdVersion(context: Context, showId: String): String? =
        BrinkStorage.read(context, showKey(showId))?.let { JSONObject(it).optString("idVersion").ifEmpty { null } }

    /** The show an episode's index names, without checking that the index is current. */
    internal fun indexedShow(context: Context, id: String): String? =
        BrinkStorage.read(context, indexKey(id))?.let(::JSONObject)?.takeIf { it.optString("id") == id }?.optString("showId")?.ifEmpty { null }

    fun header(context: Context, showId: String): JSONObject = document(context, showKey(showId)).getJSONObject("header")
    fun browseKeys(context: Context, showId: String, checkCurrent: () -> Unit = {}): Sequence<BrinkEpisodeBrowseKey> = sequence {
        checkCurrent()
        val stored = document(context, showKey(showId))
        val slot = stored.getString("slot")
        for (page in 0 until pages(stored, "episodePages")) {
            checkCurrent()
            val ids = idPage(context, slot, page)
            for (offset in 0 until ids.length() step BrinkStorage.CATALOG_PREVIEW_BATCH_SIZE) {
                checkCurrent()
                val count = minOf(BrinkStorage.CATALOG_PREVIEW_BATCH_SIZE, ids.length() - offset)
                yieldAll(BrinkStorage.catalogBrowseKeys(context, List(count) { previewKey(slot, ids.getString(offset + it)) }))
            }
        }
        checkCurrent()
    }

    fun previews(context: Context, showId: String, ids: List<String>): List<Episode> = BrinkStorage.transaction(context) {
        if (ids.isEmpty()) return@transaction emptyList()
        require(ids.size <= PAGE_SIZE)
        val slot = document(context, showKey(showId)).getString("slot")
        buildList {
            for (batch in ids.chunked(BrinkStorage.CATALOG_PREVIEW_BATCH_SIZE)) {
                val names = batch.map { previewKey(slot, it) }
                val decoded = HashMap<String, Episode>(names.size)
                BrinkStorage.readCatalogPreviews(context, names, requireBodies = false) { name, value ->
                    decoded[name] = BrinkCatalogCodec.episode(JSONObject(value), detailsLoaded = false)
                }
                names.forEach { add(decoded[it] ?: error("A saved episode preview is missing")) }
            }
        }
    }

    fun recentPreviews(context: Context, showId: String, since: Long, includeUndated: Boolean,
        checkCurrent: () -> Unit): List<Episode> {
        checkCurrent()
        val stored = document(context, showKey(showId))
        val slot = stored.getString("slot")
        val count = stored.getInt("episodeCount")
        val ids = BrinkStorage.catalogRecentIds(context, slot, count, since, includeUndated)
            ?: browseKeys(context, showId, checkCurrent).filter {
                (includeUndated && it.publishedAt <= 0) || it.publishedAt >= since && it.publishedAt > 0
            }.map { it.id }.toList()
        return ids.chunked(PAGE_SIZE).flatMap { batch ->
            checkCurrent()
            previews(context, showId, batch)
        }.also { checkCurrent() }
    }

    /** Read one eligible preview per local day when indexed, with a streaming fallback for older catalogs. */
    fun releasePreviews(context: Context, showId: String, since: Long, until: Long, zone: ZoneId,
        maxDays: Int, checkCurrent: () -> Unit): Sequence<Episode> {
        require(maxDays > 0)
        checkCurrent()
        val stored = document(context, showKey(showId))
        val slot = stored.getString("slot")
        fun preview(id: String) = BrinkCatalogCodec.episode(document(context, previewKey(slot, id)), detailsLoaded = false)
        val sample = ArrayList<Episode>(maxDays)
        var newestSampleDayStart = Long.MAX_VALUE
        val indexed = BrinkStorage.visitCatalogDatedIds(context, slot, stored.getInt("episodeCount"), since, until) { id, published ->
            checkCurrent()
            if (published < newestSampleDayStart) {
                val episode = preview(id)
                if (!BrinkYouTubeFeedUrl.isWatch(episode)) {
                    sample += episode
                    newestSampleDayStart = Instant.ofEpochMilli(published).atZone(zone).toLocalDate()
                        .atStartOfDay(zone).toInstant().toEpochMilli()
                }
            }
            sample.size < maxDays
        }
        if (indexed) return sample.asSequence()
        // Older catalogs populate browse keys in small batches. The schedule still holds only its newest days.
        return browseKeys(context, showId, checkCurrent).filter { it.publishedAt in since.coerceAtLeast(1L)..until }
            .map { checkCurrent(); preview(it.id) }
    }

    /** Car browsing cannot wait for a legacy show's entire index to be populated. */
    internal fun carRelease(context: Context, showId: String, since: Long, until: Long,
        eligible: (String) -> Boolean): Episode? {
        val stored = document(context, showKey(showId))
        val ids = ArrayList<String>(4)
        val indexed = BrinkStorage.visitCatalogDatedIds(context, stored.getString("slot"), stored.getInt("episodeCount"),
            since, until) { id, _ ->
            if (eligible(id)) ids.add(id)
            ids.size < 4
        }
        val candidates = if (indexed) previews(context, showId, ids)
            else showPreviewPage(context, showId, 0, 4).episodes
        return candidates.asSequence().filter { it.publishedAt in since..until && eligible(it.id) && !BrinkYouTubeFeedUrl.isWatch(it) }
            .maxByOrNull { it.publishedAt }
    }

    fun latestEligiblePreview(context: Context, showId: String, until: Long,
        checkCurrent: () -> Unit, eligible: (String) -> Boolean): Episode? {
        checkCurrent()
        val stored = document(context, showKey(showId))
        val ids = BrinkStorage.catalogLatestEligibleIds(context, stored.getString("slot"), stored.getInt("episodeCount"), until) {
            checkCurrent()
            eligible(it)
        } ?: browseKeys(context, showId, checkCurrent)
            .filter { it.publishedAt in 1..until && eligible(it.id) }
            .minWithOrNull(compareByDescending<BrinkEpisodeBrowseKey> { it.publishedAt }.thenBy { it.id })
            ?.let { listOf(it.id) }.orEmpty()
        return previews(context, showId, ids).firstOrNull()
    }

    /** Visits the catalog in short transactions for search and other explicitly opened collections. */
    fun browsePreviews(context: Context, showId: String? = null, checkCurrent: () -> Unit = {}): Sequence<Episode> = sequence {
        var offset = 0
        do {
            checkCurrent()
            val page = if (showId == null) previewPage(context, offset) else showPreviewPage(context, showId, offset)
            checkCurrent()
            yieldAll(page.episodes)
            check(page.nextOffset > offset || offset == page.total)
            offset = page.nextOffset
        } while (offset < page.total)
        checkCurrent()
    }
    fun episodeIds(context: Context, showId: String): Sequence<String> = sequence {
        val stored = document(context, showKey(showId))
        val slot = stored.getString("slot")
        repeat(pages(stored, "episodePages")) { page ->
            val ids = idPage(context, slot, page)
            repeat(ids.length()) { yield(ids.getString(it)) }
        }
    }
    /** Bounded browse records across shows. Each committed manifest gets a compact seek directory. */
    fun previewPage(context: Context, offset: Int, limit: Int = 128): BrinkEpisodePreviewPage = BrinkStorage.transaction(context) {
        require(limit in 1..128)
        lastPreviewDirectoryHeaderReads = 0
        val generation = BrinkStorage.playbackRevision().library
        val manifest = BrinkStorage.read(context, ROOT) ?: return@transaction BrinkEpisodePreviewPage(emptyList(), 0, 0, generation)
        val databasePath = path(context)
        val directory = previewDirectory?.takeIf { it.path == databasePath && it.root == manifest } ?: run {
            val ids = showIds(context)
            var end = 0L
            val windows = buildList {
                for (id in ids) {
                    val stored = document(context, showKey(id))
                    val count = stored.getInt("episodeCount").also { require(it >= 0) }
                    if (count == 0) continue
                    end += count
                    require(end <= Int.MAX_VALUE)
                    add(PreviewWindow(stored.getString("slot"), end.toInt()))
                }
            }
            lastPreviewDirectoryHeaderReads = ids.size
            PreviewDirectory(databasePath, manifest, windows).also { previewDirectory = it }
        }
        val total = directory.total
        val start = offset.coerceIn(0, total)
        if (start == total) return@transaction BrinkEpisodePreviewPage(emptyList(), start, total, generation)
        val match = directory.windows.binarySearchBy(start + 1) { it.endOffset }
        val first = if (match >= 0) match else -match - 1
        val result = ArrayList<Episode>(limit)
        for (index in first until directory.windows.size) {
            val window = directory.windows[index]
            val showStart = if (index == 0) 0 else directory.windows[index - 1].endOffset
            appendPreviews(context, window.slot, window.endOffset - showStart, (start - showStart).coerceAtLeast(0),
                limit - result.size, result)
            if (result.size == limit) break
        }
        BrinkEpisodePreviewPage(result, start + result.size, total, generation)
    }
    fun showPreviewPage(context: Context, showId: String, offset: Int, limit: Int = 128): BrinkEpisodePreviewPage = BrinkStorage.transaction(context) {
        require(limit in 1..128)
        if (!BrinkStorage.hasRecord(context, showKey(showId))) return@transaction BrinkEpisodePreviewPage(emptyList(), 0, 0, BrinkStorage.playbackRevision().library)
        val stored = document(context, showKey(showId))
        val total = stored.getInt("episodeCount").also { require(it >= 0) }
        val start = offset.coerceIn(0, total)
        val result = ArrayList<Episode>(limit)
        appendPreviews(context, stored.getString("slot"), total, start, limit, result)
        BrinkEpisodePreviewPage(result, start + result.size, total, BrinkStorage.playbackRevision().library)
    }
    fun showEpisodeVersion(context: Context, showId: String): String = BrinkStorage.transaction(context) {
        if (!BrinkStorage.hasRecord(context, showKey(showId))) "" else document(context, showKey(showId)).getString("idVersion")
    }
    /** Shows with saved episodes, in [browsePreviews] order, each with a fingerprint of its episode list. */
    fun searchShows(context: Context): List<BrinkSearchPolicy.EpisodeShow> = BrinkStorage.transaction(context) {
        showIds(context).mapNotNull { id ->
            val stored = document(context, showKey(id))
            if (stored.getInt("episodeCount") == 0) null else BrinkSearchPolicy.EpisodeShow(id, searchFingerprint(stored))
        }
    }
    private fun searchFingerprint(stored: JSONObject) =
        stored.getString("slot") + "|" + stored.getString("idVersion") + "|" + stored.getInt("episodeCount")

    /**
     * Browse records for indexed episodes, in the order given. Search reads back only its ranked matches this way.
     * It may rank with an index from before a refresh, so a show whose episode list has changed since (another
     * fingerprint) is left out rather than read at a position that now holds another episode.
     */
    fun searchPreviews(context: Context, refs: List<BrinkSearchPolicy.EpisodeRef>, checkCurrent: () -> Unit = {}): List<Episode> =
        if (refs.isEmpty()) emptyList() else BrinkStorage.transaction(context) {
        val slots = HashMap<Pair<String, String>, String?>()
        val pages = HashMap<Pair<String, Int>, JSONArray>()
        val names = refs.mapNotNull { ref ->
            val slot = slots.getOrPut(ref.showId to ref.fingerprint) {
                BrinkStorage.read(context, showKey(ref.showId))?.let(::JSONObject)
                    ?.takeIf { searchFingerprint(it) == ref.fingerprint }?.getString("slot")
            } ?: return@mapNotNull null
            val ids = pages.getOrPut(slot to ref.position / PAGE_SIZE) { idPage(context, slot, ref.position / PAGE_SIZE) }
            previewKey(slot, ids.optString(ref.position % PAGE_SIZE).ifEmpty { return@mapNotNull null })
        }
        val decoded = HashMap<String, Episode>(names.size * 2)
        for (batch in names.distinct().chunked(BrinkStorage.CATALOG_PREVIEW_BATCH_SIZE)) {
            checkCurrent()
            BrinkStorage.readCatalogPreviews(context, batch, requireBodies = false) { name, value ->
                decoded[name] = BrinkCatalogCodec.episode(JSONObject(value), detailsLoaded = false)
            }
        }
        checkCurrent()
        names.mapNotNull { decoded[it] }
    }

    private fun appendPreviews(context: Context, slot: String, total: Int, offset: Int, limit: Int, result: MutableList<Episode>) {
        val end = minOf(total.toLong(), offset.toLong() + limit).toInt()
        var at = offset
        while (at < end) {
            val start = at % PAGE_SIZE
            val stop = start + minOf(end - at, PAGE_SIZE - start)
            val ids = idPage(context, slot, at / PAGE_SIZE)
            check(stop <= ids.length()) { "A saved episode page is incomplete" }
            appendPreviewRows(context, slot, ids, start, stop, result, requireBodies = false)
            at += stop - start
        }
    }

    private fun appendPreviewRows(context: Context, slot: String, ids: JSONArray, start: Int, end: Int,
        result: MutableList<Episode>, requireBodies: Boolean) {
        val batchSize = BrinkStorage.CATALOG_PREVIEW_BATCH_SIZE
        for (offset in start until end step batchSize) {
            val count = minOf(batchSize, end - offset)
            val names = List(count) { previewKey(slot, ids.getString(offset + it)) }
            val decoded = HashMap<String, Episode>(count)
            BrinkStorage.readCatalogPreviews(context, names, requireBodies) { name, value ->
                decoded[name] = BrinkCatalogCodec.episode(JSONObject(value), detailsLoaded = false)
            }
            // The ID page owns the episode order. SQLite may return matches in key order.
            for (name in names) result.add(decoded[name] ?: error("A saved catalog record is missing"))
        }
    }

    private fun readShow(context: Context, stored: JSONObject, requireBodies: Boolean): Show {
        val slot = stored.getString("slot")
        val episodes = buildList {
            repeat(pages(stored, "episodePages")) { page ->
                val ids = idPage(context, slot, page)
                appendPreviewRows(context, slot, ids, 0, ids.length(), this, requireBodies)
            }
        }
        return BrinkCatalogCodec.show(stored.getJSONObject("header"), episodes)
    }

    fun forEachEpisode(context: Context, showId: String, action: (JSONObject) -> Unit) {
        val slot = document(context, showKey(showId)).getString("slot")
        episodeIds(context, showId).forEach { id -> action(document(context, episodeKey(slot, id))) }
    }

    /**
     * [forEachEpisode] without the episodes another show owns. A feed followed twice (once from search, once by its
     * URL) stores the same episode IDs under both shows, but each ID resolves to the show its index names. Backups
     * write only that copy, so the restore's one-show-per-episode check passes.
     */
    fun forEachOwnedEpisode(context: Context, showId: String, include: (String) -> Boolean = { true }, action: (JSONObject) -> Unit) {
        val slot = document(context, showKey(showId)).getString("slot")
        val owners = HashMap<String, JSONObject?>()
        episodeIds(context, showId).forEach { id ->
            if (!include(id)) return@forEach
            val index = BrinkStorage.read(context, indexKey(id))?.let(::JSONObject)
            val owner = index?.optString("showId")?.takeIf { index.optString("id") == id && it.isNotEmpty() && it != showId }
            val elsewhere = owner != null && owners.getOrPut(owner) {
                if (containsShow(context, owner)) document(context, showKey(owner)) else null
            }?.let { it.getString("slot") == index.optString("slot") && it.getString("idVersion") == index.optString("idVersion") } == true
            if (!elsewhere) action(document(context, episodeKey(slot, id)))
        }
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

    /** Resolve owners without decoding previews or episode bodies. */
    fun episodeShowId(context: Context, id: String): String? =
        reference(context, id)?.getString("showId")

    fun episodeShowIds(context: Context, ids: Set<String>, checkCurrent: () -> Unit): Sequence<String> =
        ids.asSequence().mapNotNull { id ->
            checkCurrent()
            episodeShowId(context, id)
        }

    internal fun fillDuration(context: Context, id: String, audio: String, seconds: Long) = BrinkStorage.transaction(context) {
        val slot = reference(context, id)?.getString("slot") ?: return@transaction
        val name = previewKey(slot, id)
        val preview = document(context, name)
        if (seconds <= 0 || preview.optLong("duration") > 0 || preview.optString("audio") != audio) return@transaction
        val key = episodeKey(slot, id)
        val body = document(context, key)
        if (body.optLong("duration") > 0 || body.optString("audio") != audio) return@transaction
        BrinkStorage.writeCatalogRecord(context, key, body.put("duration", seconds).toString())
        BrinkStorage.writeCatalogRecord(context, name, preview.put("duration", seconds).toString())
        BrinkStorage.saveCatalogBrowseKey(context, name, BrinkEpisodeBrowseKey.decode(preview))
    }

    fun preview(context: Context, id: String): Episode? = BrinkStorage.transaction(context) {
        val index = reference(context, id) ?: return@transaction null
        BrinkCatalogCodec.episode(document(context, previewKey(index.getString("slot"), id)), detailsLoaded = false)
    }

    /**
     * [preview] for many IDs in one read transaction, parsing each show's record once instead of once
     * per episode. A cold Bluetooth resume resolves the whole Up Next queue inside the foreground-service
     * start window; only each show's slot and ID version are kept, never its header text.
     */
    fun previews(context: Context, ids: List<String>): List<Episode?> = BrinkStorage.transaction(context) {
        val shows = HashMap<String, Pair<String, String>?>()
        ids.map { id ->
            val raw = BrinkStorage.read(context, indexKey(id)) ?: return@map null
            val index = JSONObject(raw)
            if (index.getString("id") != id) return@map null
            val showId = index.getString("showId")
            val show = if (shows.containsKey(showId)) shows[showId] else (if (!containsShow(context, showId)) null
                else document(context, showKey(showId)).let { it.getString("idVersion") to it.getString("slot") }).also { shows[showId] = it }
            if (show == null || index.getString("idVersion") != show.first || index.getString("slot") != show.second) return@map null
            BrinkCatalogCodec.episode(document(context, previewKey(index.getString("slot"), id)), detailsLoaded = false)
        }
    }

    /** Download filenames and the catalog's episode index use the same SHA-256 of the episode ID. */
    internal fun previewForDownloadHash(context: Context, hash: String): Episode? = BrinkStorage.transaction(context) {
        val key = "${PREFIX}index/$hash"
        val index = BrinkStorage.read(context, key) ?: return@transaction null
        val id = JSONObject(index).getString("id")
        if (indexKey(id) != key) return@transaction null
        preview(context, id)
    }

    fun episode(context: Context, id: String): Episode? = BrinkStorage.transaction(context) {
        val index = reference(context, id) ?: return@transaction null
        val body = document(context, episodeKey(index.getString("slot"), id))
        BrinkCatalogCodec.episode(body)
    }

    private fun ensureCatalog(context: Context): Boolean {
        if (!BrinkStorage.hasRecord(context, ROOT)) {
            check(!BrinkStorage.hasRecord(context, "catalog-format") && !BrinkStorage.hasCatalogRecords(context)) {
                "The saved catalog manifest is missing. Its records have been kept for recovery."
            }
            val sources: List<() -> Reader?> = when {
                BrinkStorage.hasRecord(context, "catalog") -> listOf(
                    { BrinkStorage.recordReader(context, "catalog") }, { BrinkStorage.recordReader(context, "catalog-last-good") })
                BrinkStorage.hasRecord(context, "catalog-last-good") -> listOf({ BrinkStorage.recordReader(context, "catalog-last-good") })
                File(context.filesDir, "catalog-v2.json").exists() -> listOf({ File(context.filesDir, "catalog-v2.json").bufferedReader() })
                else -> return false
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
        return true
    }

    fun headers(context: Context): List<Show>? = BrinkStorage.transaction(context) {
        if (!ensureCatalog(context)) return@transaction null
        showIds(context).map { BrinkCatalogCodec.show(header(context, it), emptyList()) }
    }

    fun load(context: Context): List<Show>? = BrinkStorage.transaction(context) {
        if (!ensureCatalog(context)) return@transaction null
        val rawRoot = BrinkStorage.read(context, ROOT) ?: error("Catalog publication is missing")
        cached?.takeIf { it.path == path(context) && it.root == rawRoot }?.shows?.get()?.let { return@transaction it }
        val shows = showIds(context).map { id -> readShow(context, document(context, showKey(id)), requireBodies = true) }
        cached = Cached(path(context), rawRoot, WeakReference(shows))
        shows
    }

    /** For callers that edit all previews of a single show, such as local-file management. */
    fun show(context: Context, id: String): Show? = BrinkStorage.transaction(context) {
        val stored = BrinkStorage.read(context, showKey(id)) ?: return@transaction null
        readShow(context, JSONObject(stored), requireBodies = false)
    }

    /** Merge new publisher IDs into the latest committed show without rewriting other shows or old bodies. */
    fun addReleases(context: Context, incoming: Show) = appendReleases(context, incoming.id,
        incoming.episodes.map(Episode::id), {}) { target, additions ->
        incoming.episodes.forEach { if (it.id in additions) target.episode(BrinkCatalogCodec.episode(it)) }
    }

    fun addFeedReleases(context: Context, header: Show, episodes: BrinkFeedEpisodeSpool, checkCurrent: () -> Unit) =
        appendReleases(context, header.id, episodes.ids, checkCurrent) { target, additions ->
            episodes.episodeDates().filter { (id, _) -> id in additions }.sortedByDescending { it.second }.forEach { (id, _) ->
                checkCurrent()
                target.episode(episodes.read(id, header))
            }
        }

    private fun appendReleases(context: Context, showId: String, incomingIds: Collection<String>, checkCurrent: () -> Unit,
        append: (ShowWriter, Set<String>) -> Unit) = BrinkStorage.transaction(context) {
        val additions = incomingIds.toMutableSet()
        if (additions.isEmpty()) return@transaction
        for (id in episodeIds(context, showId)) {
            checkCurrent()
            additions.remove(id)
            if (additions.isEmpty()) return@transaction
        }
        val stored = document(context, showKey(showId))
        // The writer reuses this slot's pages. Capture only the old IDs before writing into them.
        val existing = episodeIds(context, showId).onEach { checkCurrent() }.toList()
        val allShows = showIds(context)
        fun writeShowReleases(writer: ReplacementWriter, slot: String) {
            val target = writer.beginShow(slot)
            append(target, additions)
            for (episodeId in existing) {
                checkCurrent()
                target.keepEpisode(episodeId)
            }
            target.finish(stored.getJSONObject("header"))
        }
        if (!updateExistingShowSlot(context, showId, allShows, ::writeShowReleases)) {
            replace(context) { writer ->
                allShows.forEach { id ->
                    checkCurrent()
                    if (id != showId) writer.keepShow(id)
                    else writeShowReleases(writer, stored.getString("slot"))
                }
            }
        }
        BrinkHomeWidgets.refresh(context)
    }

    /** Updates one fetched show. Older publisher entries are retained by ID without hydrating previews. */
    fun upsertShow(context: Context, show: Show, retainOlder: Boolean = true) =
        replaceShow(context, show, show.episodes.isNotEmpty(), retainOlder) { writer, slot ->
            writeShow(writer, show, slot, retainOlder, context)
        }

    fun upsertFeed(context: Context, header: Show, episodes: BrinkFeedEpisodeSpool, checkCurrent: () -> Unit) =
        replaceShow(context, header, episodes.ids.isNotEmpty(), retainOlder = true) { writer, slot ->
            val target = writer.beginShow(slot)
            val older = if (slot == null) emptySequence() else browseKeys(context, header.id, checkCurrent)
                .filter { it.id !in episodes.ids }.map { it.id to it.publishedAt }
            // Kotlin's stable sort preserves publisher order for tied dates, followed by retained rows.
            (episodes.episodeDates() + older).sortedByDescending { it.second }.forEach { (id, _) ->
                checkCurrent()
                if (id in episodes.ids) target.feedEpisode(episodes.read(id, header)) else target.keepEpisode(id)
            }
            target.finish(BrinkCatalogCodec.header(header))
        }

    private fun replaceShow(context: Context, show: Show, hasEpisodes: Boolean, retainOlder: Boolean,
        write: (ReplacementWriter, String?) -> Unit) = BrinkStorage.transaction(context) {
        check(ensureCatalog(context))
        val ids = showIds(context)
        if (retainOlder && singleShowUpdates && updateOneShow(context, show, ids, hasEpisodes, write)) return@transaction
        replace(context) { writer ->
            for (id in ids) {
                if (id != show.id) writer.keepShow(id)
                else if (retainOlder && !hasEpisodes) writer.keepShow(id, BrinkCatalogCodec.header(show))
                else if (hasEpisodes) write(writer, document(context, showKey(id)).getString("slot"))
            }
            if (show.id !in ids && (retainOlder || hasEpisodes)) write(writer, null)
        }
    }

    /** Off only in tests that compare this path with the full [replace]. */
    @Volatile internal var singleShowUpdates = true
    /** Full catalogue passes since process start; tests use it to prove a one-show write stayed on its show. */
    @Volatile internal var fullReplacements = 0
        private set

    /**
     * Writes one show and nothing else. The full [replace] re-marked every row of every other show and then swept the
     * whole table, so following or refreshing one show cost the size of the library: importing 500 feeds on a 4 GB
     * emulator spent ~0.7 s of CPU per show at first and ~1.7 s by the 120th, and a refresh of every show in a large
     * library paid it once per show. Older episodes are retained on this path, so only the show's own rows can fall out
     * of use. Returns false (nothing written) when the saved catalogue is not in a state this path can trust.
     */
    private fun updateExistingShowSlot(
        context: Context,
        showId: String,
        ids: List<String>,
        write: (ReplacementWriter, String) -> Unit,
    ): Boolean {
        if (!singleShowUpdates) return false
        val manifest = JSONObject(BrinkStorage.read(context, ROOT) ?: return false)
        if (manifest.optInt("retentionVersion") != 1 || manifest.optInt("showCount", -1) != ids.size) return false
        val stored = document(context, showKey(showId))
        val slot = stored.getString("slot")
        if (!BrinkStorage.catalogMembershipSealed(context, slot, stored.getString("idVersion"))) return false
        val writer = ReplacementWriter(context)
        BrinkStorage.beginCatalogSlotUpdate(context, slot)
        write(writer, slot)
        writer.finishOne(manifest, ids)
        BrinkStorage.collectCatalogSlotGarbage(context, slot)
        cached = null
        return true
    }

    private fun updateOneShow(context: Context, show: Show, ids: List<String>, hasEpisodes: Boolean,
        write: (ReplacementWriter, String?) -> Unit): Boolean {
        val manifest = JSONObject(BrinkStorage.read(context, ROOT) ?: return false)
        if (manifest.optInt("retentionVersion") != 1 || manifest.optInt("showCount", -1) != ids.size) return false
        val known = show.id in ids
        val stored = if (known) document(context, showKey(show.id)) else null
        val slot = stored?.getString("slot")
        if (stored != null && !BrinkStorage.catalogMembershipSealed(context, stored.getString("slot"), stored.getString("idVersion"))) return false
        val writer = ReplacementWriter(context)
        BrinkStorage.beginCatalogSlotUpdate(context, slot)
        when {
            known && hasEpisodes -> write(writer, slot)
            known -> writer.keepShow(show.id, BrinkCatalogCodec.header(show))
            else -> write(writer, null)
        }
        writer.finishOne(manifest, if (known) ids else ids + show.id)
        if (slot != null) BrinkStorage.collectCatalogSlotGarbage(context, slot)
        cached = null
        return true
    }

    private fun writeShow(writer: ReplacementWriter, show: Show, slot: String?, retainOlder: Boolean, context: Context) {
        val target = writer.beginShow(slot)
        val incoming = show.episodes.associateBy { it.id }
        val ordered = if (slot != null && retainOlder) (show.episodes.asSequence().map { it.id to it.publishedAt } +
            browseKeys(context, show.id).filter { it.id !in incoming }.map { it.id to it.publishedAt })
            .sortedByDescending { it.second }.map { it.first }
        else show.episodes.asSequence().map { it.id }
        ordered.forEach { id ->
            val episode = incoming[id]
            if (episode != null && (episode.detailsLoaded || !BrinkStorage.hasRecord(context, episodeKey(target.slot, id))))
                target.feedEpisode(BrinkCatalogCodec.episode(episode))
            else target.keepEpisode(id)
        }
        target.finish(BrinkCatalogCodec.header(show))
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
        val allShows = showIds(context)
        fun writeLocalShow(writer: ReplacementWriter, localSlot: String) {
            val target = writer.beginShow(localSlot)
            episodeIds(context, "local-files").forEach { episodeId ->
                if (episodeId !in ids) target.keepEpisode(episodeId)
            }
            // Keep an empty Files collection as a valid catalogue node; no user data is synthesized.
            target.finish(source.getJSONObject("header"))
        }
        if (!updateExistingShowSlot(context, "local-files", allShows, ::writeLocalShow)) {
            replace(context) { writer ->
                allShows.forEach { id ->
                    if (id != "local-files") writer.keepShow(id)
                    else writeLocalShow(writer, slot)
                }
            }
        }
    }

    /** Streaming import/copy API. The whole replacement rolls back with its outer transaction. */
    fun replace(context: Context, action: (ReplacementWriter) -> Unit) = BrinkStorage.transaction(context) {
        fullReplacements++
        val writer = ReplacementWriter(context)
        action(writer)
        writer.finish()
        lastReplaceWrittenRows = writer.writtenRows
        cached = null
    }
    /** Rows the last [replace] actually rewrote; a sync that changed nothing writes none. */
    @Volatile internal var lastReplaceWrittenRows = 0
    class ReplacementWriter internal constructor(private val context: Context) {
        init { BrinkStorage.beginCatalogReachability(context) }
        private val shows = ArrayList<String>()
        private val seenShows = HashSet<String>()
        private var changed = false
        internal var writtenRows = 0
            private set
        private var openShows = 0
        internal fun write(name: String, value: String, slot: String? = null): Boolean {
            val updated = BrinkStorage.writeCatalogRecord(context, name, value)
            if (updated) { changed = true; writtenRows++ }
            if (slot == null) BrinkStorage.markCatalogLive(context, name) else BrinkStorage.markCatalogMember(context, slot, name)
            return updated
        }
        fun beginShow(slot: String? = null): ShowWriter {
            openShows++
            val selected = slot ?: UUID.randomUUID().toString()
            BrinkStorage.clearCatalogMembership(context, selected)
            return ShowWriter(this, context, selected)
        }
        fun continueShow(id: String): ShowWriter = beginShow(document(context, showKey(id)).getString("slot"))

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
        /** [finish] for one show: rewrites the show list only when it grew and leaves the sweep to that show's slot. */
        internal fun finishOne(old: JSONObject, ids: List<String>) {
            check(openShows == 0 && shows.size == 1) { "An imported catalog show was not completed" }
            val grew = ids.size != old.getInt("showCount")
            if (grew) ids.chunked(PAGE_SIZE).forEachIndexed { page, rows -> write(PREFIX + "shows/" + page, JSONArray(rows).toString()) }
            if (!changed) return
            val manifest = JSONObject().put("version", 3).put("showPages", (ids.size + PAGE_SIZE - 1) / PAGE_SIZE)
                .put("showCount", ids.size).put("retentionVersion", 1).put("generation", UUID.randomUUID().toString()).toString()
            if (BrinkStorage.writeCatalogRecord(context, ROOT, manifest)) writtenRows++
        }
    }
    class ShowWriter internal constructor(private val owner: ReplacementWriter, private val context: Context, internal val slot: String) {
        private val pendingIds = ArrayList<String>(PAGE_SIZE)
        private val seen = HashSet<String>()
        private val idDigest = MessageDigest.getInstance("SHA-256")
        private var page = 0
        private var count = 0
        private var finished = false
        /** Kept rows whose index another show in the same replacement owns (a feed followed twice). */
        private val foreignIndex = HashSet<String>()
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
        // A later refresh of an RSS feed without durations must not erase a recovered length.
        // Read only the preview for this slot and never inherit across changed enclosures or restores.
        fun feedEpisode(json: JSONObject) {
            val missingText = json.optString("description").isBlank()
            if (json.optLong("duration") <= 0 || missingText) {
                val id = json.getString("id")
                val prior = BrinkStorage.read(context, previewKey(slot, id))?.let(::JSONObject)
                if (prior != null && prior.optString("audio") == json.optString("audio")) {
                    if (json.optLong("duration") <= 0 && prior.optLong("duration") > 0)
                        json.put("duration", prior.optLong("duration"))
                    // A sparse feed refresh should not erase a saved summary or truncate it to preview length.
                    if (missingText && prior.optString("description").isNotBlank()) {
                        val saved = BrinkStorage.read(context, episodeKey(slot, id))?.let(::JSONObject)
                        json.put("description", saved?.optString("description").orEmpty().ifBlank { prior.optString("description") })
                        if (json.optString("notesHtml").isBlank()) json.put("notesHtml", saved?.optString("notesHtml").orEmpty())
                    }
                }
            }
            episode(json)
        }

        fun episode(json: JSONObject) {
            val id = json.getString("id")
            BrinkCatalogCodec.episode(json) // Validate one frame only.
            add(id)
            owner.write(episodeKey(slot, id), json.toString(), slot)
            val name = previewKey(slot, id)
            if (owner.write(name, BrinkCatalogCodec.preview(json).toString(), slot))
                BrinkStorage.saveCatalogBrowseKey(context, name, BrinkEpisodeBrowseKey.decode(json))
        }
        internal fun keepEpisode(id: String) {
            add(id)
            BrinkStorage.markCatalogMember(context, slot, episodeKey(slot, id))
            BrinkStorage.markCatalogMember(context, slot, previewKey(slot, id))
        }
        /** [keepEpisode] for a row this slot already stores; [ownsIndex] false leaves its index to the show that owns it. */
        internal fun keepSavedEpisode(id: String, ownsIndex: Boolean) {
            keepEpisode(id)
            if (!ownsIndex) foreignIndex += id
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
                    if (id in foreignIndex) BrinkStorage.markCatalogMember(context, slot, indexKey(id))
                    else owner.write(indexKey(id), JSONObject().put("id", id).put("showId", showId).put("slot", slot).put("idVersion", version).toString(), slot)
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
