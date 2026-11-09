@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
package club.cred.brink

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.unit.dp
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import com.google.android.gms.cast.MediaQueueItem

/**
 * Google Cast through the Default Media Receiver (Pocket Casts A05). Media3's [CastPlayer] wraps the local ExoPlayer
 * and moves Up Next and the position between the phone and the Cast device, so the session, notification,
 * persistence and widgets keep driving a single player. The receiver fetches the publisher's HTTPS audio itself;
 * downloaded copies stay on the phone.
 */
internal object BrinkCast {
    /** Initialises the Cast framework lazily; a phone without Play services just keeps local playback. */
    fun initialize(context: Context): Boolean = runCatching {
        androidx.media3.cast.Cast.getSingletonInstance(context.applicationContext).let { cast ->
            if (cast.needsInitialization()) cast.initialize()
            cast.castContextLoadFailure == null
        }
    }.getOrDefault(false)

    /** The session player: Cast-capable when the framework loaded, otherwise the local player itself. */
    fun player(context: Context, local: Player): Player {
        if (!initialize(context)) return local
        return runCatching {
            val remote = RemoteCastPlayer.Builder(context).setMediaItemConverter(BrinkCastItemConverter())
                .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(30_000).build()
            CastPlayer.Builder(context).setLocalPlayer(local).setRemotePlayer(remote).build()
        }.getOrElse { local }
    }

    /** True while the remote device is the active player. */
    fun casting(player: Player?): Boolean = (player as? CastPlayer)?.isCastSessionAvailable == true

    /** The Default Media Receiver needs a MIME type; podcast feeds often omit it, so infer one from the URL. */
    fun mimeType(uri: String, declared: String?): String = declared?.takeIf { it.isNotBlank() } ?: run {
        val path = uri.substringBefore('?').substringBefore('#').lowercase()
        when {
            path.endsWith(".m4a") || path.endsWith(".aac") -> MimeTypes.AUDIO_MP4
            path.endsWith(".mp4") || path.endsWith(".m4v") -> MimeTypes.VIDEO_MP4
            path.endsWith(".mov") -> "video/quicktime"
            path.endsWith(".ogg") || path.endsWith(".oga") || path.endsWith(".opus") -> MimeTypes.AUDIO_OGG
            path.endsWith(".wav") -> MimeTypes.AUDIO_WAV
            path.endsWith(".m3u8") -> MimeTypes.APPLICATION_M3U8
            else -> MimeTypes.AUDIO_MPEG
        }
    }

    /** Only publisher HTTPS URLs can be cast; local files and content URIs cannot be reached by the receiver. */
    fun castable(uri: String?): Boolean = uri != null && uri.startsWith("https://", ignoreCase = true)
}

/** Adds the inferred MIME type before handing items to Media3's default converter. */
internal class BrinkCastItemConverter(private val delegate: MediaItemConverter = DefaultMediaItemConverter()) : MediaItemConverter {
    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val configuration = mediaItem.localConfiguration
        val uri = configuration?.uri?.toString().orEmpty()
        // Never throw during a transfer: a non-HTTPS item (a local file) simply fails on the receiver and Up Next continues.
        val typed = if (configuration != null && configuration.mimeType.isNullOrBlank()) mediaItem.buildUpon().setMimeType(BrinkCast.mimeType(uri, null)).build() else mediaItem
        return delegate.toMediaQueueItem(typed)
    }
    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem = delegate.toMediaItem(mediaQueueItem)
}

/** Player top-bar Cast button (Media3's route picker). Hidden on phones where the Cast framework can't load. */
@androidx.compose.runtime.Composable
internal fun BrinkCastButton(modifier: androidx.compose.ui.Modifier = androidx.compose.ui.Modifier) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val available = androidx.compose.runtime.remember { BrinkCast.initialize(context) }
    if (!available) return
    androidx.compose.material3.Surface(modifier.padding(4.dp).size(40.dp), shape = androidx.compose.foundation.shape.CircleShape,
        color = androidx.compose.material3.MaterialTheme.colorScheme.secondaryContainer,
        contentColor = androidx.compose.material3.MaterialTheme.colorScheme.onSecondaryContainer) {
        androidx.compose.foundation.layout.Box(contentAlignment = androidx.compose.ui.Alignment.Center) {
            // The route picker is an AppCompat dialog; Brink's activity theme is framework Material, so give it an AppCompat context.
            val dark = androidx.compose.foundation.isSystemInDarkTheme()
            val themed: android.content.Context = androidx.compose.runtime.remember(context, dark) { android.view.ContextThemeWrapper(context,
                if (dark) androidx.appcompat.R.style.Theme_AppCompat_NoActionBar else androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar) }
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalContext provides themed) {
                androidx.media3.cast.MediaRouteButton(androidx.compose.ui.Modifier.size(40.dp), androidx.media3.cast.rememberMediaRouteButtonState())
            }
        }
    }
}
