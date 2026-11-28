package club.cred.brink

import android.content.Context
import android.util.JsonWriter
import org.json.JSONArray
import org.json.JSONObject

/** Three-way merge of account data. The catalog is read in SQLite row order, one episode at a time. */
internal object BrinkCloudLibraryMerge {
    private val keyed = setOf("bookmarks", "playlists", "folders", "smartPlaylists", "liked", "followed",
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
        checkActive: () -> Unit,
    ): BrinkPreparedBackup {
        val fields = metadata(baseline?.metadata, local.metadata, remote.metadata)
        if (preserveLinkedFamilies) {
            for (key in listOf("followed", "liked", "folders", "queue", "playback", "bookmarks", "playlists")) {
                val value = local.metadata.opt(key)
                if (value == null) fields.remove(key) else fields.put(key, value)
            }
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
            JsonWriter(output.writer(Charsets.UTF_8)).use { writer ->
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
                        } else remote.episode(episode) ?: local.episode(episode)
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

    internal fun metadata(base: JSONObject?, local: JSONObject, remote: JSONObject): JSONObject {
        val merged = merge("", base, local, remote, initial = base == null) as JSONObject
        val result = JSONObject()
        merged.keys().forEach { result.put(it, merged.get(it)) }
        normalizeFolders(result, base, local, remote)
        val localQueue = local.optJSONArray("queue")
        val remoteQueue = remote.optJSONArray("queue")
        val useLocal = base != null && (!same(base.opt("queue"), localQueue) ||
            !same(base.opt("playback"), local.opt("playback"))) &&
            (same(base.opt("queue"), remoteQueue) || !same(localQueue, remoteQueue))
        val playbackSource = if (useLocal || remote.optJSONObject("playback") == null) local else remote
        result.put("queue", playbackSource.getJSONArray("queue"))
        if (playbackSource.has("playback")) result.put("playback", playbackSource.getJSONObject("playback"))
        else result.remove("playback")
        result.put("createdAt", System.currentTimeMillis())
        return result
    }

    /** The same show can be moved to different folders on two phones. Preserve one assignment. */
    private fun normalizeFolders(result: JSONObject, base: JSONObject?, local: JSONObject, remote: JSONObject) {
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
            val folder = merge("folder", previous[show], localOwners[show], remoteOwners[show], base == null) as? String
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

    private fun merge(path: String, base: Any?, local: Any?, remote: Any?, initial: Boolean): Any? {
        if (same(local, remote)) return local
        if (!initial && same(local, base)) return remote
        if (!initial && same(remote, base)) return local
        if (local is JSONObject && remote is JSONObject) {
            val old = base as? JSONObject
            return JSONObject().apply {
                (local.keys().asSequence() + remote.keys().asSequence()).distinct().forEach { key ->
                    val child = if (path.isEmpty()) key else "$path.$key"
                    merge(child, old?.opt(key), local.opt(key), remote.opt(key), initial)?.let { put(key, it) }
                }
            }
        }
        if (local is JSONArray && remote is JSONArray && (path in keyed || path in stringSets))
            return mergeItems(path, base as? JSONArray, local, remote, initial)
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
        return local // Concurrent changes to the same value keep the applying phone's intent.
    }

    private val listeningCounters = setOf("progress.total", "listeningStats.listenedMs", "listeningStats.speedSavedMs",
        "listeningStats.trimSavedMs", "listeningStats.skippedMs", "listeningStats.autoSkippedMs")

    private fun isListeningCounter(path: String): Boolean =
        path in listeningCounters || path.startsWith("listeningStats.daily.") || path.startsWith("listeningStats.yearShows.")

    private fun mergeItems(path: String, base: JSONArray?, local: JSONArray, remote: JSONArray, initial: Boolean): JSONArray {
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
            } else merge("$path.item", previous, left, right, initial)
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
