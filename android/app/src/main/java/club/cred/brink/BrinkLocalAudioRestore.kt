package club.cred.brink

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Library sync leaves links to recordings kept on this device intact. */
internal class BrinkLocalAudioRestore private constructor(
    private val localIds: Set<String>,
    private val playback: PlaybackSnapshot,
    private val extraLiked: Set<String>,
    private val extraBookmarks: List<JSONObject>,
    private val playlistFiles: Map<String, List<String>>,
    private val progress: ListeningSnapshot,
) {
    fun apply(document: JSONObject): JSONObject = JSONObject().apply {
        document.keys().forEach { put(it, document.get(it)) }
        val liked = getJSONArray("liked")
        val allLiked = (0 until liked.length()).mapTo(linkedSetOf(), liked::getString) + extraLiked
        put("liked", JSONArray(allLiked))
        val bookmarks = getJSONArray("bookmarks")
        put("bookmarks", JSONArray().apply {
            for (index in 0 until bookmarks.length()) put(bookmarks.getJSONObject(index))
            val folders = BrinkBookmarkFolderStore.foldersFromDocument(document).mapTo(HashSet()) { it.id }
            extraBookmarks.forEach { row ->
                if (row.optString(BrinkBookmarkFolderStore.FOLDER_FIELD) !in folders)
                    row.remove(BrinkBookmarkFolderStore.FOLDER_FIELD)
                put(row)
            }
        })
        val playlists = getJSONArray("playlists")
        put("playlists", JSONArray().apply {
            for (index in 0 until playlists.length()) {
                val row = playlists.getJSONObject(index)
                val extra = playlistFiles[row.getString("id")]
                if (extra.isNullOrEmpty()) put(row)
                else {
                    val episodes = row.getJSONArray("episodes")
                    val ids = (0 until episodes.length()).mapTo(linkedSetOf(), episodes::getString) + extra
                    put(JSONObject().put("id", row.getString("id")).put("name", row.getString("name")).put("episodes", JSONArray(ids)))
                }
            }
        })
        val incoming = BrinkProgressPolicy.decode(getJSONObject("progress"))
        val history = (incoming.history.filterNot { it.episodeId in localIds } + progress.history).sortedByDescending { it.lastPlayedAt }
            .take(BrinkProgressPolicy.HISTORY_LIMIT)
        put("progress", BrinkProgressPolicy.encode(incoming.copy(history = history,
            completed = incoming.completed.filterNot { it in localIds }.toSet() + progress.completed,
            resumes = incoming.resumes.filterKeys { it !in localIds } + progress.resumes)))
        val restored = optJSONObject("playback")?.let(PlaybackSnapshot::decode) ?: getJSONArray("queue").let {
            PlaybackSnapshot(null, List(it.length(), it::getString), 0)
        }
        val activeLocal = playback.currentId?.takeIf { it in localIds }
        val current = activeLocal ?: restored.currentId
        val queue = (restored.queue + playback.queue.filter { it in localIds }).distinct().filter { it != current }
        put("queue", JSONArray(queue))
        put("playback", PlaybackSnapshot(current, queue, if (activeLocal == null) restored.positionMs else playback.positionMs).json())
    }

    companion object {
        fun capture(context: Context, incoming: BrinkPreparedBackup): BrinkLocalAudioRestore? {
            if (!BrinkCatalogStore.containsShow(context, "local-files")) return null
            val ids = BrinkCatalogStore.episodeIds(context, "local-files").filterNot(incoming::containsEpisode).toSet()
            if (ids.isEmpty()) return null
            val prefs = BrinkStorage.preferences(context, "brink-native")
            val rawBookmarks = JSONArray(prefs.getString("bookmarks", "[]"))
            val folderStore = BrinkBookmarkFolderStore(context)
            val folderIds = folderStore.folders().mapTo(HashSet()) { it.id }
            val bookmarks = (0 until rawBookmarks.length()).asSequence().map(rawBookmarks::getJSONObject)
                .filter { it.getString("episode") in ids }.map { folderStore.exportMembership(it, folderIds) }.toList()
            val rawPlaylists = JSONArray(prefs.getString("playlists", "[]"))
            val lists = buildMap {
                for (index in 0 until rawPlaylists.length()) {
                    val row = rawPlaylists.getJSONObject(index)
                    val episodes = row.getJSONArray("episodes")
                    val files = (0 until episodes.length()).map(episodes::getString).filter { it in ids }
                    if (files.isNotEmpty()) put(row.getString("id"), files)
                }
            }
            val progress = BrinkProgress(context).snapshot()
            return BrinkLocalAudioRestore(ids, BrinkPlaybackStore(context).snapshot(),
                prefs.getStringSet("liked", emptySet()).orEmpty().filterTo(linkedSetOf()) { it in ids },
                bookmarks, lists, progress.copy(history = progress.history.filter { it.episodeId in ids },
                    completed = progress.completed.filterTo(linkedSetOf()) { it in ids },
                    resumes = progress.resumes.filterKeys { it in ids }))
        }
    }
}
