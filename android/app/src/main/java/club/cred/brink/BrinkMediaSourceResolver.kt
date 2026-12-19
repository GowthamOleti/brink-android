package club.cred.brink

import androidx.core.net.toUri

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import java.util.Locale

/** Pure admission policy: only the requested episode's completed, readable local copy may win. */
internal object BrinkMediaSourcePolicy {
    fun resolve(original: String, episodeId: String?, copy: OfflineDownload?, readable: (String) -> Boolean): String {
        val scheme = original.substringBefore(':', "").lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || BrinkPublisherVideo.isHls(original) || episodeId.isNullOrBlank() ||
            copy == null || copy.episodeId != episodeId ||
            copy.status != DownloadManager.STATUS_SUCCESSFUL) return original
        val local = copy.localUri ?: return original
        if (local.substringBefore(':', "").lowercase(Locale.ROOT) !in setOf("content", "file")) return original
        return if (readable(local)) local else original
    }
}

/** Runs at DataSource.open on Media3's loader thread, never in composition or the PCM render loop. */
@androidx.annotation.OptIn(markerClass = [UnstableApi::class])
internal class BrinkMediaSourceResolver(
    private val download: (String) -> OfflineDownload?,
    /** The feed sign-in for a URL on a password-protected feed's host. Before [readable] so tests' trailing lambda binds there. */
    private val authorize: (String) -> String? = { null },
    /** Episode ID and whether it now plays from a local copy. Loader thread; must be cheap. */
    private val onResolved: (String, Boolean) -> Unit = { _, _ -> },
    private val onCopy: (String, OfflineDownload?) -> Unit = { _, _ -> },
    private val readable: (Uri) -> Boolean,
) : ResolvingDataSource.Resolver {
    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val id = dataSpec.key
        if (id.isNullOrBlank()) return dataSpec
        if (dataSpec.uri.scheme?.lowercase() !in setOf("http", "https")) { report(id, true); return dataSpec }
        val url = dataSpec.uri.toString()
        if (BrinkPublisherVideo.isHls(url)) { report(id, false); return dataSpec }
        val copy = try { download(id) } catch (_: Exception) { null }
        val resolved = BrinkMediaSourcePolicy.resolve(url, id, copy) { location ->
            try { readable(location.toUri()) } catch (_: Exception) { false }
        }
        try { onCopy(id, copy?.takeIf { resolved != url }) } catch (_: Exception) {}
        report(id, resolved != url)
        // withUri preserves byte position/length, request headers, flags and the episode cache key.
        val spec = if (resolved == url) dataSpec else dataSpec.withUri(resolved.toUri())
        // A password-protected feed's media on the feed's own host needs the same sign-in.
        val authorization = authorize(spec.uri.toString()) ?: return spec
        return spec.withAdditionalHeaders(mapOf("Authorization" to authorization))
    }

    private fun report(id: String, local: Boolean) { try { onResolved(id, local) } catch (_: Exception) {} }

    companion object {
        private data class VerifiedCopy(val epoch: Long, val idsRaw: String, val copy: OfflineDownload, val verifiedAtMs: Long)
        private const val VERIFIED_COPY_TTL_MS = 5_000L

        fun factory(context: Context, downloads: Lazy<BrinkDownloads>,
            onCopy: (String, OfflineDownload?) -> Unit = { _, _ -> },
            onResolved: (String, Boolean) -> Unit = { _, _ -> }): MediaSource.Factory {
            val app = context.applicationContext
            val verifiedCopies = java.util.concurrent.ConcurrentHashMap<String, VerifiedCopy>()
            val pendingVerification = java.util.concurrent.ConcurrentHashMap<String, VerifiedCopy>()
            val downloadPrefs by lazy { BrinkStorage.preferences(app, "brink-downloads") }
            val resolver = BrinkMediaSourceResolver(
                download = { id ->
                    val epoch = BrinkStorage.restoreEpoch()
                    val idsRaw = downloadPrefs.getString("ids", "{}").orEmpty()
                    val now = android.os.SystemClock.elapsedRealtime()
                    val cached = verifiedCopies[id]
                    if (cached != null && cached.epoch == epoch && cached.idsRaw == idsRaw &&
                        now - cached.verifiedAtMs in 0..VERIFIED_COPY_TTL_MS) {
                        cached.copy
                    } else {
                        val copy = downloads.value.completedCopy(id)
                        if (copy != null && copy.localUri != null) {
                            pendingVerification[copy.localUri] = VerifiedCopy(epoch, idsRaw, copy, now)
                        } else {
                            verifiedCopies.remove(id)
                        }
                        copy
                    }
                },
                onResolved = onResolved,
                onCopy = onCopy,
                readable = { uri ->
                    val uriString = uri.toString()
                    val now = android.os.SystemClock.elapsedRealtime()
                    val pending = pendingVerification.remove(uriString)
                    if (pending == null && verifiedCopies.values.any {
                            it.copy.localUri == uriString && now - it.verifiedAtMs in 0..VERIFIED_COPY_TTL_MS
                        }) {
                        true
                    } else {
                        val ok = app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                        if (ok && pending != null) {
                            if (verifiedCopies.size >= 32 && !verifiedCopies.containsKey(pending.copy.episodeId)) {
                                verifiedCopies.clear()
                            }
                            verifiedCopies[pending.copy.episodeId] = pending
                        }
                        ok
                    }
                },
                authorize = { url -> if (url.startsWith("https://", true)) BrinkFeedCredentials.authorization(app, url) else null },
            )
            // Tracking-redirect ends are remembered beneath the cache: see BrinkRedirectMemo.
            val upstream = BrinkRedirectMemoDataSource.Factory(app, DefaultDataSource.Factory(app))
            val errorPolicy = club.cred.brink.thirdparty.BrinkPocketCastsLoadErrorHandlingPolicy()
            val progressive = DefaultMediaSourceFactory(
                ResolvingDataSource.Factory(BrinkAudioCache.factory(app, upstream, playback = true), resolver), BrinkExtractors)
                .setLoadErrorHandlingPolicy(errorPolicy)
            // Fetch manifests, segment URLs and keys over HTTP without using the progressive cache or local files.
            val hls = HlsMediaSource.Factory(DefaultHttpDataSource.Factory())
                .setLoadErrorHandlingPolicy(errorPolicy)
            return object : MediaSource.Factory by progressive {
                override fun createMediaSource(mediaItem: MediaItem): MediaSource {
                    val source = mediaItem.localConfiguration
                    return if (source != null && BrinkPublisherVideo.isHls(source.uri.toString(), source.mimeType.orEmpty()))
                        hls.createMediaSource(mediaItem)
                    else progressive.createMediaSource(mediaItem)
                }
            }
        }
    }
}
