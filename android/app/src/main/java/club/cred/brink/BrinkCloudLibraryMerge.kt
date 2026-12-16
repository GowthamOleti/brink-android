package club.cred.brink

import android.content.Context
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject

/** Three-way merge of account data. The catalog is read in SQLite row order, one episode at a time. */
internal object BrinkCloudLibraryMerge {
    private val keyed = setOf("bookmarks", BrinkBookmarkFolderStore.DOCUMENT_FIELD, "playlists", "folders", "smartPlaylists", "liked", "followed",
        "progress.history", "progress.completed", "progress.resumes", "archive.entries",
        "extras.topics", "extras.publishers", "extras.savedArticles", "listeningStats.playedDays")
    private val stringSets = setOf("liked", "followed", "progress.completed", "extras.topics", "extras.publishers",
        "listeningStats.playedDays", "folders.item.showIds", "playlists.item.episodes", "downloadAutomation.playlists")

    fun prepare(
        context: Context,
        baseline: BrinkPreparedBackup?,
        local: BrinkPreparedBackup,
        remote: BrinkPreparedBackup,
        includesAudio: Boolean,
        preserveLinkedFamilies: Boolean = false,
        preserveQueue: Boolean = preserveLinkedFamilies,
        checkActive: () -> Unit,
    ): BrinkPreparedBackup {
        // Feed identity of a followed show, from either side's header, for the zero-followed guard in [metadata].
        val identities = HashMap<String, String?>()
        // With a linked library this phone keeps its own folders, so same-name folders must not be combined: the
        // references they rewrite would point at a folder this phone does not have.
        val fields = metadata(baseline?.metadata, local.metadata, remote.metadata, combineFolders = !preserveLinkedFamilies) { id ->
            identities.getOrPut(id) { (local.show(id) ?: remote.show(id))?.optString("feedUrl")?.let(BrinkFeedIdentity::key) }
        }
        if (preserveLinkedFamilies) {
            for (key in listOf("followed", "liked", "folders", "queue", "bookmarks", "playlists")) {
                val value = local.metadata.opt(key)
                if (value == null) fields.remove(key) else fields.put(key, value)
            }
        }
        if (preserveQueue) {
            // Account queue edits have their own cursor. Drive may still reconcile the current selection.
            fields.put("queue", local.metadata.optJSONArray("queue") ?: JSONArray())
            fields.optJSONObject("playback")?.let { playback ->
                val current = playback.takeUnless { it.isNull("current") }?.optString("current")
                val queue = JSONArray().apply {
                    ids(local.metadata.optJSONArray("queue")).forEach { if (it != current) put(it) }
                }
                fields.put("queue", queue)
                fields.put("playback", JSONObject().apply {
                    playback.keys().forEach { put(it, playback.get(it)) }
                    put("queue", queue)
                })
            }
        }
        if (preserveLinkedFamilies) {
            normalizeBookmarkFolders(fields)
            val sourceProgress = local.metadata.getJSONObject("progress")
            val mergedProgress = fields.getJSONObject("progress")
            fields.put("progress", JSONObject().apply {
                mergedProgress.keys().forEach { put(it, mergedProgress.get(it)) }
                // Positions have per-episode revision witnesses in the linked library.
                // Detailed listening totals remain part of the Drive recovery version.
                put("resumes", sourceProgress.optJSONArray("resumes") ?: JSONArray())
            })
        }
        return BrinkPreparedBackup.create(context, checkActive, cloudAudio = true) { output ->
            // Buffered so each JSON token is not its own native UTF-8 encode call.
            JsonWriter(output.writer(Charsets.UTF_8).buffered()).use { writer ->
                writer.beginObject()
                fields.keys().forEach { key ->
                    writer.name(key)
                    BrinkBackupJson.writeValue(writer, fields.get(key))
                }
                writer.name("catalog").beginArray()
                val shows = (local.showIds() + remote.showIds().filterNot(local::containsShow)).distinct()
                for (id in shows) {
                    checkActive()
                    val header = remote.show(id) ?: checkNotNull(local.show(id))
                    writer.beginObject()
                    header.keys().forEach { key -> writer.name(key); BrinkBackupJson.writeValue(writer, header.get(key)) }
                    writer.name("episodes").beginArray()
                    for (episode in local.episodeIds(id)) {
                        checkActive()
                        val row = if (id == "local-files") {
                            merge("audio", baseline?.episode(episode), local.episode(episode), remote.episode(episode),
                                initial = baseline == null) as? JSONObject
                        // A feed followed twice keeps one copy of each episode under whichever show last refreshed
                        // it, so the other phone may file the same ID under the other show. Its row names that show.
                        } else remote.episode(episode)?.takeIf { it.optString("showId") == id } ?: local.episode(episode)
                        row?.let { BrinkBackupJson.writeValue(writer, it) }
                    }
                    for (episode in remote.episodeIds(id)) {
                        checkActive()
                        if (local.containsEpisode(episode)) continue
                        val droppedLocally = id == "local-files" && includesAudio && baseline?.containsEpisode(episode) == true
                        if (!droppedLocally) BrinkBackupJson.writeValue(writer, checkNotNull(remote.episode(episode)))
                    }
                    writer.endArray().endObject()
                }
                writer.endArray().endObject()
            }
        }
    }

