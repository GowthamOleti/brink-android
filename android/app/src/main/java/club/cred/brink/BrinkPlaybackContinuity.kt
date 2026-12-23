package club.cred.brink

import androidx.core.net.toUri

import android.app.DownloadManager
import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.mp3.Mp3Extractor
import org.json.JSONArray
import kotlin.random.Random

/** Rewind on Resume (iPhone three bands, see [BrinkResumeRewind]): rewind more after longer pauses, never before zero. */
internal object BrinkIntelligentResumption {
    fun rewindMs(pausedForMs: Long, settings: BrinkPlaybackSettings = BrinkPlaybackSettings()): Long =
        BrinkResumeRewind.rewindMs(pausedForMs, settings)
    /** Applies only while playback still sits where it was paused; a seek after the pause opts out. */
    fun resumePosition(
        record: BrinkPauseRecord?, currentId: String?, positionMs: Long, nowMs: Long, soughtSincePause: Boolean = false,
        settings: BrinkPlaybackSettings = BrinkPlaybackSettings(),
    ): Long {
        if (soughtSincePause || record == null || currentId == null || record.episodeId != currentId) return positionMs
        if (kotlin.math.abs(record.positionMs - positionMs) > 1_500 || nowMs < record.pausedAtMs) return positionMs
        return (positionMs - rewindMs(nowMs - record.pausedAtMs, settings)).coerceAtLeast(0)
    }
}

internal data class BrinkPauseRecord(val episodeId: String, val positionMs: Long, val pausedAtMs: Long)

/** Device-local pause marker. Kept in its own tiny family so pause/play never rewrites brink-native. */
internal object BrinkPauseRecordStore {
    const val FAMILY = "brink-pause"
    private const val ID = "lastPauseId"; private const val POSITION = "lastPausePosition"; private const val AT = "lastPauseAt"
    fun read(context: Context): BrinkPauseRecord? {
        val prefs = BrinkStorage.preferences(context, FAMILY)
        val id = prefs.getString(ID, null)?.takeIf { it.isNotBlank() && it.length <= 4096 }
        if (id != null) return BrinkPauseRecord(id, prefs.getLong(POSITION, 0).coerceAtLeast(0), prefs.getLong(AT, 0))
        // Seamless one-time fallback for devices upgrading from when the marker lived in brink-native.
        val legacy = BrinkStorage.preferences(context, "brink-native")
        val legacyId = legacy.getString(ID, null)?.takeIf { it.isNotBlank() && it.length <= 4096 } ?: return null
        return BrinkPauseRecord(legacyId, legacy.getLong(POSITION, 0).coerceAtLeast(0), legacy.getLong(AT, 0))
    }
    fun write(context: Context, record: BrinkPauseRecord) {
        BrinkStorage.preferences(context, FAMILY).commitChanges { putString(ID, record.episodeId)
            .putLong(POSITION, record.positionMs).putLong(AT, record.pausedAtMs) }
    }
    fun clear(context: Context) {
        val prefs = BrinkStorage.preferences(context, FAMILY)
        if (prefs.contains(ID) || prefs.contains(POSITION) || prefs.contains(AT)) {
            prefs.commitChanges { remove(ID).remove(POSITION).remove(AT) }
        }
        val legacy = BrinkStorage.preferences(context, "brink-native")
        if (legacy.contains(ID)) legacy.commitChanges { remove(ID).remove(POSITION).remove(AT) }
    }
}

/** MP3 index seeking is slower to open a seek but lands exactly on VBR files; read on the loader thread. */
@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
internal object BrinkExtractors : ExtractorsFactory {
    @Volatile var prioritizeSeekAccuracy = false
    private fun factory() = DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true).apply {
        if (prioritizeSeekAccuracy) setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
    }
    override fun createExtractors(): Array<Extractor> = factory().createExtractors()
    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        factory().createExtractors(uri, responseHeaders)
}

/** Shuffle pre-selects the following episode by moving one random pending row to the top of Up Next. */
internal object BrinkShufflePolicy {
    /** Returns the absolute index to move into [currentIndex] + 1, or null when there is no real choice. */
    fun pick(currentIndex: Int, itemCount: Int, random: Random = Random.Default): Int? {
        val first = currentIndex + 1
        if (currentIndex < 0 || itemCount - first < 2) return null
        return first + random.nextInt(itemCount - first)
    }
}

/** Last list the listener explicitly played from; continuous playback continues within it. */
sealed interface BrinkAutoPlaySource {
    data object None : BrinkAutoPlaySource
    data class Show(val id: String) : BrinkAutoPlaySource
    data class Playlist(val id: String) : BrinkAutoPlaySource
    data class Smart(val id: String) : BrinkAutoPlaySource
    data object Downloads : BrinkAutoPlaySource
    data object Liked : BrinkAutoPlaySource

