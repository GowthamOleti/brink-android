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
        if (!key.startsWith("smart:") || !BrinkPlusAccess.unlocked.value) return Page(emptyList(), 0)
        val collections = BrinkCollectionsStore(context).snapshot()
        val playlist = collections.smartPlaylists.firstOrNull { it.id == key.removePrefix("smart:") } ?: return Page(emptyList(), 0)
        playlist.rules.resultLimit?.let { limit ->
            val rules = ruleContext(context, null, collections, downloads)
            val ranked = BrinkSmartPlaylistEngine.evaluate(BrinkCatalogStore.browsePreviews(context), playlist.rules, rules, limit)
            val start = offset.takeIf { it in ranked.episodes.indices } ?: 0
            val eligible = ranked.episodes.asSequence().drop(start).withIndex()
                .filter { (_, episode) -> episode.id !in downloads && episode.id !in rules.archived }.take(10).toList()
            val next = if (eligible.size < 10) 0 else (start + eligible.last().index + 1).takeIf { it < ranked.episodes.size } ?: 0
            return Page(eligible.map { it.value }, next)
        }
        val page = BrinkCatalogStore.previewPage(context, offset, 128)
        val contextRules = ruleContext(context, page.episodes.mapTo(HashSet()) { it.id }, collections, downloads)
        val matched = BrinkSmartPlaylistEngine.evaluate(page.episodes.asSequence().filter { it.id !in downloads && !BrinkArchiveStore(context).isArchived(it.id) }, playlist.rules, contextRules, 10).episodes
        return Page(matched, if (page.nextOffset >= page.total) 0 else page.nextOffset)
    }
    /** Limited playlists download only their first [limit] episodes in playlist order (manual) or rule order (smart). */
    fun firstEpisodes(context: Context, key: String, limit: Int, downloads: Map<String, OfflineDownload>): List<Episode> {
        val count = limit.coerceIn(1, 100)
        val archive = BrinkArchiveStore(context)
        if (key.startsWith("manual:")) {
            val first = page(context, key, 0, emptyMap()).episodes.take(count)
            return first.filter { it.id !in downloads && !archive.isArchived(it.id) }
        }
        if (!key.startsWith("smart:") || !BrinkPlusAccess.unlocked.value) return emptyList()
        val collections = BrinkCollectionsStore(context).snapshot()
        val playlist = collections.smartPlaylists.firstOrNull { it.id == key.removePrefix("smart:") } ?: return emptyList()
        val all = sequence {
            var offset = 0
            do { val next = BrinkCatalogStore.previewPage(context, offset, 128); yieldAll(next.episodes); offset = next.nextOffset }
            while (offset < next.total && next.episodes.isNotEmpty())
        }
        val rules = ruleContext(context, null, collections, downloads)
        return BrinkSmartPlaylistEngine.evaluate(all, playlist.rules, rules, count).episodes
            .filter { it.id !in downloads && !archive.isArchived(it.id) }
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
        if (!key.startsWith("smart:") || !BrinkPlusAccess.unlocked.value) return false
        val collections = BrinkCollectionsStore(context).snapshot()
        val playlist = collections.smartPlaylists.firstOrNull { it.id == key.removePrefix("smart:") } ?: return false
        val episode = BrinkCatalogStore.preview(context, episodeId) ?: return false
        val downloads = BrinkDownloads(context)
        if (playlist.rules.resultLimit != null) {
            val rules = ruleContext(context, null, collections, downloads.snapshot())
            return BrinkSmartPlaylistEngine.contains(episode, playlist.rules, rules) { shows ->
                shows.asSequence().flatMap { BrinkCatalogStore.browsePreviews(context, it) }
            }
        }
        val download = downloads.lookup(episodeId)
        val rules = ruleContext(context, setOf(episodeId), collections, if (download == null) emptyMap() else mapOf(episodeId to download))
        return BrinkSmartPlaylistEngine.evaluate(sequenceOf(episode), playlist.rules, rules, 1).episodes.isNotEmpty()
    }
    /** [pageIds] null keeps membership for the whole catalogue (limited playlists rank every episode). */
    private fun ruleContext(context: Context, pageIds: Set<String>?, collections: BrinkCollections,
        downloads: Map<String, OfflineDownload>): BrinkSmartPlaylistContext {
        val native = BrinkStorage.preferences(context, "brink-native")
        val progress = BrinkStorage.preferences(context, "brink-progress")
        // Resume points live in progress tables; the store keeps them decoded, so no JSON is streamed.
        val inProgress = BrinkProgress(context).inProgress(pageIds)
        return BrinkSmartPlaylistContext(native.getStringSet("followed", emptySet()).orEmpty(), collections.folders,
            progress.getStringSet("completed", emptySet()).orEmpty(), inProgress,
            downloads.filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys,
            native.getStringSet("liked", emptySet()).orEmpty(), System.currentTimeMillis(),
            pageIds?.asSequence()?.filter { BrinkArchiveStore(context).isArchived(it) }?.toSet() ?: BrinkArchiveStore(context).snapshot(),
            BrinkPlaylistGenres.fromCatalog(context))
    }

}
