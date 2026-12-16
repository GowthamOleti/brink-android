package club.cred.brink

import androidx.core.net.toUri

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.file.Files

/** Runs on the ordered writer, including when the Activity is absent. Never reads rich bodies. */
internal object BrinkLocalFileCleanup {
    const val PAGE_SIZE = 32
    private const val CURSOR = "localFileCleanupCursor"

    /** Files deleted after playing leave playlists, likes, bookmarks and History, as a manual delete does. */
    internal fun forgetReferences(context: Context, ids: Set<String>) = BrinkStorage.transaction(context) {
        val native = BrinkStorage.preferences(context, "brink-native")
        val liked = native.getStringSet("liked", emptySet()).orEmpty()
        val editor = native.edit()
        var changed = false
        if (liked.any(ids::contains)) { editor.putStringSet("liked", liked - ids); changed = true }
        val playlists = org.json.JSONArray(native.getString("playlists", "[]") ?: "[]")
        for (index in 0 until playlists.length()) {
            val row = playlists.getJSONObject(index)
            val episodes = row.optJSONArray("episodes") ?: continue
            val kept = (0 until episodes.length()).map(episodes::getString).filterNot(ids::contains)
            if (kept.size != episodes.length()) { row.put("episodes", org.json.JSONArray(kept)); changed = true }
        }
        if (changed) check(editor.putString("playlists", playlists.toString()).commit())
        BrinkBookmarksStore(context).removeEpisodes(ids)
        BrinkProgress(context).forget(ids)
    }

    internal fun ownedFile(root: File, uri: String): File? = runCatching {
        val source = uri.toUri()
        if (source.scheme != "file" || !source.authority.isNullOrEmpty()) return null
        val file = File(source.path ?: return null)
        if (Files.isSymbolicLink(file.toPath()) || file.canonicalFile.parentFile != root.canonicalFile) return null
        file
    }.getOrNull()

    fun runOnce(context: Context, completed: Set<String>, protected: Set<String>): Boolean {
        if (!BrinkLibrarySettingsStore(context).snapshot().deleteFileAfterPlaying ||
            !BrinkCatalogStore.containsShow(context, "local-files")) return false
        val prefs = BrinkStorage.preferences(context, "brink-native")
        val page = BrinkCatalogStore.showPreviewPage(context, "local-files", prefs.getInt(CURSOR, 0), PAGE_SIZE)
        val removed = mutableSetOf<String>()
        val audioRoot = File(context.filesDir, "audio")
        val artRoot = File(context.filesDir, "artwork")
        for (episode in page.episodes) {
            if (episode.id !in completed || episode.id in protected || episode.id in BrinkDownloadPlaybackProtection.snapshot()) continue
            val audio = ownedFile(audioRoot, episode.audio) ?: continue
            if (audio.exists() && (!audio.isFile || !audio.delete())) continue
            // An interrupted earlier pass may already have removed the bytes. Retrying is idempotent.
            removed += episode.id
            ownedFile(artRoot, episode.artworkUrl)?.let { if (it.isFile) it.delete() }
        }
        if (removed.isNotEmpty()) {
            BrinkCatalogStore.removeLocalEpisodes(context, removed)
            forgetReferences(context, removed)
        }
        check(prefs.commitChanges { putInt(CURSOR, if (page.nextOffset >= page.total) 0 else (page.nextOffset - removed.size).coerceAtLeast(0)) })
        return page.nextOffset < page.total
    }
}
