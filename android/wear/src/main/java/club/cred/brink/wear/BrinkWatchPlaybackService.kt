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

/**
 * Plays episodes saved on the watch. Controllers may only name a saved episode ID; the service resolves it
 * to the app-private file, so no controller can make the watch stream an arbitrary URI.
 */
class BrinkWatchPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private val main = Handler(Looper.getMainLooper())
    private val library by lazy { BrinkWatchApplication.library(this) }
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
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                main.removeCallbacks(checkpoint)
                if (isPlaying) main.postDelayed(checkpoint, CHECKPOINT_MS) else save()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) player.currentMediaItem?.mediaId?.let(library::markCompleted)
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) { save() }
        })
        val open = PendingIntent.getActivity(this, 0, Intent(this, BrinkWatchActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, player).setSessionActivity(open).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
                Futures.immediateFuture(mediaItems.mapNotNull { resolve(it.mediaId) }.toMutableList())
        }).build()
    }

    private fun resolve(id: String): MediaItem? {
        val episode = library.find(id)?.takeIf { it.state == BrinkWatchDownloadState.Ready } ?: return null
        val file = library.audioFile(id).takeIf { it.isFile } ?: return null
        return MediaItem.Builder().setMediaId(id).setUri(Uri.fromFile(file))
            .setMediaMetadata(MediaMetadata.Builder().setTitle(episode.title).setArtist(episode.showTitle)
                .setMediaType(MediaMetadata.MEDIA_TYPE_PODCAST_EPISODE).build())
            .build()
    }

    private fun save() {
        val player = session?.player ?: return
        val id = player.currentMediaItem?.mediaId ?: return
        if (player.playbackState == Player.STATE_ENDED) return
        BrinkWatchPlaybackPolicy.checkpoint(player.currentPosition, player.duration)?.let { library.savePosition(id, it) }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacks(checkpoint)
        save()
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
