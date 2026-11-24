package club.cred.brink

import android.content.Context
import android.net.Uri
import java.io.File
import java.nio.file.Files

/** Runs on the ordered writer, including when the Activity is absent. Never reads rich bodies. */
internal object BrinkLocalFileCleanup {
    const val PAGE_SIZE = 32
    private const val CURSOR = "localFileCleanupCursor"

    internal fun ownedFile(root: File, uri: String): File? = runCatching {
        val source = Uri.parse(uri)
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
        if (removed.isNotEmpty()) BrinkCatalogStore.removeLocalEpisodes(context, removed)
        check(prefs.edit().putInt(CURSOR, if (page.nextOffset >= page.total) 0 else (page.nextOffset - removed.size).coerceAtLeast(0)).commit())
        return page.nextOffset < page.total
    }
}