    /** [feedIdentity] names the feed a followed show ID belongs to, when the headers are at hand (see [guardFollowed]). */
    internal fun metadata(base: JSONObject?, local: JSONObject, remote: JSONObject, combineFolders: Boolean = true,
        feedIdentity: ((String) -> String?)? = null): JSONObject {
        val times = BrinkSyncEditTimes.of(local, remote)
        val merged = merge("", base, local, remote, initial = base == null, times) as JSONObject
        val result = JSONObject()
        merged.keys().forEach { result.put(it, merged.get(it)) }
        feedIdentity?.let { guardFollowed(result, local, remote, it) }
        result.put(BrinkSyncEditTimes.FIELD, times.merged())
        normalizeFolders(result, base, local, remote, times)
        if (combineFolders) combineSameNameFolders(result, remote)
        normalizeBookmarkFolders(result)
        // Up Next and the playhead merge separately. Listening here only moves the position, so it must not undo a
        // queue edit made on another phone, and a queue edit here must not move the other phone's playhead.
        val localQueue = local.optJSONArray("queue")
        val remoteQueue = remote.optJSONArray("queue")
        val baseQueue = base?.opt("queue")
        val localPlayhead = playhead(local)
        val remotePlayhead = playhead(remote)
        val playheadConflict = base != null && remote.optJSONObject("playback") != null && !same(playhead(base), localPlayhead) &&
            !same(playhead(base), remotePlayhead) && !same(localPlayhead, remotePlayhead)
        val playheadFromLocal = if (playheadConflict) times.compareStrict(BrinkSyncEditTimes.PLAYHEAD) <= 0 else
            base != null && !same(playhead(base), localPlayhead)
        val playheadSource = if (playheadFromLocal || remote.optJSONObject("playback") == null) local else remote
        val playback = playheadSource.optJSONObject("playback")
        val current = playback?.takeUnless { it.isNull("current") }?.optString("current")
        val ordered: List<String> = when {
            remoteQueue == null || base == null && remote.optJSONObject("playback") == null -> ids(localQueue)
            base == null -> ids(remoteQueue)
            same(baseQueue, remoteQueue) || same(localQueue, remoteQueue) -> ids(localQueue)
            same(baseQueue, localQueue) -> ids(remoteQueue)
            // Both phones changed Up Next: keep every episode either one added, drop every episode either one removed,
            // and take the order of the phone that edited it last.
            // A base without Up Next (an old file) cannot tell additions from removals: take the newer phone's queue.
            baseQueue !is JSONArray -> if (times.compareStrict(BrinkSyncEditTimes.QUEUE) > 0) ids(remoteQueue) else ids(localQueue)
            else -> mergeQueues(ids(baseQueue), ids(localQueue), ids(remoteQueue),
                remoteFirst = times.compareStrict(BrinkSyncEditTimes.QUEUE) > 0)
        }.let { rows ->
            // The other phone's current episode, when it lost the playhead, waits at the top of Up Next instead of vanishing.
            val displaced = (if (playheadSource === local) remotePlayhead else localPlayhead)
                ?.takeUnless { it.isNull("current") }?.optString("current")?.takeIf { playheadConflict && it.isNotEmpty() && it != current }
            if (displaced == null || displaced in rows) rows else listOf(displaced) + rows
        }
        val queue = JSONArray().apply { ordered.forEach { if (it != current) put(it) } }
        result.put("queue", queue)
        if (playback != null) {
            result.put("playback", JSONObject().apply {
                playback.keys().forEach { key -> put(key, playback.get(key)) }
                put("queue", queue)
            })
        } else result.remove("playback")
        result.put("createdAt", System.currentTimeMillis())
        return result
    }