    fun encode(): String = when (this) {
        None -> "none"; Downloads -> "downloads"; Liked -> "liked"
        is Show -> "show:$id"; is Playlist -> "playlist:$id"; is Smart -> "smart:$id"
    }
    companion object {
        fun decode(raw: String?): BrinkAutoPlaySource {
            if (raw == null || raw.length > 4200) return None
            val id = raw.substringAfter(':', "")
            return when {
                raw == "downloads" -> Downloads
                raw == "liked" -> Liked
                id.isBlank() || id.length > 4096 -> None
                raw.startsWith("show:") -> Show(id)
                raw.startsWith("playlist:") -> Playlist(id)
                raw.startsWith("smart:") -> Smart(id)
                else -> None
            }
        }
        /** Library collections that continue in place; playlists pass their saved IDs explicitly. */
        fun forCollection(title: String): BrinkAutoPlaySource = when (title) {
            "Downloads" -> Downloads
            "Liked" -> Liked
            else -> None
        }
    }
}

internal object BrinkAutoPlaySourceStore {
    private const val KEY = "autoPlaySource"
    fun read(context: Context): BrinkAutoPlaySource = BrinkAutoPlaySource.decode(BrinkStorage.preferences(context, "brink-native").getString(KEY, null))
    fun write(context: Context, source: BrinkAutoPlaySource) {
        BrinkStorage.preferences(context, "brink-native").commitChanges { putString(KEY, source.encode()) }
    }
}

internal object BrinkAutoPlayPolicy {
    /** First eligible episode after [currentId] in [ordered], else wrap to the first eligible other episode. */
    fun nextInOrder(ordered: List<String>, currentId: String?, eligible: (String) -> Boolean): String? {
        val index = currentId?.let(ordered::indexOf) ?: -1
        if (index >= 0) for (i in index + 1 until ordered.size) {
            val id = ordered[i]; if (id != currentId && eligible(id)) return id
        }
        return ordered.firstOrNull { it != currentId && eligible(it) }
    }
}

/** Resolves the next episode on the persistence worker using only lightweight previews. */
internal class BrinkAutoPlaySelector(context: Context) {
    private val app = context.applicationContext
    /**
     * Up Next ran out. Continue the list the listener last played from; with no list, or a show that has
     * left the library, continue the finished episode's own show. A stale show source made autoplay
     * stop silently for every episode started from Up Next or the Inbox.
     */
    fun next(source: BrinkAutoPlaySource, currentId: String?, checkActive: () -> Unit): Episode? =
        nextFrom(continuationSource(source, currentId), currentId, checkActive)

    internal fun continuationSource(source: BrinkAutoPlaySource, currentId: String?): BrinkAutoPlaySource {
        // A deleted playlist is stale too: autoplay stopped silently after the playlist it came from was deleted.
        val stale = source == BrinkAutoPlaySource.None ||
            source is BrinkAutoPlaySource.Show && !BrinkCatalogStore.containsShow(app, source.id) ||
            source is BrinkAutoPlaySource.Playlist && !playlistExists(source.id) ||
            source is BrinkAutoPlaySource.Smart && BrinkCollectionsStore(app).snapshot().smartPlaylists.none { it.id == source.id }
        if (!stale || currentId == null) return source
        val show = BrinkCatalogStore.preview(app, currentId)?.showId?.takeIf { BrinkCatalogStore.containsShow(app, it) }
        return show?.let(BrinkAutoPlaySource::Show) ?: source
    }

    private fun playlistExists(id: String): Boolean {
        val rows = JSONArray(BrinkStorage.preferences(app, "brink-native").getString("playlists", "[]"))
        return (0 until rows.length()).any { rows.getJSONObject(it).optString("id") == id }
    }

