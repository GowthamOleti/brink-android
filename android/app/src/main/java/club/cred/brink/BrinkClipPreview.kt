package club.cred.brink

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory

internal enum class BrinkClipPreviewState {
    Idle, Preparing, Playing, Failed;

    val active: Boolean get() = this == Preparing || this == Playing
}

internal fun brinkClipPreviewState(playbackState: Int, isPlaying: Boolean): BrinkClipPreviewState? = when {
    playbackState == Player.STATE_ENDED -> BrinkClipPreviewState.Idle
    isPlaying -> BrinkClipPreviewState.Playing
    playbackState == Player.STATE_BUFFERING -> BrinkClipPreviewState.Preparing
    else -> null
}

/**
 * Plays a clip range once in its own short-lived player. The preview used to run through the main player, so it made
 * the episode current, moved its resume point to the clip and took it out of Up Next. This player never touches the
 * playback session, the queue or progress, and it is released as soon as the range ends or the clip editor closes.
 * Main thread only.
 */
@OptIn(UnstableApi::class)
internal class BrinkClipPreview(context: Context) {
    private val app = context.applicationContext
    private val downloads = lazy { BrinkDownloads(app) }
    private var player: ExoPlayer? = null
    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    private var update: ((BrinkClipPreviewState) -> Unit)? = null
    /** A bookmark's clip pauses rather than ends when paused, so the mini-player can resume it. */
    private var holdOnPause = false

    /** Position inside the clip, or null when nothing is previewing. */
    val positionMs: Long? get() = player?.currentPosition
    val isPlaying: Boolean get() = player?.playWhenReady == true

    fun toggle() { player?.let { if (it.playWhenReady) it.pause() else it.play() } }
    fun seekBy(deltaMs: Long) {
        val preview = player ?: return
        val length = preview.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
        preview.seekTo((preview.currentPosition + deltaMs).coerceIn(0, maxOf(0, length - 1)))
    }

    fun play(episode: Episode, startMs: Long, endMs: Long, onState: (BrinkClipPreviewState) -> Unit,
        speed: Float = 1f, pausable: Boolean = false) {
        stop()
        update = onState
        holdOnPause = pausable
        onState(BrinkClipPreviewState.Preparing)
        try {
            val resolver = BrinkMediaSourceResolver(
                download = { id -> downloads.value.completedCopy(id) },
                authorize = { url -> if (url.startsWith("https://", true)) BrinkFeedCredentials.authorization(app, url) else null },
                readable = { uri: Uri -> app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false },
            )
            // No progressive cache: the main player owns it, and a few seconds of preview aren't worth caching.
            val sources = DefaultMediaSourceFactory(ResolvingDataSource.Factory(DefaultDataSource.Factory(app), resolver), BrinkExtractors)
            val item = episodeMediaItem(app, episode, preferPublisherVideo = false).buildUpon()
                .setClippingConfiguration(MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(startMs).setEndPositionMs(endMs).build())
                .build()
            val preview = ExoPlayer.Builder(app).setMediaSourceFactory(sources).build()
            player = preview
            if (speed in .5f..5f && speed != 1f) preview.setPlaybackSpeed(speed)
            // Taking audio focus pauses anything else that is playing, the main player included.
            preview.setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            preview.setHandleAudioBecomingNoisy(true)
            // Release after the callback returns, and only if a newer preview has not replaced this one.
            fun finish(result: BrinkClipPreviewState) {
                main.post {
                    if (player === preview) stop(if (preview.playerError == null) result else BrinkClipPreviewState.Failed)
                }
            }
            preview.addListener(object : Player.Listener {
                override fun onEvents(source: Player, events: Player.Events) {
                    if (player !== preview || source.playerError != null) return
                    when (val state = brinkClipPreviewState(source.playbackState, source.isPlaying)) {
                        BrinkClipPreviewState.Idle -> finish(state)
                        null -> Unit
                        else -> onState(state)
                    }
                }

                override fun onPlayerError(error: PlaybackException) = finish(BrinkClipPreviewState.Failed)

                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                    // Losing focus or headphones still ends the preview; only the mini-player's own pause holds it.
                    if (!playWhenReady && (!holdOnPause || reason != Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)) finish(BrinkClipPreviewState.Idle)
                }
            })
            preview.setMediaItem(item)
            preview.prepare()
            preview.play()
        } catch (_: Exception) {
            stop(BrinkClipPreviewState.Failed)
        }
    }

    fun stop() = stop(BrinkClipPreviewState.Idle)

    private fun stop(state: BrinkClipPreviewState) {
        val current = player
        val onState = update
        player = null
        update = null
        current?.release()
        onState?.invoke(state)
    }
}
