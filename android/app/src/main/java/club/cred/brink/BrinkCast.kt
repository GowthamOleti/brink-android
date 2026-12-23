@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])
package club.cred.brink

import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.toArgb
import androidx.media3.cast.CastPlayer
import androidx.media3.cast.DefaultMediaItemConverter
import androidx.media3.cast.MediaItemConverter
import androidx.media3.cast.RemoteCastPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.common.images.WebImage
import org.json.JSONObject
import java.util.Locale

/** Same transfer options as Media3, with Brink's receiver or Google's standard one for local builds. */
class BrinkCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        @Suppress("DEPRECATION")
        val metadata = context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA).metaData
        val receiver = metadata?.getString("club.cred.brink.CAST_RECEIVER_ID")
            ?.removePrefix("receiver:")?.uppercase(Locale.ROOT).orEmpty()
        return CastOptions.Builder()
            .setReceiverApplicationId(receiver.ifBlank { CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID })
            .setResumeSavedSession(false)
            .setEnableReconnectionService(false)
            .setStopReceiverApplicationWhenEndingSession(true)
            .setRemoteToLocalEnabled(true)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider> = emptyList()
}

/**
 * Media3's [CastPlayer] wraps the local ExoPlayer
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

    /** System audio routes and routes for other receivers still need the Cast chooser. */
    fun controlsSelectedReceiver(route: MediaRouter.RouteInfo, selector: MediaRouteSelector): Boolean =
        !route.isSystemRoute && route.isEnabled && route.matchesSelector(selector)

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

    internal const val ARTWORK_URL = "brink.castArtworkUrl"
    internal const val ARTWORK_FALLBACK = "brink.castArtworkFallback"
    internal const val ARTWORK_RESOURCE = "brink.castArtworkResource"

    fun artworkUri(uri: String?): Uri? = uri?.let(Uri::parse)?.takeIf {
        it.scheme.equals("https", ignoreCase = true) && !it.host.isNullOrBlank() && it.userInfo == null
    }

    fun Bundle.putArtwork(episode: Episode, showArtworkUrl: String = "") {
        putString(ARTWORK_URL, artworkUri(episode.artworkUrl)?.toString())
        putString(ARTWORK_FALLBACK, artworkUri(showArtworkUrl)?.toString())
        putInt(ARTWORK_RESOURCE, episode.artwork)
    }
}

/** Keep receiver artwork separate from Android's local media-session art. */
internal class BrinkCastItemConverter(private val delegate: MediaItemConverter = DefaultMediaItemConverter()) : MediaItemConverter {
    override fun toMediaQueueItem(mediaItem: MediaItem): MediaQueueItem {
        val configuration = mediaItem.localConfiguration ?: return delegate.toMediaQueueItem(mediaItem)
        val type = BrinkCast.mimeType(configuration.uri.toString(), configuration.mimeType)
        val metadata = mediaItem.mediaMetadata
        val extras = metadata.extras
        val artworks = listOfNotNull(
            BrinkCast.artworkUri(extras?.getString(BrinkCast.ARTWORK_URL)),
            BrinkCast.artworkUri(extras?.getString(BrinkCast.ARTWORK_FALLBACK)),
            BrinkCast.artworkUri(metadata.artworkUri?.toString()),
        ).distinct()
        val forReceiver = metadata.buildUpon().setArtworkUri(artworks.firstOrNull()).apply {
            if (MimeTypes.isAudio(type) || type == "application/ogg") {
                // Cast's music layout displays both the album and the artist. Brink's podcast show is the artist.
                setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
                val show = metadata.artist?.toString()
                if (metadata.subtitle?.toString() == show) setSubtitle(null)
                if (metadata.albumTitle?.toString() == show) setAlbumTitle(null)
            } else {
                setSubtitle(metadata.subtitle ?: metadata.artist)
            }
        }.build()
        val item = delegate.toMediaQueueItem(mediaItem.buildUpon().setMimeType(type).setMediaMetadata(forReceiver).build())
        val media = item.media ?: return item
        for (fallback in artworks.drop(1)) media.metadata?.addImage(WebImage(fallback))
        val resource = extras?.getInt(BrinkCast.ARTWORK_RESOURCE) ?: 0
        val swatch = artworks.firstOrNull()?.let { cachedBrinkArtworkSwatch(resource, it.toString()) }
        if (swatch?.source != null) {
            val background = swatch.playerEdges?.bottom ?: swatch.source
            fun hex(rgb: Int) = String.format(Locale.ROOT, "#%06X", rgb and 0xFFFFFF)
            media.customData?.put("brinkTheme", JSONObject()
                .put("background", hex(background.toArgb()))
                .put("accent", hex(BrinkArtworkTones.actionFill(background, swatch.accent).toArgb())))
        }
        return item
    }
    override fun toMediaItem(mediaQueueItem: MediaQueueItem): MediaItem = delegate.toMediaItem(mediaQueueItem)
}

/** Use the same action row as Devices, retaining the native chooser and connected controls. */
@Composable
internal fun BrinkCastAction(
    content: @Composable (label: String, open: () -> Unit) -> Unit = { label, open ->
        BrinkSettingsAction(label, "", Icons.Default.Cast, onClick = open)
    },
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val dark = LocalBrinkDarkTheme.current
    val themed = remember(context, dark) {
        android.view.ContextThemeWrapper(context, if (dark) androidx.appcompat.R.style.Theme_AppCompat_NoActionBar
            else androidx.appcompat.R.style.Theme_AppCompat_Light_NoActionBar)
    }
    var picker by remember { mutableStateOf<android.app.Dialog?>(null) }
    DisposableEffect(themed) { onDispose { picker?.dismiss() } }
    content(androidx.compose.ui.res.stringResource(R.string.brink_ui_cast_60745a)) {
        if (picker?.isShowing != true) {
            val router = MediaRouter.getInstance(context)
            val receiver = BrinkCastOptionsProvider().getCastOptions(context).receiverApplicationId
            val selector = MediaRouteSelector.Builder()
                .addControlCategory(CastMediaControlIntent.categoryForCast(receiver)).build()
            val dialog = if (BrinkCast.controlsSelectedReceiver(router.selectedRoute, selector)) {
                androidx.mediarouter.app.MediaRouteControllerDialog(themed)
            } else {
                androidx.mediarouter.app.MediaRouteChooserDialog(themed).apply { routeSelector = selector }
            }
            picker = dialog
            dialog.setOnDismissListener { picker = null }
            dialog.show()
        }
    }
}
