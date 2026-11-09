package club.cred.brink

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import java.util.Locale

/** Pure admission policy: only the requested episode's completed, readable local copy may win. */
internal object BrinkMediaSourcePolicy {
    fun resolve(original: String, episodeId: String?, copy: OfflineDownload?, readable: (String) -> Boolean): String {
        val scheme = original.substringBefore(':', "").lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || episodeId.isNullOrBlank() || copy == null || copy.episodeId != episodeId ||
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
    private val readable: (Uri) -> Boolean,
) : ResolvingDataSource.Resolver {
    override fun resolveDataSpec(dataSpec: DataSpec): DataSpec {
        val id = dataSpec.key
        if (id.isNullOrBlank() || dataSpec.uri.scheme?.lowercase() !in setOf("http", "https")) return dataSpec
        val copy = try { download(id) } catch (_: Exception) { null }
        val resolved = BrinkMediaSourcePolicy.resolve(dataSpec.uri.toString(), id, copy) { location ->
            try { readable(Uri.parse(location)) } catch (_: Exception) { false }
        }
        // withUri preserves byte position/length, request headers, flags and the episode cache key.
        return if (resolved == dataSpec.uri.toString()) dataSpec else dataSpec.withUri(Uri.parse(resolved))
    }

    companion object {
        fun factory(context: Context): DefaultMediaSourceFactory {
            val app = context.applicationContext
            val downloads by lazy { BrinkDownloads(app) }
            val resolver = BrinkMediaSourceResolver(
                download = { id -> downloads.lookup(id) },
                readable = { uri -> app.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false },
            )
            return DefaultMediaSourceFactory(ResolvingDataSource.Factory(BrinkAudioCache.factory(app, DefaultDataSource.Factory(app)), resolver), BrinkExtractors)
                .setLoadErrorHandlingPolicy(club.cred.brink.thirdparty.BrinkPocketCastsLoadErrorHandlingPolicy())
        }
    }
}