    private fun nextFrom(source: BrinkAutoPlaySource, currentId: String?, checkActive: () -> Unit): Episode? {
        if (source == BrinkAutoPlaySource.None) return null
        val native = BrinkStorage.preferences(app, "brink-native")
        val progress = BrinkProgress(app).snapshot()
        val archived = BrinkArchiveStore(app).snapshot()
        val liked = native.getStringSet("liked", emptySet()).orEmpty()
        val downloadRows = BrinkDownloads(app).snapshot().filterValues { it.status == DownloadManager.STATUS_SUCCESSFUL }
        val completed = progress.completed
        fun eligible(id: String) = id !in completed && id !in archived && BrinkCatalogStore.containsEpisode(app, id, excludeLocalFiles = false)
        val id = when (source) {
            BrinkAutoPlaySource.None -> null
            is BrinkAutoPlaySource.Show -> {
                if (!BrinkCatalogStore.containsShow(app, source.id)) return null
                val display = BrinkShowDisplayStore.effective(app, source.id).settings
                val membership = BrinkShowEpisodeQueryContext(completed, archived, liked,
                    progress.resumes.filterValues { it.positionMs > 0 }.keys, downloadRows.keys)
                return BrinkShowEpisodeQueries.nextEpisodeId(display, membership, currentId,
                    BrinkCatalogStore.browseKeys(app, source.id, checkActive), checkActive)
                    ?.let { BrinkCatalogStore.preview(app, it) }
            }
            is BrinkAutoPlaySource.Playlist -> {
                val rows = JSONArray(native.getString("playlists", "[]"))
                val ids = (0 until rows.length()).map { rows.getJSONObject(it) }.firstOrNull { it.optString("id") == source.id }
                    ?.getJSONArray("episodes")?.let { array -> List(array.length()) { array.getString(it) } } ?: return null
                BrinkAutoPlayPolicy.nextInOrder(ids, currentId, ::eligible)
            }
            is BrinkAutoPlaySource.Smart -> {
                val collections = BrinkCollectionsStore(app).snapshot()
                val smart = collections.smartPlaylists.firstOrNull { it.id == source.id } ?: return null
                if (!BrinkPlusAccess.unlocked.value) {
                    BrinkAutoPlayPolicy.nextInOrder(
                        BrinkSmartPlaylistMembershipStore(app).read(smart.id).orEmpty(), currentId, ::eligible)
                } else {
                    // Treat the just-finished episode as unplayed so it keeps its place in the ordering. Its completion saved
                    // the end position, which also made it "in progress", so an Unplayed playlist dropped it and autoplay
                    // restarted from the top of the list.
                    val ctx = BrinkSmartPlaylistContext(native.getStringSet("followed", emptySet()).orEmpty(), collections.folders,
                        completed - setOfNotNull(currentId), progress.resumes.filterValues { it.positionMs > 0 }.keys - setOfNotNull(currentId), downloadRows.keys,
                        liked, System.currentTimeMillis(), archived, BrinkPlaylistGenres.fromCatalog(app))
                    val all = sequence {
                        var offset = 0
                        do {
                            checkActive()
                            val page = BrinkCatalogStore.previewPage(app, offset, 128)
                            yieldAll(page.episodes); offset = page.nextOffset
                        } while (offset < page.total && page.episodes.isNotEmpty())
                    }
                    val ordered = BrinkSmartPlaylistEngine.evaluate(all, smart.rules, ctx, BrinkSmartPlaylistEngine.MAX_RESULTS, checkActive).ids
                    BrinkAutoPlayPolicy.nextInOrder(ordered, currentId, ::eligible)
                }
            }
            BrinkAutoPlaySource.Downloads -> BrinkAutoPlayPolicy.nextInOrder(
                downloadRows.values.sortedByDescending { it.downloadId }.map { it.episodeId }, currentId, ::eligible)
            BrinkAutoPlaySource.Liked -> {
                val ordered = liked.mapNotNull { BrinkCatalogStore.preview(app, it) }
                    .sortedWith(compareByDescending<Episode> { it.publishedAt }.thenBy { it.id }).map { it.id }
                BrinkAutoPlayPolicy.nextInOrder(ordered, currentId, ::eligible)
            }
        }
        checkActive()
        return id?.let { BrinkCatalogStore.preview(app, it) }
    }
}

/**
 * "Always" play over notifications: Brink owns focus with willPauseWhenDucked so the system does not
 * duck, ignores can-duck losses, and still pauses for calls/other media and resumes after transient loss.
 * Call on the player looper only.
 */
