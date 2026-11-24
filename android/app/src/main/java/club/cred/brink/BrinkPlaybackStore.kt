package club.cred.brink

import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject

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
    fun snapshot(): PlaybackSnapshot = BrinkStorage.transaction(app) {
        BrinkStorage.read(app, "playback")?.let { return@transaction PlaybackSnapshot.decode(JSONObject(it)) }
        val preferences = BrinkStorage.preferences(app, "brink-native")
        val queue = JSONArray(preferences.getString("queue", "[]")).let { rows -> List(rows.length()) { rows.getString(it) } }
        val known = BrinkRepository(app).cachedShows().flatMap { it.episodes }.map { it.id }.toSet()
        PlaybackSnapshot.legacy(queue, BrinkProgress(app).snapshot(), known).also(::save)
    }
    fun save(snapshot: PlaybackSnapshot) { BrinkStorage.write(app, "playback", snapshot.json().toString()) }
    fun advance(previousId: String, previousDuration: Long, elapsed: Long, next: PlaybackSnapshot) = BrinkStorage.transaction(app) {
        if (previousId.isNotEmpty()) BrinkProgress(app).record(previousId, previousDuration, elapsed, completed = true)
        next.currentId?.let { id ->
            if (id in BrinkProgress(app).snapshot().completed) BrinkProgress(app).replay(id)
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

@Suppress("UNUSED_PARAMETER")
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal fun episodeMediaItem(context: Context, episode: Episode, localUri: String? = null): MediaItem =
    // Keep the publisher/imported URI as the durable identity. A download may finish or disappear
    // after this item is queued; BrinkMediaSourceResolver selects the current copy at open time.
    MediaItem.Builder().setMediaId(episode.id).setUri(episode.audio).setCustomCacheKey(episode.id)
        .apply { BrinkMediaTypePolicy.normalize(episode.mimeType).takeIf { it.isNotEmpty() }?.let(::setMimeType) }
        .setMediaMetadata(MediaMetadata.Builder().setTitle(episode.title).setArtist(episode.showTitle)
            .setExtras(android.os.Bundle().apply { putString("brink.showId", episode.showId) })
            .setArtworkUri(Uri.parse(episode.artworkUrl.ifBlank { "android.resource://${context.packageName}/${episode.artwork}" }))
            .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).build()).build()