    /**
     * Two phones that each folded a feed followed twice, before their show headers agreed, can keep different copies;
     * the follow list's three-way merge then takes both removals and the feed would be followed nowhere. Any feed both
     * sides still follow stays followed (see [BrinkDuplicateFollowMerge.guardFollowed]).
     */
    private fun guardFollowed(result: JSONObject, local: JSONObject, remote: JSONObject, identity: (String) -> String?) {
        fun ids(document: JSONObject): Set<String> = document.optJSONArray("followed")?.let { rows ->
            (0 until rows.length()).mapTo(LinkedHashSet()) { rows.getString(it) }
        }.orEmpty()
        val merged = ids(result)
        val guarded = BrinkDuplicateFollowMerge.guardFollowed(ids(local), ids(remote), merged, identity)
        if (guarded.size != merged.size) result.put("followed", JSONArray(guarded.toList()))
    }

    private fun ids(rows: JSONArray?): List<String> =
        if (rows == null) emptyList() else List(rows.length()) { rows.getString(it) }.distinct()

    /**
     * Up Next changed on both phones since they last agreed. An episode either phone removed stays removed and one
     * either phone added is kept, so a phone with a stale queue cannot replace the other's. Order follows the phone
     * that edited last, and the other phone's additions follow in their own order.
     */
    internal fun mergeQueues(base: List<String>, local: List<String>, remote: List<String>, remoteFirst: Boolean): List<String> {
        val baseSet = base.toHashSet(); val localSet = local.toHashSet(); val remoteSet = remote.toHashSet()
        fun kept(id: String) = if (id in baseSet) id in localSet && id in remoteSet else true
        val (first, second) = if (remoteFirst) remote to local else local to remote
        val result = LinkedHashSet<String>()
        first.filterTo(result, ::kept)
        second.filterTo(result, ::kept)
        return result.toList()
    }

    /** The current episode and its position, without the queue the playback snapshot also carries. */
    private fun playhead(document: JSONObject): JSONObject? = document.optJSONObject("playback")?.let { playback ->
        JSONObject().put("current", playback.opt("current")).put("position", playback.opt("position"))
    }

    /**
     * Two phones that each made a folder with the same name, such as a "Technology" folder made on a new phone before its
     * first sync, have two IDs for it, and merging kept both. Show such folders once: the folder with more shows keeps
     * its ID (the account's copy on a tie), takes the other's shows, and every reference to the other ID (smart playlist
     * rules, folder sorts and colours) moves to it.
     */
    private fun combineSameNameFolders(result: JSONObject, remote: JSONObject) {
        val folders = result.optJSONArray("folders") ?: return
        val rows = (0 until folders.length()).map { folders.getJSONObject(it) }
        val remoteIds = remote.optJSONArray("folders")?.let { remoteRows ->
            (0 until remoteRows.length()).mapTo(HashSet()) { remoteRows.getJSONObject(it).getString("id") }
        }.orEmpty()
        val replaced = mutableMapOf<String, String>()
        rows.groupBy { it.getString("name").trim().lowercase(java.util.Locale.ROOT) }.values.filter { it.size > 1 }.forEach { group ->
            val kept = group.maxWith(compareBy({ it.getJSONArray("showIds").length() }, { it.getString("id") in remoteIds }))
            group.filter { it !== kept }.forEach { replaced[it.getString("id")] = kept.getString("id") }
        }
        if (replaced.isEmpty()) return
        val byId = rows.associateBy { it.getString("id") }
        val combined = JSONArray()
        for (row in rows) {
            val id = row.getString("id")
            if (id in replaced) continue
            val shows = linkedSetOf<String>()
            fun take(folder: JSONObject) { val ids = folder.getJSONArray("showIds"); for (i in 0 until ids.length()) shows += ids.getString(i) }
            take(row)
            replaced.filterValues { it == id }.keys.forEach { dropped -> byId[dropped]?.let(::take) }
            combined.put(JSONObject().put("id", id).put("name", row.getString("name")).put("showIds", JSONArray(shows)))
        }
        result.put("folders", combined)
        for (key in result.keys().asSequence().toList()) if (key != "folders") result.put(key, withFolderIds(result.get(key), replaced))
    }

