package club.cred.brink

import androidx.core.net.toUri

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.session.MediaConstants
import club.cred.brink.thirdparty.PocketCastsAutoBrowsePolicy as Policy
import org.json.JSONArray
import java.time.Instant
import java.time.ZoneOffset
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
        fun deviceActions(state: BrinkDevicesState) = state.peers.flatMap { peer ->
            state.actions(peer).map { action ->
                node("control", "${peer.id}|${peer.rev}|${action.action}|${action.to}") to action
            }
        }.toMap()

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
            .setExtras(android.os.Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, if (artwork == null)
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            })
            .setIsBrowsable(true).setIsPlayable(false).build()).build()
    /** Root tabs carry a white vector icon the host tints; Android Auto and Automotive show it in the tab bar. */
    private fun tab(kind: String, title: String, icon: Int): MediaItem = MediaItem.Builder().setMediaId(node(kind))
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title)
            .setArtworkUri("android.resource://${app.packageName}/drawable/${app.resources.getResourceEntryName(icon)}".toUri())
            .setExtras(android.os.Bundle().apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, if (kind == "podcasts")
                    MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM else MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM)
            })
            .setIsBrowsable(true).setIsPlayable(false).build()).build()
    /**
     * Adds downloaded/downloading badges to one page the car is about to show. Kept out of [children] so Wear
     * and the bounded scans never touch DownloadManager; at most one platform query per returned page.
     */
    fun badged(rows: List<MediaItem>): List<MediaItem> {
        val ids = rows.mapNotNull { item ->
            if (item.mediaMetadata.isPlayable != true) null else parse(item.mediaId)?.takeIf { it.kind == "episode" }?.id
        }
        if (ids.isEmpty()) return rows
        val statuses = runCatching { BrinkDownloads(app).pageStatuses(ids) }.getOrDefault(emptyMap())
        if (statuses.isEmpty()) return rows
        return rows.map { item ->
            val id = parse(item.mediaId)?.takeIf { it.kind == "episode" }?.id ?: return@map item
            val badge = when (statuses[id]) {
                DownloadManager.STATUS_SUCCESSFUL -> MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADED
                DownloadManager.STATUS_PENDING, DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PAUSED ->
                    MediaConstants.EXTRAS_VALUE_STATUS_DOWNLOADING
                else -> return@map item
            }
            item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(android.os.Bundle(item.mediaMetadata.extras ?: android.os.Bundle.EMPTY).apply {
                putLong(MediaConstants.EXTRAS_KEY_DOWNLOAD_STATUS, badge)
            }).build()).build()
        }
    }
    fun root(recent: Boolean = false): MediaItem = rootItem(recent)
    private fun playable(episode: Episode, progress: ListeningSnapshot = BrinkProgress(app).snapshot(), browse: Boolean = true): MediaItem {
        val complete = episode.id in progress.completed
        val position = progress.resumes[episode.id]?.positionMs ?: 0
        val duration = BrinkQueueListeningTime.duration(episode.durationSeconds)
        val extras = android.os.Bundle().apply {
            putInt(MediaConstants.EXTRAS_KEY_COMPLETION_STATUS, if (complete) 2 else if (position > 0) 1 else 0)
            if (complete || duration > 0) putDouble(MediaConstants.EXTRAS_KEY_COMPLETION_PERCENTAGE,
                if (complete) 1.0 else (position.toDouble() / duration).coerceIn(0.0, 1.0))
            putString("brink.showId", episode.showId)
            putLong("brink.durationMs", duration)
        }
        return MediaItem.Builder().setMediaId(node("episode", episode.id)).setMediaMetadata(MediaMetadata.Builder()
            .setTitle(episode.title.take(200)).setArtist(episode.showTitle.take(160)).setSubtitle(episode.showTitle.take(160))
            .setDurationMs(duration.takeIf { it > 0 }).apply {
                if (browse) setSupportedCommands(BrinkCarBrowseAction.commands(episode))
                if (episode.publishedAt > 0) {
                    val date = Instant.ofEpochMilli(episode.publishedAt).atOffset(ZoneOffset.UTC).toLocalDate()
                    setReleaseYear(date.year).setReleaseMonth(date.monthValue).setReleaseDay(date.dayOfMonth)
                }
            }
            .setArtworkUri(BrinkAutoArtworkProvider.episodeUri(app, episode.id)).setExtras(extras)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).setIsBrowsable(false)
            // YouTube videos play only in YouTube's player on the phone screen, never in a car or watch.
            .setIsPlayable(!BrinkYouTubeFeedUrl.isWatch(episode)).build()).build()
    }
    private fun deviceRows(): List<MediaItem> {
        val devices = BrinkDevices.state.value
        return devices.peers.map { peer ->
            val label = if (peer.id == devices.self) "This car" else peer.name
            val row = folder(node("device", peer.id), label)
            row.buildUpon().setMediaMetadata(row.mediaMetadata.buildUpon()
                .setSubtitle(listOf(peer.status(), peer.title).filter(String::isNotBlank).joinToString(" · ")).build()).build()
        }
    }

    private fun controlRows(source: String? = null): List<MediaItem> =
        deviceActions(BrinkDevices.state.value).filterValues { source == null || it.from == source }.map { (id, action) ->
            MediaItem.Builder().setMediaId(id).setMediaMetadata(MediaMetadata.Builder()
                .setTitle(action.label).setIsBrowsable(false).setIsPlayable(false)
                .setSupportedCommands(listOf(BrinkCarBrowseAction.Control.commandId)).build()).build()
        }

    fun item(id: String): MediaItem? {
        if (id == ROOT) return root()
        val parsed = parse(id)
        if (parsed?.kind == "devices") return folder(id, "Devices")
        if (parsed?.kind == "device") return deviceRows().find { it.mediaId == id }
        if (parsed?.kind == "control") return controlRows().find { it.mediaId == id }
        if (parsed != null && parsed.kind != "episode") {
            require(parsed.kind in setOf("recent", "upnext", "releases", "podcasts", "playlists", "library", "folder", "show", "manual", "smart", "downloads", "liked", "history", "continue", "files", "search"))
            return folder(id, "Brink")
        }
        return BrinkCatalogStore.preview(app, parsed?.id ?: id)?.let { playable(it).buildUpon().setMediaId(id).build() }
    }
    private fun canonical(episode: Episode, progress: ListeningSnapshot, allowVideo: Boolean = true): MediaItem {
        val metadata = playable(episode, progress, browse = false).mediaMetadata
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
    internal fun resolveAvailable(ids: List<String>, progress: ListeningSnapshot, allowVideo: Boolean = true): List<MediaItem> {
        require(ids.size in 1..100 && ids.all { it.isNotBlank() && it.length <= 4096 })
        return ids.mapNotNull { id -> BrinkCatalogStore.preview(app, id)?.let { canonical(it, progress, allowVideo) } }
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
            Triple(id, weight, title)
        }.minWithOrNull(compareBy<Triple<String, Int, String>> { it.second }.thenByDescending { it.third.length }.thenBy { it.first })
        if (match != null) {
            val progress = BrinkProgress(app).snapshot()
            val archived = archives.snapshot()
            val candidates = BrinkCatalogStore.showPreviewPage(app, match.first, 0, 128).episodes
                .filter { it.id !in archived && !BrinkYouTubeFeedUrl.isWatch(it) }
            // A spoken episode title alongside a show name takes priority over that show's newest release.
            val words = BrinkSearchPolicy.normalizedText(term)
            val named = if (match.second == 0) null else candidates.asSequence().filter { row ->
                val title = BrinkSearchPolicy.normalizedText(row.title)
                title.isNotBlank() && (title == words || title.length >= 4 && " $words ".contains(" $title "))
            }.maxByOrNull { it.title.length }
            val now = System.currentTimeMillis()
            val episode = named ?: candidates.filter { it.id !in progress.completed && it.publishedAt <= now }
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
        if (offset + consumed < ids.size) result.add(folder(node(kind, source, offset + consumed), app.getString(R.string.brink_ui2_auto_more_podcasts)))
        return result
    }
    // History is capped independently of saved positions. Keep only one window of candidates,
    // using the last inspected episode as the cursor even when its catalog preview is missing.
    private fun unfinished(parent: Node, progress: ListeningSnapshot, archived: Set<String>): List<MediaItem> {
        val current = BrinkPlaybackStore(app).snapshot().currentId
        val after = if (parent.id.isEmpty()) null else progress.resumes[parent.id] ?: return emptyList()
        val newest = compareByDescending<ListeningEntry> { it.lastPlayedAt }.thenBy { it.episodeId }
        val window = java.util.PriorityQueue(129, newest.reversed())
        for (entry in progress.resumes.values) {
            val id = entry.episodeId
            if (entry.positionMs <= 0 || id == current || id in progress.completed || id in archived) continue
            if (after != null && newest.compare(entry, after) <= 0) continue
            if (window.size == 129) {
                if (newest.compare(entry, window.peek()) >= 0) continue
                window.poll()
            }
            window.add(entry)
        }
        val rows = mutableListOf<MediaItem>()
        var size = 0
        val candidates = window.sortedWith(newest)
        var inspected = 0
        val settings by lazy(LazyThreadSafetyMode.NONE) { BrinkPlaybackSettingsStore(app).snapshot() }
        val shows by lazy(LazyThreadSafetyMode.NONE) { BrinkShowPreferencesStore(app) }
        for (entry in candidates) {
            if (inspected == 128 || rows.size == 49) break
            val episode = BrinkCatalogStore.preview(app, entry.episodeId)
            if (episode != null && !BrinkYouTubeFeedUrl.isWatch(episode)) {
                val item = playable(episode, progress)
                val duration = item.mediaMetadata.durationMs ?: 0L
                val row = if (duration > entry.positionMs) {
                    val show = if (settings.adjustRemainingTime) shows.get(episode.showId) else null
                    val speed = if (show?.customPlayback == true) show.speed else settings.speed
                    val left = BrinkPlaybackTimeDisplay.remaining(entry.positionMs, duration, speed, settings)
                    val label = app.getString(R.string.brink_queue_row_time_left, brinkDuration(left))
                    item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon()
                        .setSubtitle("$label · ${episode.showTitle}".take(160)).build()).build()
                } else item
                val cost = bytes(row)
                if (size > 0 && size + cost > 96 * 1024) break
                rows.add(row)
                size += cost
            }
            inspected++
        }
        if (inspected < candidates.size) {
            val cursor = candidates[inspected - 1].episodeId
            rows.add(folder(node("continue", cursor), app.getString(R.string.brink_ui2_auto_more_episodes)))
        }
        return rows
    }

    // One recent pick per followed show, so a daily feed cannot crowd out weekly shows.
    // Each continuation advances within this batch before reading another set of show indexes.
    private fun releases(parent: Node, followed: Set<String>, progress: ListeningSnapshot, archived: Set<String>): List<MediaItem> {
        val now = System.currentTimeMillis()
        val since = now - 14L * 86_400_000
        val current = BrinkPlaybackStore(app).snapshot().currentId
        val ids = followed.asSequence().drop(parent.offset).take(32).toList()
        val picks = ids.mapNotNull { show ->
            if (show == "local-files" || !BrinkCatalogStore.containsShow(app, show)) return@mapNotNull null
            BrinkCatalogStore.carRelease(app, show, since, now) {
                it != current && it !in archived && it !in progress.completed
            }
        }.sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }).drop(parent.part)
        val result = fits(picks.map { playable(it, progress) }).toMutableList()
        val more = when {
            result.size < picks.size -> node("releases", offset = parent.offset, part = parent.part + result.size)
            parent.offset + ids.size < followed.size -> node("releases", offset = parent.offset + ids.size)
            else -> null
        }
        if (more != null) result.add(folder(more, app.getString(R.string.brink_ui2_auto_more_episodes)))
        return result
    }

    fun children(parentId: String, includePlayed: Boolean? = null): List<MediaItem> {
        if (parentId == ROOT) return listOf(
            Triple("upnext", R.string.brink_ui_up_next_f9730e, R.drawable.brink_car_tab_up_next),
            Triple("podcasts", R.string.brink_ui2_podcasts, R.drawable.brink_car_tab_podcasts),
            Triple("playlists", R.string.brink_ui_playlists_dcd0a4, R.drawable.brink_car_tab_playlists),
            Triple("library", R.string.brink_ui_library_dc20b3, R.drawable.brink_car_tab_library),
        ).map { (kind, label, icon) -> tab(kind, app.getString(label), icon) }
        val n = parse(parentId) ?: throw IllegalArgumentException("Unknown browse item")
        val followed = native.getStringSet("followed", emptySet()).orEmpty()
        val saved by lazy(LazyThreadSafetyMode.NONE) { collections.snapshot() }
        when (n.kind) {
            "devices" -> return deviceRows()
            "device" -> return controlRows(n.id)
            "library" -> return (if (BrinkDevices.state.value.peers.size > 1) listOf(folder(node("devices"), "Devices")) else emptyList()) +
                listOf("continue" to app.getString(R.string.brink_ui_continue_listening_7d9d58),
                "releases" to app.getString(R.string.brink_ui_new_episodes_de4d2c),
                "downloads" to app.getString(R.string.brink_ui_downloads_d5fdc1), "liked" to app.getString(R.string.brink_library_liked),
                "history" to app.getString(R.string.brink_ui_history_0e7696), "files" to app.getString(R.string.brink_ui_files_6ce6c5))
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
                if (n.offset.toLong() + consumed < total) result.add(folder(node(n.kind, n.id, n.offset + consumed), app.getString(R.string.brink_ui2_auto_more_podcasts)))
                return result
            }
            "folder" -> return showItems(saved.folders.firstOrNull { it.id == n.id }?.showIds.orEmpty().filter { it in followed }, n.offset, n.kind, n.id)
            "playlists" -> {
                val descriptors = manual().map { node("manual", it.id) to it.name } + saved.smartPlaylists.map { node("smart", it.id) to it.name }
                val result = fits(descriptors.drop(n.offset).take(49).map { folder(it.first, it.second) }).toMutableList()
                if (n.offset.toLong() + result.size < descriptors.size) result.add(folder(node(n.kind, n.id, n.offset + result.size), app.getString(R.string.brink_ui2_auto_more_playlists)))
                return result
            }
        }
        val progress = BrinkProgress(app).snapshot()
        val archived = archives.snapshot()
        if (n.kind == "releases") return releases(n, followed, progress, archived)
        if (n.kind == "continue") return unfinished(n, progress, archived)
        if (n.kind == "search") {
            val query = Policy.validQuery(n.id) ?: return emptyList()
            var offset = n.offset
            // Skip sparse windows without making the shared persistence worker scan an entire library.
            repeat(4) {
                val page = BrinkCatalogStore.previewPage(app, offset)
                val result = ArrayList<MediaItem>(50)
                var bytesUsed = 0
                var next = offset
                for (episode in page.episodes) {
                    if (episode.showId in followed && episode.id !in archived &&
                        (episode.title.contains(query, true) || episode.showTitle.contains(query, true))) {
                        val item = playable(episode, progress)
                        val cost = bytes(item)
                        if (result.size == 49 || result.isNotEmpty() && bytesUsed + cost > 96 * 1024) break
                        result.add(item)
                        bytesUsed += cost
                    }
                    next++
                }
                offset = if (next == offset + page.episodes.size) page.nextOffset else next
                if (offset >= page.total) return result
                if (result.isNotEmpty()) return result + folder(node(n.kind, query, offset), app.getString(R.string.brink_ui2_auto_more_results))
            }
            return listOf(folder(node(n.kind, query, offset), app.getString(R.string.brink_ui2_auto_search_more_episodes)))
        }
        var next: Int
        var total: Int
        val rows: List<Episode>
        val queue = if (n.kind == "upnext") BrinkPlaybackStore(app).snapshot() else null
        var sourceOffsets: Map<String, Int>? = null
        var predicate: (Episode) -> Boolean = { Policy.visible(it.id in progress.completed, it.id in archived) }
        when (n.kind) {
            "recent", "upnext", "liked", "history", "manual", "downloads" -> {
                if (n.kind == "liked") {
                    val likedIds = native.getStringSet("liked", emptySet()).orEmpty().take(2_000)
                    val sorted = BrinkCatalogStore.previews(app, likedIds).filterNotNull()
                        .sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id })
                    total = sorted.size
                    val slice = sorted.drop(n.offset).take(128)
                    sourceOffsets = slice.withIndex().associate { it.value.id to n.offset + it.index + 1 }
                    rows = slice
                    next = n.offset + slice.size
                    predicate = { true }
                } else {
                    val ids = when (n.kind) {
                        "recent" -> Policy.recent(BrinkPlaybackStore(app).snapshot().currentId)
                        "upnext" -> requireNotNull(queue).let { Policy.upNext(it.currentId, it.queue) }
                        "history" -> progress.history.map { it.episodeId }
                        "manual" -> manual().firstOrNull { it.id == n.id }?.episodeIds.orEmpty()
                        else -> BrinkDownloads(app).snapshot().values.filter { it.status == DownloadManager.STATUS_SUCCESSFUL }
                            .sortedByDescending { it.downloadId }.map { it.episodeId }
                    }
                    total = ids.size
                    val slice = ids.asSequence().drop(n.offset).take(128).toList()
                    sourceOffsets = slice.withIndex().associate { it.value to n.offset + it.index + 1 }
                    rows = BrinkCatalogStore.previews(app, slice).filterNotNull()
                    next = n.offset + slice.size
                    if (n.kind != "manual") predicate = { true }
                }
            }
            "show", "files" -> {
                val page = BrinkCatalogStore.showPreviewPage(app, if (n.kind == "files") "local-files" else n.id, n.offset, 128)
                rows = page.episodes; next = page.nextOffset; total = page.total
                if (n.kind == "files" || (includePlayed ?: BrinkLibrarySettingsStore(app).snapshot().carShowPlayed)) predicate = { it.id !in archived }
            }
            "smart" -> {
                val smart = saved.smartPlaylists.firstOrNull { it.id == n.id } ?: return emptyList()
                if (!BrinkPlusAccess.unlocked.value) {
                    val frozen = BrinkSmartPlaylistMembershipStore(app).read(smart.id).orEmpty()
                    val episodes = BrinkCatalogStore.previews(app, frozen.drop(n.offset).take(49)).filterNotNull()
                    val result = fits(episodes.map { playable(it, progress) }).toMutableList()
                    if (result.isNotEmpty() && n.offset + result.size < frozen.size)
                        result.add(folder(node(n.kind, n.id, n.offset + result.size), app.getString(R.string.brink_ui2_auto_more_episodes_in_window)))
                    return result
                }
                val ctx = BrinkSmartPlaylistContext(followed, saved.folders, progress.completed,
                    progress.resumes.filterValues { it.positionMs > 0 }.keys, BrinkDownloads(app).snapshot().filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }.keys,
                    native.getStringSet("liked", emptySet()).orEmpty(), System.currentTimeMillis(), archived, BrinkPlaylistGenres.fromCatalog(app))
                val page = if (smart.rules.resultLimit == null) BrinkCatalogStore.previewPage(app, n.offset) else null
                val candidates = page?.episodes?.asSequence() ?: BrinkCatalogStore.browsePreviews(app)
                val matches = BrinkSmartPlaylistEngine.evaluate(candidates, smart.rules, ctx, smart.rules.resultLimit ?: 128).episodes
                val result = fits(matches.drop(n.part).take(49).map { playable(it, progress) }).toMutableList()
                if (n.part + result.size < matches.size) result.add(folder(node(n.kind, n.id, n.offset, n.part + result.size), app.getString(R.string.brink_ui2_auto_more_episodes_in_window)))
                else if (page != null && page.nextOffset < page.total) result.add(folder(node(n.kind, n.id, page.nextOffset), app.getString(R.string.brink_ui2_auto_next_episode_window)))
                return result
            }
            else -> throw IllegalArgumentException("Unknown browse branch")
        }
        val result = ArrayList<MediaItem>(50)
        var inspected = 0; var size = 0
        for (episode in rows) {
            if (result.size == 49) break
            if (predicate(episode)) {
                val base = playable(episode, progress)
                val item = if (queue == null) base else {
                    val active = episode.id == queue.currentId
                    val group = app.getString(if (active) R.string.brink_ui_now_playing_0906bc else R.string.brink_ui_up_next_f9730e)
                    base.buildUpon().setMediaMetadata(base.mediaMetadata.buildUpon()
                        .setSupportedCommands(if (active) emptyList() else BrinkCarBrowseAction.commands(episode, queued = true))
                        .setExtras(android.os.Bundle(base.mediaMetadata.extras).apply {
                            putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, group)
                        }).build()).build()
                }
                if (size > 0 && size + bytes(item) > 96 * 1024) break
                result.add(item); size += bytes(item)
            }
            inspected++
        }
        if (inspected < rows.size) next = sourceOffsets?.get(rows[inspected - 1].id) ?: (n.offset + inspected)
        if (next < total) result.add(folder(node(n.kind, n.id, next), app.getString(R.string.brink_ui2_auto_more_episodes)))
        return result
    }
    fun search(query: String): List<MediaItem> = Policy.validQuery(query)?.let { children(node("search", it)) }.orEmpty()
}
