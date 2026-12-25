package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Delay values match Pocket Casts, but Brink starts conservatively with Never. */
enum class BrinkArchivePlayed(val delayMs: Long) { Never(-1), AfterPlaying(0), Hours24(86_400_000), Days2(172_800_000), Week1(604_800_000) }
enum class BrinkArchiveInactive(val delayMs: Long) { Never(-1), Hours24(86_400_000), Days2(172_800_000), Week1(604_800_000), Weeks2(1_209_600_000), Days30(2_592_000_000), Days90(7_776_000_000) }
data class BrinkRetentionSettings(
    val played: BrinkArchivePlayed = BrinkArchivePlayed.Never,
    val inactive: BrinkArchiveInactive = BrinkArchiveInactive.Never,
    val includeLiked: Boolean = false,
    val unfinishedOnSwitch: Boolean = false,
    val unfinishedAfter24Hours: Boolean = false,
) {
    fun validated(): BrinkRetentionSettings = this
    fun effectiveUnfinishedOnSwitch(show: BrinkRetentionOverrides?): Boolean = show?.unfinishedOnSwitch ?: unfinishedOnSwitch
    fun effectiveUnfinishedAfter24Hours(show: BrinkRetentionOverrides?): Boolean = show?.unfinishedAfter24Hours ?: unfinishedAfter24Hours
}
data class BrinkRetentionOverrides(
    val played: BrinkArchivePlayed? = null,
    val inactive: BrinkArchiveInactive? = null,
    val episodeLimit: Int = 0,
    val unfinishedOnSwitch: Boolean? = null,
    val unfinishedAfter24Hours: Boolean? = null,
) {
    fun validated(): BrinkRetentionOverrides = apply { require(episodeLimit in setOf(0, 1, 2, 5, 10)) { "Invalid episode retention limit" } }
}
internal data class BrinkArchiveEntry(val id: String, val archived: Boolean = false, val seen: Long,
    val completed: Long = 0, val played: Long = 0, val downloaded: Long = 0,
    val interaction: Long = 0, val excludeLimit: Boolean = false, val pendingDelete: Boolean = false)

