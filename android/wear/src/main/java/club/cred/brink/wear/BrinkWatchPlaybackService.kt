package club.cred.brink.wear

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
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest

/**
 * Plays episodes saved on the watch. Controllers may only name a saved episode ID; the service resolves it
 * to the app-private file, so no controller can make the watch stream an arbitrary URI.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class BrinkWatchPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var boost: android.media.audiofx.LoudnessEnhancer? = null
    private var audioSessionId = C.AUDIO_SESSION_ID_UNSET
    private val main = Handler(Looper.getMainLooper())
    private val library by lazy { BrinkWatchApplication.library(this) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var sampleId: String? = null
    private var sampleReplica: String? = null
    private var sampleWall = 0L
    private val sleepTick = object : Runnable {
        override fun run() {
            val deadline = BrinkWatchControls.timer(this@BrinkWatchPlaybackService)
            if (BrinkWatchControlPolicy.expired(deadline, System.currentTimeMillis())) {
                session?.player?.pause()
                BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit().remove("sleepUntil").apply()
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
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                BrinkWatchPlaybackPresence.value = BrinkWatchPlaybackPresence.Value(player.currentMediaItem?.mediaId, isPlaying)
                main.removeCallbacks(checkpoint)
                if (isPlaying) {
                    player.currentMediaItem?.let { item ->
                        if (library.find(item.mediaId)?.replica == item.mediaMetadata.extras?.getString("brink.watch.replica")) {
                            library.beginPlayback(item.mediaId)
                            sampleId = item.mediaId; sampleReplica = library.find(item.mediaId)?.replica
                            sampleWall = android.os.SystemClock.elapsedRealtime()
                        }
                    }
                    main.postDelayed(checkpoint, CHECKPOINT_MS)
                } else save()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    save(completing = true)
                    player.currentMediaItem?.let { item -> if (library.find(item.mediaId)?.replica == item.mediaMetadata.extras?.getString("brink.watch.replica")) library.markCompleted(item.mediaId) }
                    if (BrinkWatchControls.timer(this@BrinkWatchPlaybackService) == -1L) {
                        player.pause(); BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit().remove("sleepUntil").apply()
                    }
                }
            }
            override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit().putFloat("speed", playbackParameters.speed).apply()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { save() }
            override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
                if (oldPosition.mediaItem?.mediaId != newPosition.mediaItem?.mediaId)
                    oldPosition.mediaItem?.let { record(it, oldPosition.positionMs, continuing = false) }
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
                    BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit().putBoolean("trim", effects.first).putBoolean("boost", effects.second).apply()
                    player.skipSilenceEnabled = effects.first
                    applyBoost()
                    return Futures.immediateFuture(androidx.media3.session.SessionResult(androidx.media3.session.SessionResult.RESULT_SUCCESS))
                }
                val minutes = BrinkWatchControls.parse(args)
                val ok = controller.uid == android.os.Process.myUid() && command.customAction == BrinkWatchControls.SLEEP && minutes != null
                if (ok) {
                    BrinkWatchControls.preferences(this@BrinkWatchPlaybackService).edit()
                        .putLong("sleepUntil", BrinkWatchControlPolicy.deadline(requireNotNull(minutes), System.currentTimeMillis())).apply()
                    main.removeCallbacks(sleepTick); main.post(sleepTick)
                }
                return Futures.immediateFuture(androidx.media3.session.SessionResult(if (ok) androidx.media3.session.SessionResult.RESULT_SUCCESS
                    else androidx.media3.session.SessionError.ERROR_BAD_VALUE))
            }
            override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                Futures.immediateFuture(mediaItems.mapNotNull { resolve(it.mediaId) }.toMutableList())
        }).build()
        scope.launch {
            var applied: Pair<String, Long>? = null
            library.entries.collectLatest { entries ->
                val item = player.currentMediaItem ?: return@collectLatest
                val replica = item.mediaMetadata.extras?.getString("brink.watch.replica")
                val entry = entries.firstOrNull { it.id == item.mediaId && it.replica == replica }
                if (entry == null) { player.pause(); player.clearMediaItems(); return@collectLatest }
                val version = entry.replica to entry.appliedVersion
                if (version != applied) {
                    applied = version
                    if (!player.playWhenReady) player.seekTo(entry.resumeMs)
                }
            }
        }
        main.post(sleepTick)
    }

    private fun resolve(id: String): MediaItem? {
        val episode = library.find(id)?.takeIf { it.state == BrinkWatchDownloadState.Ready } ?: return null
        val file = library.audioFile(id).takeIf { it.isFile } ?: return null
        return MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(file))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(episode.title).setArtist(episode.showTitle)
                .setExtras(android.os.Bundle().apply { putString("brink.watch.replica", episode.replica) })
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).build())
            .build()
    }

    private fun save(completing: Boolean = false) {
        val player = session?.player ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        if (player.playbackState == Player.STATE_ENDED && !completing) return
        BrinkWatchPlaybackPolicy.checkpoint(player.currentPosition, player.duration)?.let {
            player.currentMediaItem?.let { item -> record(item, it, continuing = player.isPlaying && !completing) }
        }
    }
    private fun record(item: MediaItem, position: Long, continuing: Boolean) {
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