internal class BrinkAlwaysPlayFocus(context: Context, private val player: ExoPlayer, private val handler: Handler) {
    private val audio = context.getSystemService(AudioManager::class.java)
    private var enabled = false
    private var held = false
    private var resumeOnGain = false
    private var pausingForFocus = false
    private val abandonLater = Runnable { if (!player.playWhenReady) abandon() }
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA)
            .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
        .setWillPauseWhenDucked(true).setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener({ change -> onFocusChange(change) }, handler).build()

    fun setEnabled(value: Boolean) {
        if (enabled == value) return
        enabled = value
        if (!value) { handler.removeCallbacks(abandonLater); abandon(); resumeOnGain = false }
        else if (player.playWhenReady) acquire()
    }
    fun onPlayWhenReadyChanged(playWhenReady: Boolean) {
        if (!enabled) return
        if (playWhenReady) { handler.removeCallbacks(abandonLater); resumeOnGain = false; if (!held) acquire() }
        else if (pausingForFocus) pausingForFocus = false
        // Brief internal pauses (episode advance) should not hand focus to another app.
        else { handler.removeCallbacks(abandonLater); handler.postDelayed(abandonLater, 1_000) }
    }
    /** An explicit pause during a call must not be undone when the call ends. */
    fun onUserPause() { resumeOnGain = false }
    private fun acquire() {
        held = audio?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (!held && player.playWhenReady) player.pause()
    }
    private fun abandon() { if (held) { audio?.abandonAudioFocusRequest(request); held = false } }
    private fun onFocusChange(change: Int) {
        if (!enabled) return
        when (change) {
            AudioManager.AUDIOFOCUS_GAIN -> { held = true; if (resumeOnGain) { resumeOnGain = false; player.play() } }
            AudioManager.AUDIOFOCUS_LOSS -> { resumeOnGain = false; held = false; if (player.playWhenReady) player.pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (player.playWhenReady) { pausingForFocus = true; resumeOnGain = true; player.pause() }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> Unit // Keep full volume: this is the "Always" choice.
        }
    }
    fun release() { handler.removeCallbacks(abandonLater); abandon(); enabled = false }
}

internal object BrinkAudioFocusPolicy {
    /** Media3 pauses on duck for speech content; neutral content lets Media3 lower the volume instead. */
    fun attributes(mode: BrinkPlayOverNotifications): AudioAttributes = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
        .setContentType(if (mode == BrinkPlayOverNotifications.Duck) C.AUDIO_CONTENT_TYPE_UNKNOWN else C.AUDIO_CONTENT_TYPE_SPEECH).build()
    fun media3HandlesFocus(mode: BrinkPlayOverNotifications): Boolean = mode != BrinkPlayOverNotifications.Always
}

/**
 * Opt-in "cache entire episode while streaming". Reads the stream once through Brink's own caching data
 * source, so it fills exactly the entries the player uses, and stops at three quarters of the bounded cache.
 */
internal object BrinkWholeEpisodeCache {
    private const val WORK = "brink-whole-episode-cache"
    fun request(context: Context, episodeId: String, url: String) {
        if (episodeId.isBlank() || episodeId.length > 4096 || url.length > 8192) return
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit {
            val network = if (BrinkDownloads(app).metered()) androidx.work.NetworkType.CONNECTED else androidx.work.NetworkType.UNMETERED
            val work = androidx.work.OneTimeWorkRequestBuilder<BrinkWholeEpisodeCacheWorker>()
                .setInputData(androidx.work.workDataOf("id" to episodeId, "url" to url))
                .setConstraints(androidx.work.Constraints.Builder().setRequiredNetworkType(network).setRequiresStorageNotLow(true).build())
                .build()
            androidx.work.WorkManager.getInstance(app).enqueueUniqueWork(WORK, androidx.work.ExistingWorkPolicy.REPLACE, work)
        }
    }
    fun cancel(context: Context) {
        val app = context.applicationContext
        BrinkPersistenceExecutor.submit { androidx.work.WorkManager.getInstance(app).cancelUniqueWork(WORK) }
    }
}

@androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
class BrinkWholeEpisodeCacheWorker(context: Context, parameters: androidx.work.WorkerParameters) : androidx.work.CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        val id = inputData.getString("id") ?: return@withContext Result.failure()
        val url = inputData.getString("url")?.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }
            ?: return@withContext Result.failure()
        val app = applicationContext
        if (BrinkDownloads(app).lookup(id)?.status == DownloadManager.STATUS_SUCCESSFUL) return@withContext Result.success()
        val cap = BrinkAudioCachePolicy.budget(BrinkDeviceProfile.from(app).constrained) * 3 / 4
        val source = BrinkAudioCache.writerDataSource(app, BrinkRedirectMemoDataSource.Factory(app, androidx.media3.datasource.DefaultDataSource.Factory(app)))
            ?: return@withContext Result.success()
        val spec = androidx.media3.datasource.DataSpec.Builder().setUri(url.toUri()).setKey(id).setLength(cap).build()
        val writer = androidx.media3.datasource.cache.CacheWriter(
            source,
            spec,
            ByteArray(64 * 1024),
            androidx.media3.datasource.cache.CacheWriter.ProgressListener { _, bytesCached, _ ->
                if (isStopped || bytesCached >= cap) throw java.io.InterruptedIOException("Whole-episode cache budget reached")
            },
        )
        try {
            writer.cache()
            Result.success()
        } catch (_: java.io.InterruptedIOException) {
            Result.success()
        } catch (_: java.io.IOException) {
            Result.failure()
        }
    }
}
