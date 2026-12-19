package club.cred.brink

import androidx.core.net.toUri

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

internal data class PlaybackSnapshot(val currentId: String? = null, val queue: List<String> = emptyList(), val positionMs: Long = 0) {
    fun json(): JSONObject = JSONObject().put("version", 1).put("current", currentId ?: JSONObject.NULL)
        .put("queue", JSONArray(queue)).put("position", positionMs)
    companion object {
        fun decode(json: JSONObject): PlaybackSnapshot {
            require(json.opt("version") is Number && json.getInt("version") == 1) { "Unsupported playback snapshot" }
            val current = if (json.isNull("current")) null else (json.get("current") as? String ?: error("Invalid current episode")).also { require(it.isNotBlank()) }
            val entries = json.getJSONArray("queue")
            val queue = List(entries.length()) { (entries.get(it) as? String ?: error("Invalid queued episode")).also { id -> require(id.isNotBlank()) } }
            require(queue.distinct().size == queue.size && current !in queue) { "Invalid playback queue" }
            val value = json.get("position")
            require(value is Number && value.toDouble().isFinite() && value.toDouble() >= 0 &&
                value.toDouble() <= Long.MAX_VALUE.toDouble() && value.toDouble() == value.toLong().toDouble())
            val position = value.toLong()
            require(position >= 0) { "Invalid playback position" }
            return PlaybackSnapshot(current, queue, position)
        }
        fun legacy(queue: List<String>, progress: ListeningSnapshot, known: Set<String>? = null): PlaybackSnapshot {
            val current = progress.history.firstOrNull { it.episodeId !in progress.completed && (known == null || it.episodeId in known) }
            return PlaybackSnapshot(current?.episodeId, queue.distinct().filter { it != current?.episodeId && (known == null || it in known) }, current?.positionMs ?: 0)
        }
    }
}

/** The service owns active-session writes. UI may edit only a detached queue before first playback. */
internal class BrinkPlaybackStore(context: Context) {
    private val app = context.applicationContext
    internal fun existingSnapshot(): PlaybackSnapshot? = BrinkStorage.transaction(app) {
        val document = BrinkStorage.read(app, "playback")?.let(::JSONObject) ?: return@transaction null
        val saved = PlaybackSnapshot.decode(document)
        val generation = document.optString("positionGeneration")
        if (generation.isEmpty()) return@transaction saved
        val position = readPosition()?.takeIf { it.optString("generation") == generation && it.optString("current") == saved.currentId }
        saved.copy(positionMs = position?.optLong("position", saved.positionMs)?.coerceAtLeast(0) ?: saved.positionMs)
    }
    fun snapshot(): PlaybackSnapshot = BrinkStorage.transaction(app) {
        existingSnapshot()?.let { return@transaction it }
        val preferences = BrinkStorage.preferences(app, "brink-native")
        val queue = JSONArray(preferences.getString("queue", "[]")).let { rows -> List(rows.length()) { rows.getString(it) } }
        BrinkRepository(app).cachedHeaders()
        val progress = BrinkProgress(app).snapshot()
        fun known(id: String) = BrinkCatalogStore.containsEpisode(app, id, excludeLocalFiles = false)
        val current = progress.history.firstOrNull { it.episodeId !in progress.completed && known(it.episodeId) }
        PlaybackSnapshot(current?.episodeId, queue.distinct().filter { it != current?.episodeId && known(it) },
            current?.positionMs ?: 0).also(::save)
    }
    fun save(snapshot: PlaybackSnapshot) = BrinkStorage.transaction(app) {
        // The service re-saves the same timeline after every restore and relaunch. Each write stamps a new position
        // generation, which counts as a library edit, so an unchanged timeline would make Google sync publish again.
        val old = runCatching { existingSnapshot() }.getOrNull()
        BrinkNamedQueues.commitMatching(app, snapshot)
        if (old == snapshot) return@transaction
        // Up Next and the playhead merge apart in Google sync, each by its own newest edit.
        if (old?.queue != snapshot.queue) {
            BrinkStorage.markEdited(BrinkSyncEditTimes.QUEUE)
            if (old != null || snapshot.queue.isNotEmpty()) BrinkStorage.onCommit {
                BrinkGoogleSync.playbackChanged(app)
                BrinkWearRemoteUpdates.changed()
            }
        }
        if (old?.currentId != snapshot.currentId || old?.positionMs != snapshot.positionMs) BrinkStorage.markEdited(BrinkSyncEditTimes.PLAYHEAD)
        val document = snapshot.json()
        snapshot.currentId?.let { id ->
            val generation = UUID.randomUUID().toString()
            document.put("positionGeneration", generation)
            writePosition(JSONObject().put("generation", generation).put("current", id).put("position", snapshot.positionMs))
        }
        BrinkStorage.write(app, "playback", document.toString())
        if (old?.queue != snapshot.queue || old?.currentId != snapshot.currentId) BrinkHomeWidgets.refresh(app)
    }

