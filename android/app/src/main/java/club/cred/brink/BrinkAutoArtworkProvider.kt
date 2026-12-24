package club.cred.brink

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.ColorSpace
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Base64
import androidx.media3.common.MediaMetadata
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Trusted car hosts receive cached images only, never publisher URLs, arbitrary paths or audio. */
class BrinkAutoArtworkProvider : ContentProvider() {
    internal data class Target(val show: Boolean, val id: String)
    companion object {
        private val renderer = ThreadPoolExecutor(1, 2, 30, TimeUnit.SECONDS,
            ArrayBlockingQueue(32), { task -> Thread(task, "BrinkCarArtwork") }, ThreadPoolExecutor.AbortPolicy())
        // Bounded 2 MB encoded PNG byte cache so Android Auto browsing doesn't re-compress on every scroll.
        private val encodedCache = object : android.util.LruCache<String, ByteArray>(2 * 1024 * 1024) {
            override fun sizeOf(key: String, value: ByteArray): Int = value.size.coerceAtLeast(1)
        }
        internal fun clearCache() { encodedCache.evictAll() }
        private fun authority(context: Context) = "${context.packageName}.auto.artwork"
        private fun uri(context: Context, kind: String, id: String): Uri {
            require(id.isNotBlank() && id.length <= 4096 && id.none(Char::isISOControl))
            val encoded = Base64.encodeToString(id.toByteArray(Charsets.UTF_8), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            return Uri.Builder().scheme("content").authority(authority(context)).appendPath(kind).appendPath(encoded).build()
        }
        fun episodeUri(context: Context, id: String): Uri = uri(context, "episode", id)
        fun showUri(context: Context, id: String): Uri = uri(context, "show", id)
        internal fun target(uri: Uri, expectedAuthority: String): Target? = runCatching {
            require(uri.scheme == "content" && uri.authority == expectedAuthority && uri.query == null && uri.fragment == null)
            val parts = uri.pathSegments
            require(parts.size == 2 && parts[0] in setOf("episode", "show") && parts[1].length in 1..21848)
            require(parts[1].all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' })
            val bytes = Base64.decode(parts[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
            val id = bytes.decodeToString(throwOnInvalidSequence = true)
            require(id.isNotBlank() && id.length <= 4096 && id.none(Char::isISOControl))
            require(Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING) == parts[1])
            Target(parts[0] == "show", id)
        }.getOrNull()
    }
    override fun onCreate(): Boolean = true
    override fun getType(uri: Uri): String? = if (target(uri, authority(requireNotNull(context))) != null) "image/png" else null
    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw SecurityException("Artwork is read-only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException("Artwork is read-only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw SecurityException("Artwork is read-only")
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw SecurityException("Artwork is read-only")
        val app = requireNotNull(context).applicationContext
        val target = target(uri, authority(app)) ?: throw FileNotFoundException("Unknown artwork")
        if (!BrinkAutoControllerPolicy.canReadArtwork(app, Binder.getCallingUid(), Binder.getCallingPid()))
            throw SecurityException("Untrusted artwork client")
        val pipe = ParcelFileDescriptor.createPipe()
        try {
            renderer.execute {
                try {
                    ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { output ->
                        if (!BrinkStorage.restoring) {
                            val cacheKey = "${BrinkStorage.restoreEpoch()}:${target.show}:${target.id}"
                            val bytes = encodedCache.get(cacheKey) ?: run {
                                val image = if (target.show) BrinkSurfaceArtwork.loadShow(app, target.id, 256)
                                    else BrinkSurfaceArtwork.loadEpisode(app, target.id, 256)
                                image?.let(::brinkSrgbArtworkPng)?.also { encodedCache.put(cacheKey, it) }
                            }
                            if (bytes != null) output.write(bytes)
                        }
                    }
                } catch (_: Exception) { /* Missing/cancelled artwork produces no private-data fallback. */ }
            }
        } catch (_: RuntimeException) {
            pipe.forEach { runCatching { it.close() } }
            throw FileNotFoundException("Artwork renderer is busy")
        }
        return pipe[0]
    }
}

/** SystemUI can re-decode the artwork URI independently of Media3's bitmap. */
internal fun brinkSessionArtwork(context: Context, metadata: MediaMetadata, episodeId: String?,
    showArtwork: Boolean, sdk: Int = Build.VERSION.SDK_INT): MediaMetadata {
    if (!showArtwork) return metadata.buildUpon().setArtworkUri(null).setArtworkData(null, null).build()
    if (sdk < 37 || metadata.artworkUri == null && metadata.artworkData == null) return metadata
    // Bundled resource images are controlled by Brink. External/embedded art is served only as our own sRGB PNG.
    if (metadata.artworkUri?.scheme == "android.resource" && metadata.artworkUri?.authority == context.packageName &&
        metadata.artworkData == null) return metadata
    val safeUri = episodeId?.takeIf { it.isNotBlank() && it.length <= 4096 && it.none(Char::isISOControl) }
        ?.let { BrinkAutoArtworkProvider.episodeUri(context, it) }
    return metadata.buildUpon().setArtworkUri(safeUri).setArtworkData(null, null).build()
}

internal fun brinkSrgbArtworkPng(bitmap: Bitmap): ByteArray? {
    val srgb = ColorSpace.get(ColorSpace.Named.SRGB)
    val converted = if (bitmap.colorSpace == srgb) bitmap else
        Bitmap.createBitmap(bitmap.width, bitmap.height, Bitmap.Config.ARGB_8888, true, srgb).also {
            it.density = bitmap.density
            Canvas(it).drawBitmap(bitmap, 0f, 0f, null)
        }
    return try {
        val output = ByteArrayOutputStream(16 * 1024)
        if (converted.compress(Bitmap.CompressFormat.PNG, 100, output)) output.toByteArray() else null
    } finally {
        if (converted !== bitmap) converted.recycle()
    }
}