    /** Folder IDs are random UUIDs, so an exact string or key match is a reference to that folder. */
    private fun withFolderIds(value: Any, replaced: Map<String, String>): Any = when (value) {
        is JSONObject -> JSONObject().apply {
            val keys = value.keys().asSequence().toList()
            // A setting already stored for the kept folder wins over the dropped folder's.
            keys.filter { it !in replaced }.forEach { put(it, withFolderIds(value.get(it), replaced)) }
            keys.filter { it in replaced }.forEach { key -> val to = replaced.getValue(key); if (!has(to)) put(to, withFolderIds(value.get(key), replaced)) }
        }
        is JSONArray -> JSONArray().apply { for (i in 0 until value.length()) put(withFolderIds(value.get(i), replaced)) }
        is String -> replaced[value] ?: value
        else -> value
    }

    /** The same show can be moved to different folders on two phones. Preserve one assignment. */
    private fun normalizeFolders(result: JSONObject, base: JSONObject?, local: JSONObject, remote: JSONObject, times: BrinkSyncEditTimes) {
        val folders = result.optJSONArray("folders") ?: return
        fun memberships(document: JSONObject?): Map<String, String> = buildMap {
            val rows = document?.optJSONArray("folders") ?: return@buildMap
            for (i in 0 until rows.length()) {
                val folder = rows.getJSONObject(i)
                val ids = folder.getJSONArray("showIds")
                for (j in 0 until ids.length()) put(ids.getString(j), folder.getString("id"))
            }
        }
        val previous = memberships(base)
        val localOwners = memberships(local)
        val remoteOwners = memberships(remote)
        val available = (0 until folders.length()).map { folders.getJSONObject(it).getString("id") }.toSet()
        val desired = (localOwners.keys + remoteOwners.keys).mapNotNull { show ->
            val folder = merge("folder", previous[show], localOwners[show], remoteOwners[show], base == null, times) as? String
            if (folder != null && folder in available) show to folder else null
        }.toMap()
        val byFolder = desired.entries.groupBy({ it.value }, { it.key })
        val normalized = JSONArray()
        for (i in 0 until folders.length()) {
            val row = folders.getJSONObject(i)
            val id = row.getString("id")
            val old = row.getJSONArray("showIds")
            val assigned = linkedSetOf<String>()
            for (j in 0 until old.length()) {
                val show = old.getString(j)
                if (desired[show] == id) assigned += show
            }
            assigned.addAll(byFolder[id].orEmpty())
            normalized.put(JSONObject().put("id", id).put("name", row.getString("name")).put("showIds", JSONArray(assigned)))
        }
        result.put("folders", normalized)
    }

    private fun merge(path: String, base: Any?, local: Any?, remote: Any?, initial: Boolean,
        times: BrinkSyncEditTimes = BrinkSyncEditTimes.NONE): Any? {
        if (same(local, remote)) return local
        if (!initial && same(local, base)) return remote
        if (!initial && same(remote, base)) return local
        if (local is JSONObject && remote is JSONObject) {
            val old = base as? JSONObject
            return JSONObject().apply {
                (local.keys().asSequence() + remote.keys().asSequence()).distinct().forEach { key ->
                    val child = if (path.isEmpty()) key else "$path.$key"
                    merge(child, old?.opt(key), local.opt(key), remote.opt(key), initial, times)?.let { put(key, it) }
                }
            }
        }
        if (local is JSONArray && remote is JSONArray && (path in keyed || path in stringSets))
            return mergeItems(path, base as? JSONArray, local, remote, initial, times)
        if (isListeningCounter(path) && local is Number && remote is Number) {
            val old = (base as? Number)?.toLong()
            val a = local.toLong()
            val b = remote.toLong()
            return when {
                old == null -> maxOf(a, b)
                a < old || b < old -> minOf(a, b) // An explicit clear wins over a concurrent increment.
                else -> BrinkProgressPolicy.plus(a, b - old)
            }
        }
        if (initial) return remote ?: local
        // A playlist both phones edited keeps every episode either one added and drops what either one removed.
        if (path == "playlists.item.episodes" && local is JSONArray && remote is JSONArray && (base == null || base is JSONArray) &&
            listOf(local, remote, base as JSONArray?).all { rows -> rows == null || (0 until rows.length()).all { rows.opt(it) is String } })
            return JSONArray(mergeQueues(ids(base as JSONArray?), ids(local), ids(remote), remoteFirst = times.remoteNewer(path)))
        // Both phones changed this value since they last agreed: the newer edit wins, and a tie keeps this phone's.
        return if (times.remoteNewer(path)) remote else local
    }