/** Per-episode records plus bounded index pages; archive writes never rewrite the catalogue. */
internal class BrinkArchiveStore(context: Context) {
    private val app = context.applicationContext
    private val prefs = BrinkStorage.preferences(app, FAMILY)
    fun revision(): Long = prefs.getLong("revision", 0)
    private fun changed() { check(prefs.commitChanges { putLong("revision", revision() + 1) }) }
    fun settings(): BrinkRetentionSettings = decodeSettings(JSONObject(prefs.getString("settings", "{}")!!))
    fun showSettings(): Map<String, BrinkRetentionOverrides> {
        val json = JSONObject(prefs.getString("shows", "{}")!!)
        return json.keys().asSequence().associateWith { decodeOverrides(json.getJSONObject(it)) }
    }
    fun overrides(): Map<String, BrinkRetentionOverrides> = showSettings()
    fun saveSettings(value: BrinkRetentionSettings) = BrinkStorage.transaction(app) {
        value.validated(); if (settings() != value) { check(prefs.commitChanges { putString("settings", settingsJson(value).toString()) }); changed() }
    }
    fun saveShowSettings(id: String, value: BrinkRetentionOverrides) = BrinkStorage.transaction(app) {
        require(id.isNotBlank() && id.length <= 4096); value.validated()
        val json = JSONObject(prefs.getString("shows", "{}")!!)
        if ((showSettings()[id] ?: BrinkRetentionOverrides()) != value) {
            if (value == BrinkRetentionOverrides()) json.remove(id) else json.put(id, overridesJson(value))
            check(prefs.commitChanges { putString("shows", json.toString()) }); changed()
        }
    }
    fun saveOverrides(id: String, value: BrinkRetentionOverrides) = saveShowSettings(id, value)
    private fun digest(id: String) = BrinkDigests.sha256Hex(id)
    private fun key(id: String) = PREFIX + "entry/" + digest(id)
    private fun bucket(id: String): Int = (BrinkDigests.sha256Bytes(id)[0].toInt() and 255) % 64
    private fun count(): Int = JSONObject(BrinkStorage.read(app, PREFIX + "root") ?: "{}").optInt("count", 0)
    fun entry(id: String): BrinkArchiveEntry? = BrinkStorage.read(app, key(id))?.let { decodeEntry(JSONObject(it)) }
    fun isArchived(id: String): Boolean = entry(id)?.archived == true
    private fun put(value: BrinkArchiveEntry) {
        if (!BrinkStorage.hasRecord(app, key(value.id))) {
            val count = count()
            val pageKey = PREFIX + "ids/" + count / PAGE
            val page = JSONArray(BrinkStorage.read(app, pageKey) ?: "[]").put(value.id)
            BrinkStorage.write(app, pageKey, page.toString())
            BrinkStorage.write(app, PREFIX + "root", JSONObject().put("count", count + 1).toString())
        }
        BrinkStorage.write(app, key(value.id), entryJson(value).toString())
    }
    private fun updateBucket(kind: String, id: String, present: Boolean) {
        val name = PREFIX + kind + "/" + bucket(id)
        val old = JSONArray(BrinkStorage.read(app, name) ?: "[]")
        val ids = LinkedHashSet<String>()
        repeat(old.length()) { ids.add(old.getString(it)) }
        val modified = if (present) ids.add(id) else ids.remove(id)
        if (modified) {
            BrinkStorage.write(app, name, JSONArray(ids.toList()).toString())
            if (kind == "pending") check(prefs.commitChanges { putInt("pendingCount",
                (prefs.getInt("pendingCount", 0) + if (present) 1 else -1).coerceAtLeast(0)) })
        }
    }
    fun snapshot(): Set<String> = BrinkStorage.transaction(app) {
        val ids = HashSet<String>()
        repeat(64) { bucket ->
            val rows = JSONArray(BrinkStorage.read(app, PREFIX + "archived/" + bucket) ?: "[]")
            repeat(rows.length()) { ids.add(rows.getString(it)) }
        }
        ids
    }
    fun archived(): Set<String> = snapshot()
    internal fun hasPending(): Boolean = prefs.getInt("pendingCount", 0) > 0
    private fun set(ids: Sequence<String>, archived: Boolean, now: Long, pending: Boolean): Int = BrinkStorage.transaction(app) {
        require(now >= 0)
        var modifications = 0
        val completed = if (archived) emptySet() else BrinkStorage.preferences(app, "brink-progress")
            .getStringSet("completed", emptySet()).orEmpty()
        // Batch bucket, index-page and pendingCount writes so bulk archiving writes each touched record once.
        val archivedBuckets = HashMap<Int, LinkedHashSet<String>>()
        val archivedDirty = HashSet<Int>()
        val pendingBuckets = HashMap<Int, LinkedHashSet<String>>()
        val pendingDirty = HashSet<Int>()
        var pendingDelta = 0
        var totalCount = -1
        val dirtyPages = HashMap<Int, JSONArray>()
        fun loadBucket(cache: HashMap<Int, LinkedHashSet<String>>, kind: String, b: Int): LinkedHashSet<String> =
            cache.getOrPut(b) {
                val old = JSONArray(BrinkStorage.read(app, PREFIX + kind + "/" + b) ?: "[]")
                LinkedHashSet<String>(old.length() + 4).apply { repeat(old.length()) { add(old.getString(it)) } }
            }
        for (id in ids) {
            require(id.isNotBlank() && id.length <= 4096)
            val entryKey = key(id)
            val existingRaw = BrinkStorage.read(app, entryKey)
            val old = existingRaw?.let { decodeEntry(JSONObject(it)) }
            if (old?.archived == archived || (!archived && old == null)) continue
            val updated = (old ?: BrinkArchiveEntry(id, seen = now)).copy(archived = archived,
                interaction = now, excludeLimit = if (archived) false else true, pendingDelete = archived && pending,
                completed = if (!archived && id in completed && old?.completed == 0L) now else old?.completed ?: 0)
            if (existingRaw == null) {
                if (totalCount < 0) totalCount = count()
                val pageIndex = totalCount / PAGE
                val page = dirtyPages.getOrPut(pageIndex) {
                    JSONArray(BrinkStorage.read(app, PREFIX + "ids/" + pageIndex) ?: "[]")
                }
                page.put(id)
                totalCount++
            }
            BrinkStorage.write(app, entryKey, entryJson(updated).toString())
            val b = bucket(id)
            val archivedSet = loadBucket(archivedBuckets, "archived", b)
            if (if (archived) archivedSet.add(id) else archivedSet.remove(id)) archivedDirty.add(b)
            val pendingSet = loadBucket(pendingBuckets, "pending", b)
            if (if (updated.pendingDelete) pendingSet.add(id) else pendingSet.remove(id)) {
                pendingDirty.add(b)
                pendingDelta += if (updated.pendingDelete) 1 else -1
            }
            modifications++
        }
        if (dirtyPages.isNotEmpty()) {
            dirtyPages.forEach { (pageIndex, page) -> BrinkStorage.write(app, PREFIX + "ids/" + pageIndex, page.toString()) }
            BrinkStorage.write(app, PREFIX + "root", JSONObject().put("count", totalCount).toString())
        }
        archivedDirty.forEach { b ->
            BrinkStorage.write(app, PREFIX + "archived/" + b, JSONArray(archivedBuckets.getValue(b).toList()).toString())
        }
        pendingDirty.forEach { b ->
            BrinkStorage.write(app, PREFIX + "pending/" + b, JSONArray(pendingBuckets.getValue(b).toList()).toString())
        }
        if (pendingDelta != 0) {
            check(prefs.commitChanges {
                putInt("pendingCount", (prefs.getInt("pendingCount", 0) + pendingDelta).coerceAtLeast(0))
            })
        }
        if (modifications > 0) changed()
        modifications
    }
    fun archive(ids: Collection<String>, now: Long = System.currentTimeMillis()): Int = set(ids.asSequence(), true, now, false)
    fun unarchive(ids: Collection<String>, now: Long = System.currentTimeMillis()): Int = set(ids.asSequence(), false, now, false)
    fun setArchived(ids: Sequence<String>, archived: Boolean): Int = set(ids, archived, System.currentTimeMillis(), false)
    internal fun archiveForMaintenance(ids: Collection<String>, now: Long): Int = set(ids.asSequence(), true, now, true)
    fun touchDownload(id: String, at: Long = System.currentTimeMillis()) = BrinkStorage.transaction(app) {
        require(id.isNotBlank() && at >= 0)
        val old = entry(id) ?: BrinkArchiveEntry(id, seen = at)
        val updated = old.copy(downloaded = maxOf(old.downloaded, at))
        if (updated != old || !BrinkStorage.hasRecord(app, key(id))) put(updated)
    }
    internal fun observe(id: String, now: Long, completed: Boolean, lastPlayback: Long): BrinkArchiveEntry = BrinkStorage.transaction(app) {
        val old = entry(id) ?: BrinkArchiveEntry(id, seen = now)
        val updated = old.copy(completed = if (!completed) 0 else old.completed.takeIf { it > 0 } ?: now,
            played = maxOf(old.played, lastPlayback.coerceAtLeast(0)))
        if (updated != old || !BrinkStorage.hasRecord(app, key(id))) put(updated)
        updated
    }
    /**
     * Entries of episodes folded into the kept copy of a feed followed twice (see [BrinkDuplicateFollowMerge]). The
     * kept episode takes the dropped one's archive choice when that was the later decision, and the dropped entry is
     * cleared so the choice is not counted twice. Running it again changes nothing.
     */
    internal fun moveEntries(moves: Map<String, String>) = BrinkStorage.transaction(app) {
        var edited = false
        for ((from, to) in moves) {
            val moved = entry(from) ?: continue
            val kept = entry(to)
            val merged = BrinkDuplicateFollowMerge.mergeArchive(kept, moved, to)
            if (merged != kept) {
                put(merged); updateBucket("archived", to, merged.archived); updateBucket("pending", to, merged.pendingDelete)
                edited = true
            }
            if (moved.archived || moved.excludeLimit || moved.pendingDelete) {
                put(moved.copy(archived = false, excludeLimit = false, pendingDelete = false))
                updateBucket("archived", from, false); updateBucket("pending", from, false)
                edited = true
            }
        }
        if (edited) changed()
    }
    internal fun clearPending(id: String) = BrinkStorage.transaction(app) {
        entry(id)?.takeIf { it.pendingDelete }?.let { put(it.copy(pendingDelete = false)); updateBucket("pending", id, false) }
    }
    internal fun pendingPage(offset: Int, limit: Int = 32): Pair<List<String>, Int> = BrinkStorage.transaction(app) {
        require(limit in 1..32)
        val result = ArrayList<String>(limit)
        var skip = offset.coerceAtLeast(0)
        var total = 0
        repeat(64) { bucket ->
            val rows = JSONArray(BrinkStorage.read(app, PREFIX + "pending/" + bucket) ?: "[]")
            total += rows.length()
            if (result.size < limit) {
                if (skip >= rows.length()) skip -= rows.length()
                else { for (at in skip until rows.length()) { if (result.size == limit) break; result.add(rows.getString(at)) }; skip = 0 }
            }
        }
        result to if (offset + result.size >= total) 0 else offset + result.size
    }
    private fun entries(): Sequence<BrinkArchiveEntry> = sequence {
        val total = count()
        repeat((total + PAGE - 1) / PAGE) { page ->
            val ids = JSONArray(BrinkStorage.read(app, PREFIX + "ids/" + page) ?: error("Missing archive index page"))
            repeat(ids.length()) { entry(ids.getString(it))?.let { value -> yield(value) } }
        }
    }
    fun export(knownEpisode: (String) -> Boolean = { true }, knownShow: (String) -> Boolean = { true }): JSONObject = BrinkStorage.transaction(app) {
        val rows = JSONArray()
        entries().filter { (it.archived || it.excludeLimit) && knownEpisode(it.id) }.forEach {
            rows.put(JSONObject().put("id", it.id).put("archived", it.archived).put("excludeLimit", it.excludeLimit))
        }
        val shows = JSONObject()
        showSettings().filterKeys(knownShow).forEach { (id, settings) -> shows.put(id, overridesJson(settings)) }
        JSONObject().put("version", 1).put("settings", settingsJson(settings())).put("shows", shows).put("entries", rows)
    }
    fun restore(document: JSONObject) = BrinkStorage.transaction(app) {
        validate(document)
        val previousRevision = revision()
        BrinkStorage.removeArchiveRecords(app)
        check(prefs.commitChanges { clear().putLong("revision", previousRevision) })
        if (document.length() > 0) {
            check(prefs.commitChanges { putString("settings", document.getJSONObject("settings").toString())
                .putString("shows", document.getJSONObject("shows").toString()) })
            val now = System.currentTimeMillis()
            val completed = BrinkStorage.preferences(app, "brink-progress").getStringSet("completed", emptySet()).orEmpty()
            val rows = document.getJSONArray("entries")
            repeat(rows.length()) {
                val row = rows.getJSONObject(it)
                val value = BrinkArchiveEntry(row.getString("id"), row.getBoolean("archived"), now,
                    interaction = now, excludeLimit = row.getBoolean("excludeLimit"),
                    completed = if (row.getString("id") in completed) now else 0)
                put(value); if (value.archived) updateBucket("archived", value.id, true)
            }
        }
        changed()
    }
    companion object {
        internal const val FAMILY = "brink-retention"
        private const val PREFIX = "archive-v1/"
        private const val PAGE = 128
        internal fun settingsJson(value: BrinkRetentionSettings) = JSONObject()
            .put("played", value.played.name)
            .put("inactive", value.inactive.name)
            .put("includeLiked", value.includeLiked)
            .put("unfinishedOnSwitch", value.unfinishedOnSwitch)
            .put("unfinishedAfter24Hours", value.unfinishedAfter24Hours)
        internal fun overridesJson(value: BrinkRetentionOverrides) = JSONObject().put("episodeLimit", value.episodeLimit).apply {
            value.played?.let { put("played", it.name) }
            value.inactive?.let { put("inactive", it.name) }
            value.unfinishedOnSwitch?.let { put("unfinishedOnSwitch", it) }
            value.unfinishedAfter24Hours?.let { put("unfinishedAfter24Hours", it) }
        }
        internal fun decodeSettings(json: JSONObject): BrinkRetentionSettings {
            require(!json.has("includeLiked") || json.get("includeLiked") is Boolean)
            require(!json.has("unfinishedOnSwitch") || json.get("unfinishedOnSwitch") is Boolean)
            require(!json.has("unfinishedAfter24Hours") || json.get("unfinishedAfter24Hours") is Boolean)
            return BrinkRetentionSettings(
                played = if (json.has("played")) BrinkArchivePlayed.valueOf(json.getString("played")) else BrinkArchivePlayed.Never,
                inactive = if (json.has("inactive")) BrinkArchiveInactive.valueOf(json.getString("inactive")) else BrinkArchiveInactive.Never,
                includeLiked = json.optBoolean("includeLiked", false),
                unfinishedOnSwitch = json.optBoolean("unfinishedOnSwitch", false),
                unfinishedAfter24Hours = json.optBoolean("unfinishedAfter24Hours", false),
            )
        }
        internal fun decodeOverrides(json: JSONObject): BrinkRetentionOverrides {
            if (json.has("episodeLimit")) require(json.get("episodeLimit") is Number && json.getDouble("episodeLimit") == json.getInt("episodeLimit").toDouble())
            require(!json.has("unfinishedOnSwitch") || json.get("unfinishedOnSwitch") is Boolean)
            require(!json.has("unfinishedAfter24Hours") || json.get("unfinishedAfter24Hours") is Boolean)
            return BrinkRetentionOverrides(
                played = json.optString("played").takeIf { it.isNotEmpty() }?.let(BrinkArchivePlayed::valueOf),
                inactive = json.optString("inactive").takeIf { it.isNotEmpty() }?.let(BrinkArchiveInactive::valueOf),
                episodeLimit = json.optInt("episodeLimit", 0),
                unfinishedOnSwitch = if (json.has("unfinishedOnSwitch")) json.getBoolean("unfinishedOnSwitch") else null,
                unfinishedAfter24Hours = if (json.has("unfinishedAfter24Hours")) json.getBoolean("unfinishedAfter24Hours") else null,
            ).validated()
        }
        private fun entryJson(value: BrinkArchiveEntry) = JSONObject().put("id", value.id).put("archived", value.archived).put("seen", value.seen)
            .put("completed", value.completed).put("played", value.played).put("downloaded", value.downloaded)
            .put("interaction", value.interaction).put("excludeLimit", value.excludeLimit).put("pendingDelete", value.pendingDelete)
        private fun decodeEntry(json: JSONObject) = BrinkArchiveEntry(json.getString("id"), json.getBoolean("archived"), json.getLong("seen"),
            json.optLong("completed"), json.optLong("played"), json.optLong("downloaded"), json.optLong("interaction"), json.optBoolean("excludeLimit"), json.optBoolean("pendingDelete"))
        fun validate(document: JSONObject, knownEpisode: (String) -> Boolean = { true }, knownShow: (String) -> Boolean = { true }) {
            if (document.length() == 0) return
            require(document.get("version") is Number && document.getDouble("version") == 1.0) { "Unsupported archive version" }
            decodeSettings(document.getJSONObject("settings"))
            val shows = document.getJSONObject("shows"); require(shows.length() <= 10_000)
            shows.keys().forEach { id -> require(id.isNotBlank() && id.length <= 4096 && knownShow(id)); decodeOverrides(shows.getJSONObject(id)) }
            val rows = document.getJSONArray("entries"); require(rows.length() <= 100_000)
            val ids = HashSet<String>()
            repeat(rows.length()) {
                val row = rows.getJSONObject(it); val id = row.getString("id")
                require(id.isNotBlank() && id.length <= 4096 && knownEpisode(id) && ids.add(id)) { "Unknown or duplicate archive episode" }
                require(row.get("archived") is Boolean && row.get("excludeLimit") is Boolean) { "Invalid archive state" }
            }
        }
    }
}
