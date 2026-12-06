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

    fun play(episode: Episode, startMs: Long, endMs: Long) {
        stop()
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
        player = ExoPlayer.Builder(app).setMediaSourceFactory(sources).build().apply {
            // Taking audio focus pauses anything else that is playing, the main player included.
            setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
                .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(), true)
            setHandleAudioBecomingNoisy(true)
            val self = this
            // Released after the callback returns, and only if no newer preview has replaced this one.
            fun finish() { main.post { if (player === self) stop() } }
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(state: Int) { if (state == Player.STATE_ENDED) finish() }
                override fun onPlayerError(error: PlaybackException) = finish()
                override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) { if (!playWhenReady) finish() }
            })
            setMediaItem(item)
            prepare()
            play()
        }
    }

    fun stop() {
        val current = player ?: return
        player = null
        current.release()
    }
}