    private val listeningCounters = setOf("progress.total", "listeningStats.listenedMs", "listeningStats.speedSavedMs",
        "listeningStats.trimSavedMs", "listeningStats.skippedMs", "listeningStats.autoSkippedMs")

    private fun isListeningCounter(path: String): Boolean =
        path in listeningCounters || path.startsWith("listeningStats.daily.") || path.startsWith("listeningStats.yearShows.")

    private fun normalizeBookmarkFolders(result: JSONObject) {
        val ids = BrinkBookmarkFolderStore.foldersFromDocument(result).mapTo(HashSet()) { it.id }
        val bookmarks = result.optJSONArray("bookmarks") ?: return
        var cleaned: JSONArray? = null
        for (index in 0 until bookmarks.length()) {
            val row = bookmarks.getJSONObject(index)
            val updated = if (row.optString(BrinkBookmarkFolderStore.FOLDER_FIELD) !in ids)
                BrinkBookmarkFolderStore.withoutFolder(row) else row
            if (cleaned == null && updated !== row) {
                cleaned = JSONArray().apply { for (previous in 0 until index) put(bookmarks.getJSONObject(previous)) }
            }
            cleaned?.put(updated)
        }
        cleaned?.let { result.put("bookmarks", it) }
    }

    private fun mergeItems(path: String, base: JSONArray?, local: JSONArray, remote: JSONArray, initial: Boolean,
        times: BrinkSyncEditTimes): JSONArray {
        fun index(rows: JSONArray?): Map<String, Any> = buildMap {
            if (rows == null) return@buildMap
            for (i in 0 until rows.length()) {
                val item = rows.get(i)
                val id = when (path) {
                    in stringSets -> item as String
                    "bookmarks" -> (item as JSONObject).let { "${it.getString("episode")}\u0000${it.getLong("position")}" }
                    else -> (item as JSONObject).getString("id")
                }
                put(id, item)
            }
        }
        val old = index(base)
        val a = index(local)
        val b = index(remote)
        val keepLocalOrder = initial || a.keys.filter(old::containsKey) != old.keys.filter(a::containsKey)
        val keys = if (keepLocalOrder) a.keys + b.keys else b.keys + a.keys
        val values = keys.mapNotNull { key ->
            val left = a[key]
            val right = b[key]
            val previous = old[key]
            if ((path == "progress.history" || path == "progress.resumes") && left is JSONObject && right is JSONObject &&
                !same(left, previous) && !same(right, previous)) {
                if (left.optLong("at") >= right.optLong("at")) left else right
            } else merge("$path.item", previous, left, right, initial, times)
        }
        val ordered = if (path == "progress.history") values.sortedByDescending { (it as JSONObject).optLong("at") }
            .take(BrinkProgressPolicy.HISTORY_LIMIT) else values
        return JSONArray(ordered)
    }

    private fun same(a: Any?, b: Any?): Boolean = when {
        a === b -> true
        a is Number && b is Number -> a.toString().toBigDecimalOrNull()?.compareTo(b.toString().toBigDecimalOrNull()) == 0
        a is JSONObject && b is JSONObject -> a.length() == b.length() && a.keys().asSequence().all { same(a.opt(it), b.opt(it)) }
        a is JSONArray && b is JSONArray -> a.length() == b.length() && (0 until a.length()).all { same(a.opt(it), b.opt(it)) }
        else -> a == b
    }
}
