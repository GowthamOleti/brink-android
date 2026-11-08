package club.cred.brink

import android.app.DownloadManager
import android.content.Context
import android.util.JsonReader
import java.io.StringReader

/** Maintenance reads one bounded page, never constructs a second library graph or episode bodies. */
internal object BrinkDownloadPlaylistCandidates {
    data class Page(val episodes: List<Episode>, val next: Int)
    fun page(context: Context, key: String, offset: Int, downloads: Map<String, OfflineDownload>): Page {
        if (key.startsWith("manual:")) {
            val wanted = key.removePrefix("manual:")
            val ids = ArrayList<String>(128)
            var total = 0
            JsonReader(StringReader(BrinkStorage.preferences(context, "brink-native").getString("playlists", "[]")!!)).use { reader ->
                reader.beginArray()
                while (reader.hasNext()) {
                    // Retain at most 128 IDs while streaming each object, tolerating any field order.
                    var id = ""; var count = 0; val retained = ArrayList<String>(128)
                    reader.beginObject()
                    while (reader.hasNext()) when (reader.nextName()) {
                        "id" -> id = reader.nextString()
                        "episodes", "episodeIds" -> { reader.beginArray(); while (reader.hasNext()) {
                            val episode = reader.nextString()
                            if (count >= offset && retained.size < 128) retained.add(episode)
                            count++
                        }; reader.endArray() }
                        else -> reader.skipValue()
                    }
                    reader.endObject()
                    if (id == wanted) { ids.addAll(retained); total = count }
                }
                reader.endArray()
            }
            return Page(ids.asSequence().filter { it !in downloads && !BrinkArchiveStore(context).isArchived(it) }.mapNotNull { BrinkCatalogStore.preview(context, it) }.toList(), if (offset + ids.size >= total) 0 else offset + ids.size)
        }
        if (!key.startsWith("smart:")) return Page(emptyList(), 0)
        val collections = BrinkCollectionsStore(context).snapshot()
        val playlist = collections.smartPlaylists.firstOrNull { it.id == key.removePrefix("smart:") } ?: return Page(emptyList(), 0)
        val page = BrinkCatalogStore.previewPage(context, offset, 128)
        val contextRules = ruleContext(context, page.episodes.mapTo(HashSet()) { it.id }, collections, downloads)
        val matched = BrinkSmartPlaylistEngine.evaluate(page.episodes.asSequence().filter { it.id !in downloads && !BrinkArchiveStore(context).isArchived(it.id) }, playlist.rules, contextRules, 10).episodes
        return Page(matched, if (page.nextOffset >= page.total) 0 else page.nextOffset)
    }
    /** Recheck after the publisher HEAD probe, against current rules and membership in the same writer transaction. */
    fun contains(context: Context, key: String, episodeId: String): Boolean {
        if (key.startsWith("manual:")) {
            val wanted = key.removePrefix("manual:")
            JsonReader(StringReader(BrinkStorage.preferences(context, "brink-native").getString("playlists", "[]")!!)).use { reader ->
                reader.beginArray()
                while (reader.hasNext()) {
                    var id = ""; var found = false
                    reader.beginObject()
                    while (reader.hasNext()) when (reader.nextName()) {
                        "id" -> id = reader.nextString()
                        "episodes", "episodeIds" -> { reader.beginArray(); while (reader.hasNext()) {
                            if (reader.nextString() == episodeId) found = true
                        }; reader.endArray() }
                        else -> reader.skipValue()
                    }
                    reader.endObject()
                    if (id == wanted) return found
                }
                reader.endArray()
            }
            return false
        }
        if (!key.startsWith("smart:")) return false
        val collections = BrinkCollectionsStore(context).snapshot()
        val playlist = collections.smartPlaylists.firstOrNull { it.id == key.removePrefix("smart:") } ?: return false
        val episode = BrinkCatalogStore.preview(context, episodeId) ?: return false
        val download = BrinkDownloads(context).lookup(episodeId)
        val rules = ruleContext(context, setOf(episodeId), collections, if (download == null) emptyMap() else mapOf(episodeId to download))
        return BrinkSmartPlaylistEngine.evaluate(sequenceOf(episode), playlist.rules, rules, 1).episodes.isNotEmpty()
    }
    private fun ruleContext(context: Context, pageIds: Set<String>, collections: BrinkCollections,
        downloads: Map<String, OfflineDownload>): BrinkSmartPlaylistContext {
        val native = BrinkStorage.preferences(context, "brink-native")
        val progress = BrinkStorage.preferences(context, "brink-progress")
        val inProgress = HashSet<String>()
        // Resume metadata may be long-lived. Stream it once; retain only membership for this page.
        JsonReader(StringReader(progress.getString(if (progress.contains("resumes")) "resumes" else "history", "[]")!!)).use { reader ->
            reader.beginArray(); while (reader.hasNext()) {
                var id = ""; var position = 0L
                reader.beginObject(); while (reader.hasNext()) when (reader.nextName()) {
                    "episode", "id" -> id = reader.nextString()
                    "position" -> position = reader.nextLong()
                    else -> reader.skipValue()
                }; reader.endObject()
                if (id in pageIds && position > 0) inProgress.add(id)
            }; reader.endArray()
        }
        return BrinkSmartPlaylistContext(native.getStringSet("followed", emptySet()).orEmpty(), collections.folders,
            progress.getStringSet("completed", emptySet()).orEmpty(), inProgress,
            downloads.filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys,
            native.getStringSet("liked", emptySet()).orEmpty(), System.currentTimeMillis(), pageIds.asSequence().filter { BrinkArchiveStore(context).isArchived(it) }.toSet())
    }

}
