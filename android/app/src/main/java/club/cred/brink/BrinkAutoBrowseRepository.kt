package club.cred.brink

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import club.cred.brink.thirdparty.PocketCastsAutoBrowsePolicy as Policy
import org.json.JSONArray
import java.util.Base64

/** Read on a background executor. Every branch reads at most 128 small episode previews. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal class BrinkAutoBrowseRepository(context: Context) {
    private val app = context.applicationContext
    private val native = BrinkStorage.preferences(app, "brink-native")
    private val collections = BrinkCollectionsStore(app)
    private val archives = BrinkArchiveStore(app)
    private val playbackItems = BrinkPlaybackMediaItems(app)
    internal data class Node(val kind: String, val id: String = "", val offset: Int = 0, val part: Int = 0)
    companion object {
        const val ROOT = "brink:auto:v1:root"
        fun rootItem(recent: Boolean = false): MediaItem = MediaItem.Builder()
            .setMediaId(if (recent) node("recent") else ROOT).setMediaMetadata(MediaMetadata.Builder()
                .setTitle("Brink").setIsBrowsable(true).setIsPlayable(false).build()).build()
        internal fun node(kind: String, id: String = "", offset: Int = 0, part: Int = 0): String {
            require(offset >= 0 && part >= 0)
            return "brink:auto:v1:$kind:" + Base64.getUrlEncoder().withoutPadding().encodeToString(id.toByteArray(Charsets.UTF_8)) + ":$offset:$part"
        }
        internal fun parse(raw: String): Node? = runCatching {
            require(raw.length <= 22_000)
            val parts = raw.split(':'); require(parts.size == 7 && parts.take(3) == listOf("brink", "auto", "v1"))
            val offset = parts[5].toInt(); require(offset >= 0)
            val id = String(Base64.getUrlDecoder().decode(parts[4]), Charsets.UTF_8); require(id.length <= 4096)
            Node(parts[3], id, offset, parts[6].toInt().also { require(it in 0..128) })
        }.getOrNull()
    }
    private fun bytes(item: MediaItem): Int = 1024 + 2 * (item.mediaId.length + item.mediaMetadata.artworkUri.toString().length +
        item.mediaMetadata.title.toString().length + item.mediaMetadata.artist.toString().length + item.mediaMetadata.subtitle.toString().length)
    private fun fits(rows: List<MediaItem>): List<MediaItem> {
        var used = 0
        return rows.takeWhile { item -> (used == 0 || used + bytes(item) <= 96 * 1024).also { if (it) used += bytes(item) } }
    }
    private fun folder(id: String, title: String, artwork: Uri? = null): MediaItem = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title.take(160)).setArtworkUri(artwork)
            .setIsBrowsable(true).setIsPlayable(false).build()).build()
    fun root(recent: Boolean = false): MediaItem = rootItem(recent)
    private fun playable(episode: Episode, progress: ListeningSnapshot = BrinkProgress(app).snapshot()): MediaItem {
        val complete = episode.id in progress.completed
        val position = progress.resumes[episode.id]?.positionMs ?: 0
        val extras = android.os.Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, if (complete) 2 else if (position > 0) 1 else 0)
            putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE, if (complete) 1.0 else
                if (episode.durationSeconds > 0) (position / (episode.durationSeconds * 1000.0)).coerceIn(0.0, 1.0) else 0.0)
            putInt("android.media.browse.CONTENT_STYLE_PLAYABLE_HINT", 1)
            putString("brink.showId", episode.showId)
            putLong("brink.durationMs", episode.durationSeconds.coerceAtLeast(0) * 1000)
        }
        return MediaItem.Builder().setMediaId(node("episode", episode.id)).setMediaMetadata(MediaMetadata.Builder()
            .setTitle(episode.title.take(200)).setArtist(episode.showTitle.take(160)).setSubtitle(episode.showTitle.take(160))
            .setArtworkUri(BrinkAutoArtworkProvider.episodeUri(app, episode.id)).setExtras(extras)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).setIsBrowsable(false).setIsPlayable(true).build()).build()
    }
    fun item(id: String): MediaItem? {
        if (id == ROOT) return root()
        val parsed = parse(id)
        if (parsed != null && parsed.kind != "episode") {
            require(parsed.kind in setOf("recent", "upnext", "podcasts", "playlists", "library", "folder", "show", "manual", "smart", "downloads", "liked", "history", "files", "search"))
            return folder(id, "Brink")
        }
        return BrinkCatalogStore.preview(app, parsed?.id ?: id)?.let { playable(it).buildUpon().setMediaId(id).build() }
    }
    private fun canonical(episode: Episode, progress: ListeningSnapshot, allowVideo: Boolean = true): MediaItem {
        val metadata = playable(episode, progress).mediaMetadata
        val showArtwork = if (BrinkCast.artworkUri(episode.artworkUrl) == null && episode.showId != "local-files") {
            BrinkCatalogStore.header(app, episode.showId).optString("artworkUrl")
        } else ""
        val item = playbackItems.create(episode, allowVideo)
        return item.buildUpon().setMediaMetadata(metadata.buildUpon()
            .setExtras(android.os.Bundle(metadata.extras).apply {
                if (item.mediaMetadata.extras?.getBoolean(BrinkPublisherVideo.ITEM_ALTERNATE) == true) putBoolean(BrinkPublisherVideo.ITEM_ALTERNATE, true)
                putBoolean("brink.archived", archives.isArchived(episode.id))
                with(BrinkCast) { putArtwork(episode, showArtwork) }
            }).build()).build()
    }
    fun resolve(ids: List<String>, allowVideo: Boolean = true): List<MediaItem> = BrinkStorage.transaction(app) {
        require(ids.size in 1..100 && ids.all { it.isNotBlank() && it.length <= 22_000 } && ids.distinct().size == ids.size)
        val progress = BrinkProgress(app).snapshot()
        val result = ids.map { raw ->
            val parsed = parse(raw)
            val episode = BrinkCatalogStore.preview(app, raw)
                ?: if (parsed?.kind == "episode") BrinkCatalogStore.preview(app, parsed.id) else null
            canonical(requireNotNull(episode) { "Unavailable episode" }, progress, allowVideo)
        }
        require(result.map { it.mediaId }.distinct().size == result.size)
        result
    }
    /** History restore shares one request-scoped progress snapshot and skips unavailable IDs. */
    internal fun resolveAvailable(ids: List<String>, progress: ListeningSnapshot): List<MediaItem> {
        require(ids.size in 1..100 && ids.all { it.isNotBlank() && it.length <= 4096 })
        return ids.mapNotNull { id -> BrinkCatalogStore.preview(app, id)?.let { canonical(it, progress) } }
    }
    /** Voice first targets followed show headers, so a large unrelated show cannot hide it.
     * Search never refreshes a feed or downloads catalogue bodies while the driver waits. */
    fun voice(query: String, allowVideo: Boolean = false): List<MediaItem> {
        val term = requireNotNull(Policy.validQuery(query)) { "Enter a podcast or episode name" }
        val followed = native.getStringSet("followed", emptySet()).orEmpty()
        val match = followed.asSequence().take(128).filter { BrinkCatalogStore.containsShow(app, it) }.mapNotNull { id ->
            val header = BrinkCatalogStore.header(app, id)
            val title = header.getString("title")
            val weight = when {
                title.equals(term, true) -> 0
                title.contains(term, true) -> 1
                title.isNotBlank() && term.contains(title, true) -> 2
                header.optString("publisher").contains(term, true) -> 3
                else -> return@mapNotNull null
            }
            id to weight
        }.minByOrNull { it.second }?.first
        if (match != null) {
            val progress = BrinkProgress(app).snapshot()
            val episode = BrinkCatalogStore.showPreviewPage(app, match, 0, 128).episodes
                .filter { it.id !in progress.completed && !archives.isArchived(it.id) }
                .maxWithOrNull(compareBy<Episode> { it.publishedAt }.thenBy { it.id })
                ?: throw IllegalArgumentException("No unplayed episode is available in this show's first episode window")
            return listOf(canonical(episode, progress, allowVideo))
        }
        val episode = search(term).firstOrNull { it.mediaMetadata.isPlayable == true }
            ?: throw IllegalArgumentException("No matching local podcast or episode in this search window")
        return resolve(listOf(episode.mediaId), allowVideo)
    }
    private fun manual(): List<Playlist> {
        val rows = JSONArray(native.getString("playlists", "[]"))
        return List(rows.length()) { i -> rows.getJSONObject(i).let { row ->
            val ids = row.getJSONArray("episodes")
            Playlist(row.getString("id"), row.getString("name"), List(ids.length()) { ids.getString(it) })
        } }
    }
    private fun showItems(ids: List<String>, offset: Int, kind: String, source: String): List<MediaItem> {
        val slice = ids.drop(offset).take(49)
        val result = ArrayList<MediaItem>(50)
        var consumed = 0; var size = 0
        for (id in slice) {
            if (!BrinkCatalogStore.containsShow(app, id)) { consumed++; continue }
            val header = BrinkCatalogStore.header(app, id)
            val item = folder(node("show", id), header.getString("title"), BrinkAutoArtworkProvider.showUri(app, id))
            if (size > 0 && size + bytes(item) > 96 * 1024) break
            result.add(item); size += bytes(item); consumed++
        }
        if (offset + consumed < ids.size) result.add(folder(node(kind, source, offset + consumed), "More podcasts"))
        return result
    }
    fun children(parentId: String, includePlayed: Boolean? = null): List<MediaItem> {
        if (parentId == ROOT) return listOf("upnext" to "Up Next", "podcasts" to "Podcasts", "playlists" to "Playlists", "library" to "Library")
            .map { folder(node(it.first), it.second) }
        val n = parse(parentId) ?: throw IllegalArgumentException("Unknown browse item")
        val followed = native.getStringSet("followed", emptySet()).orEmpty()
        val saved = collections.snapshot()
        when (n.kind) {
            "library" -> return listOf("downloads" to "Downloads", "liked" to "Liked", "history" to "History", "files" to "Files")
                .map { folder(node(it.first), it.second) }
            "podcasts" -> {
                val assigned = saved.folders.flatMap { it.showIds }.toHashSet()
                val ids = followed.filter { it !in assigned }
                val total = saved.folders.size + ids.size
                val result = ArrayList<MediaItem>(50)
                var consumed = 0; var size = 0
                for (index in n.offset until minOf(total, (n.offset.toLong() + 49).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())) {
                    val item = if (index < saved.folders.size) saved.folders[index].let { folder(node("folder", it.id), it.name) }
                    else ids[index - saved.folders.size].let { id ->
                        if (BrinkCatalogStore.containsShow(app, id)) folder(node("show", id), BrinkCatalogStore.header(app, id).getString("title"), BrinkAutoArtworkProvider.showUri(app, id)) else null
                    }
                    if (item != null) {
                        if (size > 0 && size + bytes(item) > 96 * 1024) break
                        result.add(item); size += bytes(item)
                    }
                    consumed++
                }
                if (n.offset.toLong() + consumed < total) result.add(folder(node(n.kind, n.id, n.offset + consumed), "More podcasts"))
                return result
            }
            "folder" -> return showItems(saved.folders.firstOrNull { it.id == n.id }?.showIds.orEmpty().filter { it in followed }, n.offset, n.kind, n.id)
            "playlists" -> {
                val descriptors = manual().map { node("manual", it.id) to it.name } + saved.smartPlaylists.map { node("smart", it.id) to it.name }
                val result = fits(descriptors.drop(n.offset).take(49).map { folder(it.first, it.second) }).toMutableList()
                if (n.offset.toLong() + result.size < descriptors.size) result.add(folder(node(n.kind, n.id, n.offset + result.size), "More playlists"))
                return result
            }
        }
        val progress = BrinkProgress(app).snapshot()
        val archived = archives.snapshot()
        var next: Int
        var total: Int
        val rows: List<Episode>
        var sourceOffsets: Map<String, Int>? = null
        var predicate: (Episode) -> Boolean = { Policy.visible(it.id in progress.completed, it.id in archived) }
        when (n.kind) {
            "recent", "upnext", "liked", "history", "manual", "downloads" -> {
                val ids = when (n.kind) {
                    "recent" -> Policy.recent(BrinkPlaybackStore(app).snapshot().currentId)
                    "upnext" -> BrinkPlaybackStore(app).snapshot().let { Policy.upNext(it.currentId, it.queue) }
                    "liked" -> native.getStringSet("liked", emptySet()).orEmpty().sorted()
                    "history" -> progress.history.map { it.episodeId }
                    "manual" -> manual().firstOrNull { it.id == n.id }?.episodeIds.orEmpty()
                    else -> BrinkDownloads(app).snapshot().filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys.sorted()
                }
                total = ids.size
                val slice = ids.asSequence().drop(n.offset).take(128).toList()
                sourceOffsets = slice.withIndex().associate { it.value to n.offset + it.index + 1 }
                rows = slice.mapNotNull { BrinkCatalogStore.preview(app, it) }
                next = n.offset + slice.size
                if (n.kind != "manual") predicate = { true }
            }
            "show", "files" -> {
                val page = BrinkCatalogStore.showPreviewPage(app, if (n.kind == "files") "local-files" else n.id, n.offset, 128)
                rows = page.episodes; next = page.nextOffset; total = page.total
                if (n.kind == "files" || (includePlayed ?: BrinkLibrarySettingsStore(app).snapshot().carShowPlayed)) predicate = { it.id !in archived }
            }
            "smart", "search" -> {
                val page = BrinkCatalogStore.previewPage(app, n.offset, if (n.kind == "search") 127 else 128)
                rows = page.episodes; next = page.nextOffset; total = page.total
                if (n.kind == "search") {
                    val query = Policy.validQuery(n.id) ?: return emptyList()
                    predicate = { it.showId in followed && it.id !in archived && (it.title.contains(query, true) || it.showTitle.contains(query, true)) }
                } else {
                    val smart = saved.smartPlaylists.firstOrNull { it.id == n.id } ?: return emptyList()
                    val ctx = BrinkSmartPlaylistContext(followed, saved.folders, progress.completed,
                        progress.resumes.filterValues { it.positionMs > 0 }.keys, BrinkDownloads(app).snapshot().filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys,
                        native.getStringSet("liked", emptySet()).orEmpty(), System.currentTimeMillis(), archived)
                    val matches = BrinkSmartPlaylistEngine.evaluate(rows.asSequence(), smart.rules, ctx, 128).episodes
                    val result = fits(matches.drop(n.part).take(49).map { playable(it, progress) }).toMutableList()
                    if (n.part + result.size < matches.size) result.add(folder(node(n.kind, n.id, n.offset, n.part + result.size), "More episodes in this window"))
                    else if (next < total) result.add(folder(node(n.kind, n.id, next), "Next episode window"))
                    return result
                }
            }
            else -> throw IllegalArgumentException("Unknown browse branch")
        }
        val result = ArrayList<MediaItem>(50)
        var inspected = 0; var size = 0
        for (episode in rows) {
            if (result.size == 49) break
            if (predicate(episode)) {
                val item = playable(episode, progress)
                if (size > 0 && size + bytes(item) > 96 * 1024) break
                result.add(item); size += bytes(item)
            }
            inspected++
        }
        if (inspected < rows.size) next = sourceOffsets?.get(rows[inspected - 1].id) ?: (n.offset + inspected)
        if (next < total) result.add(folder(node(n.kind, n.id, next), "More episodes"))
        return result
    }
    fun search(query: String): List<MediaItem> = Policy.validQuery(query)?.let { children(node("search", it)) }.orEmpty()
}