    /** The ordered service writer has already saved the timeline for this episode. */
    fun savePosition(id: String, position: Long): Boolean = BrinkStorage.transaction(app) {
        val document = readPosition()?.takeIf { it.optString("current") == id } ?: return@transaction false
        if (document.optLong("position", -1) != position) writePosition(document.put("position", position))
        true
    }

    fun acceptHandoff(id: String, position: Long): Boolean = BrinkStorage.transaction(app) {
        val timeline = BrinkStorage.read(app, "playback")?.let(::JSONObject) ?: return@transaction false
        if (timeline.optString("current") != id) return@transaction false
        val generation = timeline.optString("positionGeneration")
        if (generation.isEmpty()) save(PlaybackSnapshot.decode(timeline).copy(positionMs = position))
        else writePosition(JSONObject().put("generation", generation).put("current", id).put("position", position))
        true
    }

    /** Never read a stale position left over after detaching the queue. */
    fun positionFor(id: String): Long? = existingSnapshot()?.takeIf { it.currentId == id }?.positionMs

    private fun readPosition(): JSONObject? = BrinkStorage.read(app, "playback-position")?.let(::JSONObject)
    private fun writePosition(document: JSONObject) = BrinkStorage.write(app, "playback-position", document.toString())
    fun advance(previousId: String, previousDuration: Long, elapsed: Long, next: PlaybackSnapshot) = BrinkStorage.transaction(app) {
        if (previousId.isNotEmpty()) {
            BrinkProgress(app).record(previousId, previousDuration, elapsed, completed = true)
            BrinkKeptPlayed.record(app, listOf(previousId))
        }
        next.currentId?.let { id ->
            val progress = BrinkProgress(app)
            if (id in progress.completedIds()) progress.replay(id)
        }
        save(next)
    }
    fun detachedQueue(queue: List<String>) = BrinkStorage.transaction(app) {
        val old = snapshot()
        check(old.currentId == null) { "The playing queue is owned by the playback service" }
        save(old.copy(queue = queue.distinct()))
    }
    fun restore(document: JSONObject) {
        val queue = document.getJSONArray("queue").let { rows -> List(rows.length()) { rows.getString(it) } }
        val catalog = document.getJSONArray("catalog")
        val known = (0 until catalog.length()).flatMap { index ->
            val episodes = catalog.getJSONObject(index).getJSONArray("episodes")
            List(episodes.length()) { episodes.getJSONObject(it).getString("id") }
        }.toSet()
        val playback = document.optJSONObject("playback")
        save(if (playback != null) PlaybackSnapshot.decode(playback).copy(queue = queue)
            else PlaybackSnapshot.legacy(queue, BrinkProgressPolicy.decode(document.getJSONObject("progress")), known))
    }
}

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal fun episodeMediaItem(context: Context, episode: Episode, localUri: String? = null,
    preferPublisherVideo: Boolean = true): MediaItem {
    val alternate = BrinkPublisherVideo.alternate(episode, preferPublisherVideo, !localUri.isNullOrBlank())
    val hls = alternate != null || BrinkPublisherVideo.isHls(episode.audio, episode.mimeType)
    // The stable episode ID still drives queue, progress and bookmarks when the transport changes.
    return MediaItem.Builder().setMediaId(episode.id).setUri(alternate ?: episode.audio)
        .apply {
            if (hls) setMimeType(MimeTypes.APPLICATION_M3U8)
            else {
                setCustomCacheKey(episode.id)
                BrinkMediaTypePolicy.normalize(episode.mimeType).takeIf { it.isNotEmpty() }?.let(::setMimeType)
            }
        }
        .setMediaMetadata(MediaMetadata.Builder().setTitle(episode.title).setArtist(episode.showTitle)
            .setExtras(android.os.Bundle().apply {
                putString("brink.showId", episode.showId)
                if (alternate != null) putBoolean(BrinkPublisherVideo.ITEM_ALTERNATE, true)
                with(BrinkCast) { putArtwork(episode) }
            })
            .setArtworkUri(episode.artworkUrl.ifBlank { "android.resource://${context.packageName}/${episode.artwork}" }.toUri())
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).build()).build()
}

/** Canonical transport selection belongs to the storage executor, including native offline copies. */
internal class BrinkPlaybackMediaItems(context: Context, private val downloads: Lazy<BrinkDownloads> = lazy { BrinkDownloads(context.applicationContext) }) {
    private val app = context.applicationContext
    private val preferences by lazy { BrinkStorage.preferences(app, "brink-native") }

    fun create(episode: Episode, allowVideo: Boolean = true): MediaItem {
        if (episode.publisherHlsUrl == null) return episodeMediaItem(app, episode)
        val preferVideo = allowVideo && !preferences.getBoolean("videoAsAudio", false)
        val offline = if (BrinkPublisherVideo.alternate(episode, preferVideo, hasOfflineCopy = false) != null)
            runCatching { downloads.value.completedCopy(episode.id)?.localUri }.getOrNull() else null
        return episodeMediaItem(app, episode, offline, preferVideo)
    }
}
