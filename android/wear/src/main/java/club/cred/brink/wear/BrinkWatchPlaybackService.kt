package club.cred.brink.wear

import club.cred.brink.BrinkDevices

import androidx.core.net.toUri
import androidx.core.content.edit
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * Resolves episode IDs from the watch's catalog and download library. The app can select a
 * stream, while system controls continue to operate on the active media session.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class BrinkWatchPlaybackService : MediaSessionService() {
    private var liveConnection: Job? = null
    private var releaseLive: Job? = null
    private var session: MediaSession? = null
    private var boost: android.media.audiofx.LoudnessEnhancer? = null
    private var audioSessionId = C.AUDIO_SESSION_ID_UNSET
    private val main = Handler(Looper.getMainLooper())
    private val library by lazy { BrinkWatchApplication.library(this) }
    private val queue by lazy { (application as BrinkWatchApplication).queue }
    private val catalog by lazy { BrinkWatchApplication.catalog(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sampleId: String? = null
    private var sampleReplica: String? = null
    private var sampleWall = 0L
    private var progressClock = 0L
    private var mediaSelection = 0L
    private var syncedPosition: Pair<String, Long>? = null
    private var finishedId: String? = null
    private val sleepTick = object : Runnable {
        override fun run() {
            val deadline = BrinkWatchControls.timer(this@BrinkWatchPlaybackService)
            if (BrinkWatchControlPolicy.expired(deadline, System.currentTimeMillis())) {
                session?.player?.pause()
                BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit { remove("sleepUntil") }
            } else if (deadline > 0) main.postDelayed(this, minOf(1_000L, (deadline - System.currentTimeMillis()).coerceAtLeast(1)))
        }
    }
    private val checkpoint = object : Runnable {
        override fun run() {
            save()
            if (session?.player?.isPlaying == true) main.postDelayed(this, CHECKPOINT_MS)
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class) // setSuppressPlaybackOnUnsuitableOutput is the Wear OS output guard.
    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            .setHandleAudioBecomingNoisy(true)
            // Wear OS: do not play through an unsuitable output; Media3 opens the system output switcher instead.
            .setSuppressPlaybackOnUnsuitableOutput(true)
            .setSeekBackIncrementMs(BrinkWatchPlaybackPolicy.SKIP_BACK_MS)
            .setSeekForwardIncrementMs(BrinkWatchPlaybackPolicy.SKIP_FORWARD_MS)
            .setWakeMode(C.WAKE_MODE_LOCAL)
            .build()
        if (android.os.Build.VERSION.SDK_INT >= 37) setListener(object : MediaSessionService.Listener {
            override fun onForegroundServiceStartNotAllowedException() {
                if (player.playWhenReady && !isPlaybackOngoing) player.pause()
            }
        })
        player.setPlaybackSpeed(BrinkWatchControls.speed(this))
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        player.skipSilenceEnabled = BrinkWatchControls.trim(this)
        player.addAnalyticsListener(object : androidx.media3.exoplayer.analytics.AnalyticsListener {
            override fun onAudioSessionIdChanged(eventTime: androidx.media3.exoplayer.analytics.AnalyticsListener.EventTime, audioSessionId: Int) {
                this@BrinkWatchPlaybackService.audioSessionId = audioSessionId
                applyBoost()
            }
        })
        BrinkWatchCloud.checkpoint = { if (player.isPlaying) save() }
        player.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                releaseLive?.cancel()
                if (playWhenReady && liveConnection?.isActive != true)
                    liveConnection = scope.launch { BrinkWatchCloud.listen(applicationContext) }
                else if (!playWhenReady) releaseLive = scope.launch {
                    kotlinx.coroutines.delay(5_000)
                    liveConnection?.cancel()
                }
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                BrinkWatchPlaybackPresence.value = BrinkWatchPlaybackPresence.Value(player.currentMediaItem?.mediaId, isPlaying)
                main.removeCallbacks(checkpoint)
                if (isPlaying) {
                    syncedPosition = null
                    player.currentMediaItem?.let { item ->
                        if (item.mediaId.startsWith("resume:")) {
                            (application as BrinkWatchApplication).checkpoints.launch {
                                if (catalog.queued(item.mediaId)) catalog.episode(item.mediaId)?.let { episode ->
                                    catalog.remember(episode)
                                    if (catalog.editQueue(episode, "remove")) BrinkWatchCloud.syncNow(this@BrinkWatchPlaybackService)
                                }
                            }
                        }
                        if (library.find(item.mediaId)?.replica == item.mediaMetadata.extras?.getString("brink.watch.replica")) {
                            item.mediaMetadata.extras?.getString("brink.watch.replica")?.let(queue::remove)
                            library.beginPlayback(item.mediaId)
                            sampleId = item.mediaId; sampleReplica = library.find(item.mediaId)?.replica
                            sampleWall = android.os.SystemClock.elapsedRealtime()
                        }
                    }
                    save(immediate = true)
                    main.postDelayed(checkpoint, CHECKPOINT_MS)
                } else save()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    finishedId = player.currentMediaItem?.mediaId
                    save(completing = true)
                    player.currentMediaItem?.let { item -> if (library.find(item.mediaId)?.replica == item.mediaMetadata.extras?.getString("brink.watch.replica")) library.markCompleted(item.mediaId) }
                    val timer = BrinkWatchControls.timer(this@BrinkWatchPlaybackService)
                    if (timer == -1L || BrinkWatchControlPolicy.expired(timer, System.currentTimeMillis())) {
                        player.pause(); BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit { remove("sleepUntil") }
                    } else if (player.playWhenReady) advanceQueue(player)
                }
            }
            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit { putFloat("speed", playbackParameters.speed) }
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                player.setWakeMode(if (mediaItem?.localConfiguration?.uri?.scheme == "https") C.WAKE_MODE_NETWORK else C.WAKE_MODE_LOCAL)
                BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit {
                    if (mediaItem == null) remove("currentEpisode") else putString("currentEpisode", mediaItem.mediaId)
                }
                save()
            }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                // Replacing a finished item must not overwrite its completed checkpoint with a resume.
                if (finishedId != null && oldPosition.mediaItem?.mediaId == finishedId) {
                    finishedId = null
                    return
                }
                if (oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId)
                    oldPosition.mediaItem?.let { record(it, oldPosition.positionMs, continuing = false) }
                else if (reason == Player.DISCONTINUITY_REASON_SEEK) save(immediate = true)
            }
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, BrinkWatchActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
                MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                    .setAvailableSessionCommands(MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon().apply {
                        if (controller.uid == android.os.Process.myUid()) { add(BrinkWatchControls.command); add(BrinkWatchControls.effectsCommand); add(BrinkWatchControls.resolveCommand) }
                    }.build()).build()

            override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                command: androidx.media3.session.SessionCommand, args: android.os.Bundle): ListenableFuture<androidx.media3.session.SessionResult> {
                if (controller.uid == android.os.Process.myUid() && command.customAction == BrinkWatchControls.RESOLVE) {
                    val id = args.getString("id")
                    val entry = id?.let(library::find)
                    val valid = args.keySet() == setOf("id", "replica", "keepWatch") && entry != null &&
                        entry.replica == args.getString("replica") && args.get("keepWatch") is Boolean
                    if (valid) {
                        val keep = args.getBoolean("keepWatch")
                        if (!keep && player.currentMediaItem?.mediaId == id) player.pause()
                        library.resolveConflict(requireNotNull(id), keep)
                    }
                    return Futures.immediateFuture(androidx.media3.session.SessionResult(if (valid) androidx.media3.session.SessionResult.RESULT_SUCCESS else androidx.media3.session.SessionError.ERROR_BAD_VALUE))
                }
                if (controller.uid == android.os.Process.myUid() && command.customAction == BrinkWatchControls.EFFECTS) {
                    val effects = BrinkWatchControls.parseEffects(args)
                        ?: return Futures.immediateFuture(androidx.media3.session.SessionResult(androidx.media3.session.SessionError.ERROR_BAD_VALUE))
                    BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit { putBoolean("trim", effects.first).putBoolean("boost", effects.second) }
                    player.skipSilenceEnabled = effects.first
                    applyBoost()
                    return Futures.immediateFuture(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
                }
                val minutes = BrinkWatchControls.parse(args)
                val ok = controller.uid == android.os.Process.myUid() && command.customAction == BrinkWatchControls.SLEEP && minutes != null
                if (ok) {
                    BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit { putLong("sleepUntil", BrinkWatchControlPolicy.deadline(requireNotNull(minutes), System.currentTimeMillis())) }
                    main.removeCallbacks(sleepTick); main.post(sleepTick)
                }
                return Futures.immediateFuture(androidx.media3.session.SessionResult(if (ok) androidx.media3.session.SessionResult.RESULT_SUCCESS
                    else androidx.media3.session.SessionError.ERROR_BAD_VALUE))
            }
            override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> {
                if (controller.uid != android.os.Process.myUid() || mediaItems.size != 1) {
                    return Futures.immediateFuture(mutableListOf())
                }
                mediaSelection++
                val id = mediaItems.single().mediaId
                val result = SettableFuture.create<MutableList<MediaItem>>()
                val job = scope.launch(Dispatchers.IO) {
                    try { result.set(listOfNotNull(resolve(id)).toMutableList()) }
                    catch (cancelled: CancellationException) { result.cancel(false); throw cancelled }
                    catch (error: Exception) { result.setException(error) }
                }
                result.addListener({ if (result.isCancelled) job.cancel() }, { it.run() })
                return result
            }
        }).build()
        val initialSelection = mediaSelection
        val restoreJob = scope.launch {
            val restore = withContext(Dispatchers.IO) {
                val id = BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).getString("currentEpisode", null)
                    ?: return@withContext null
                val item = resolve(id) ?: return@withContext null
                val position = if (id.startsWith("resume:")) catalog.position(id).resumeMs else library.find(id)?.resumeMs ?: 0L
                item to position
            } ?: return@launch
            if (mediaSelection == initialSelection && player.currentMediaItem == null) player.setMediaItem(restore.first, restore.second)
        }
        scope.launch {
            restoreJob.join()
            BrinkDevices.attach(player, "Watch · ${android.os.Build.MODEL}",
                describe = { id -> withContext(Dispatchers.IO) {
                    if (!id.startsWith("resume:")) null else catalog.episode(id)?.let { it.id to it.title.ifBlank { "Episode" } }
                } },
                resolve = { key ->
                    if (withContext(Dispatchers.IO) { catalog.episode(key) } == null) BrinkWatchCloud.sync(applicationContext)
                    withContext(Dispatchers.IO) { key.takeIf { catalog.episode(it)?.id == it && resolve(it) != null } }
                },
                start = { id, position ->
                    val selection = mediaSelection
                    val item = withContext(Dispatchers.IO) { resolve(id) }
                    if (item == null || mediaSelection != selection) false else {
                        mediaSelection++
                        player.setMediaItem(item, position)
                        player.prepare()
                        player.play()
                        player.playWhenReady
                    }
                })
        }
        scope.launch {
            catalog.remoteHistory.collectLatest {
                val id = player.currentMediaItem?.mediaId?.takeIf { it.startsWith("resume:") } ?: return@collectLatest
                if (player.playWhenReady) return@collectLatest
                val selection = mediaSelection
                val before = player.currentPosition
                val remote = withContext(Dispatchers.IO) { catalog.remotePosition(id) } ?: return@collectLatest
                if (player.playWhenReady || selection != mediaSelection || player.currentMediaItem?.mediaId != id ||
                    player.currentPosition != before) return@collectLatest
                syncedPosition = id to remote.resumeMs
                if (before != remote.resumeMs) player.seekTo(remote.resumeMs)
            }
        }
        scope.launch {
            var applied: Pair<String, Long>? = null
            library.entries.collectLatest { entries ->
                val item = player.currentMediaItem ?: return@collectLatest
                val replica = item.mediaMetadata.extras?.getString("brink.watch.replica") ?: return@collectLatest
                val entry = entries.firstOrNull { it.id == item.mediaId && it.replica == replica }
                if (entry == null) { player.pause(); player.clearMediaItems(); return@collectLatest }
                val version = entry.replica to entry.appliedVersion
                if (version != applied) {
                    applied = version
                    if (!player.playWhenReady && !item.mediaId.startsWith("resume:")) player.seekTo(entry.resumeMs)
                }
            }
        }
        main.post(sleepTick)
    }

    private fun advanceQueue(player: ExoPlayer) {
        val selection = mediaSelection
        val head = queue.entries().firstOrNull()
        if (head == null) {
            advanceSharedQueue(player, selection)
            return
        }
        scope.launch {
            val (item, position) = try {
                withContext(Dispatchers.IO) {
                    // Never fall back to a stream when an offline queue entry has gone missing.
                    val item = resolve(head.id)?.takeIf {
                        it.mediaMetadata.extras?.getString("brink.watch.replica") == head.replica
                    } ?: return@withContext null
                    val position = if (head.id.startsWith("resume:")) catalog.position(head.id).resumeMs else head.resumeMs
                    item to position
                } ?: return@launch
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return@launch }
            val timer = BrinkWatchControls.timer(this@BrinkWatchPlaybackService)
            if (selection != mediaSelection || player.playbackState != Player.STATE_ENDED || !player.playWhenReady ||
                !BrinkWatchQueue.canAdvance(head, queue.entries().firstOrNull(), timer, System.currentTimeMillis())) return@launch
            player.setMediaItem(item, position)
            player.prepare()
            player.play()
        }
    }

    private fun advanceSharedQueue(player: ExoPlayer, selection: Long) {
        val previous = player.currentMediaItem ?: return
        if (!previous.mediaId.startsWith("resume:") || !BrinkWatchCloud.connected(this)) return
        val offline = previous.mediaMetadata.extras?.containsKey("brink.watch.replica") == true
        scope.launch {
            val (item, position, revision) = try {
                withContext(Dispatchers.IO) {
                    val revision = catalog.queueRevision.value
                    val head = catalog.sharedQueue().firstOrNull() ?: return@withContext null
                    if (head.id == previous.mediaId) return@withContext null
                    val item = resolve(head.id) ?: return@withContext null
                    Triple(item, catalog.position(head.id).resumeMs, revision)
                } ?: return@launch
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return@launch }
            val timer = BrinkWatchControls.timer(this@BrinkWatchPlaybackService)
            val replica = item.mediaMetadata.extras?.getString("brink.watch.replica")
            if (selection != mediaSelection || player.playbackState != Player.STATE_ENDED || !player.playWhenReady ||
                catalog.queueRevision.value != revision || queue.entries().isNotEmpty() ||
                (replica != null && library.find(item.mediaId)?.replica != replica) ||
                !BrinkWatchQueue.canAdvanceShared(offline, replica != null, timer, System.currentTimeMillis())) return@launch
            player.setMediaItem(item, position)
            player.prepare()
            player.play()
        }
    }

    private fun resolve(id: String): MediaItem? {
        val saved = library.find(id)?.takeIf { it.state == BrinkWatchDownloadState.Ready && library.audioFile(id).isFile }
        val episode = if (saved == null) catalog.episode(id) ?: return null else null
        val source = if (saved != null) Uri.fromFile(library.audioFile(id)) else requireNotNull(episode).audio.toUri()
        return MediaItem.Builder().setMediaId(id).setUri(source)
            .setMimeType(episode?.mimeType?.takeIf { it.isNotBlank() })
            .setMediaMetadata(MediaMetadata.Builder().setTitle(saved?.title ?: episode?.title).setArtist(saved?.showTitle ?: episode?.podcast?.title)
                .setExtras(android.os.Bundle().apply { saved?.let { putString("brink.watch.replica", it.replica) } })
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).build())
            .build()
    }

    private fun save(completing: Boolean = false, immediate: Boolean = false) {
        val player = session?.player ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        if (!completing && (player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE)) return
        BrinkWatchPlaybackPolicy.checkpoint(player.currentPosition, player.duration)?.let {
            player.currentMediaItem?.let { item -> record(item, it, continuing = player.isPlaying && !completing, completed = completing, immediate = immediate) }
        }
    }
    private fun record(item: MediaItem, position: Long, continuing: Boolean, completed: Boolean = false, immediate: Boolean = false) {
        if (item.mediaId.startsWith("resume:")) {
            // A synced seek (including a completion reset to zero) is not a local replay.
            if (!continuing && !completed && syncedPosition == (item.mediaId to position)) return
            syncedPosition = null
            progressClock = maxOf(System.currentTimeMillis(), progressClock + 1)
            val changedAt = progressClock
            (application as BrinkWatchApplication).checkpoints.launch {
                catalog.record(item.mediaId, position, completed, changedAt)
                if (continuing && !immediate) BrinkWatchCloud.changed(this@BrinkWatchPlaybackService)
                else BrinkWatchCloud.syncNow(this@BrinkWatchPlaybackService)
            }
        }
        val entry = library.find(item.mediaId) ?: return
        if (entry.replica != item.mediaMetadata.extras?.getString("brink.watch.replica")) return
        val now = android.os.SystemClock.elapsedRealtime()
        val elapsed = if (sampleWall > 0 && sampleId == entry.id && sampleReplica == entry.replica) (now - sampleWall).coerceIn(0, 60_000) else 0
        library.recordProgress(entry.id, position, elapsed)
        sampleId = entry.id; sampleReplica = entry.replica; sampleWall = if (continuing) now else 0
    }

    /** A watch's output may not expose the platform effect. Playback remains usable if it is absent. */
    private fun applyBoost() {
        boost?.release(); boost = null
        if (!BrinkWatchControls.boost(this) || audioSessionId == C.AUDIO_SESSION_ID_UNSET || audioSessionId == 0) return
        var effect: android.media.audiofx.LoudnessEnhancer? = null
        try {
            effect = android.media.audiofx.LoudnessEnhancer(audioSessionId)
            effect.setTargetGain(600)
            effect.enabled = true
            boost = effect
        } catch (_: Exception) { effect?.release() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.player?.let(BrinkDevices::detach)
        BrinkWatchCloud.checkpoint = null
        main.removeCallbacks(checkpoint)
        main.removeCallbacks(sleepTick)
        save()
        scope.cancel(); BrinkWatchPlaybackPresence.value = BrinkWatchPlaybackPresence.Value(null, false)
        boost?.release(); boost = null
        session?.run { player.release(); release() }
        session = null
        super.onDestroy()
    }

    private companion object { const val CHECKPOINT_MS = 15_000L }
}

object BrinkWatchPlaybackPolicy {
    const val SKIP_BACK_MS = 10_000L
    const val SKIP_FORWARD_MS = 30_000L

    /** Position worth saving, or null for an unknown/negative clock. Very near the end is left for ENDED to complete. */
    fun checkpoint(positionMs: Long, durationMs: Long): Long? {
        if (positionMs < 0) return null
        return if (durationMs > 0) positionMs.coerceAtMost(durationMs) else positionMs
    }
}
