package club.cred.brink

import androidx.core.graphics.scale

import androidx.core.graphics.createBitmap

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.os.Looper
import android.os.SystemClock
import android.util.LruCache
import coil3.SingletonImageLoader
import java.util.concurrent.atomic.AtomicLong

/** Cache-only surface images. Call on IO; never starts a network fetch or decodes publisher-sized bitmaps. */
internal object BrinkSurfaceArtwork {
    const val MAX_SIZE = 256
    private const val MAX_FILE_BYTES = 16L * 1024 * 1024
    private val cache = LruCache<String, Pair<Long, Bitmap>>(12)
    private val generation = AtomicLong()
    fun boundedSize(sizePx: Int): Int = sizePx.coerceIn(1, MAX_SIZE)
    fun sampleSize(width: Int, height: Int, target: Int): Int {
        var sample = 1
        while (width / sample > target * 2 || height / sample > target * 2) sample *= 2
        return sample
    }
    fun clear() {
        generation.incrementAndGet()
        synchronized(this) { cache.evictAll() }
    }
    fun loadEpisode(context: Context, id: String, sizePx: Int): Bitmap? {
        if (Looper.myLooper() == Looper.getMainLooper() || BrinkStorage.restoring) return null
        val episode = BrinkCatalogStore.preview(context, id) ?: return null
        return load(context, episode.artworkUrl, episode.artwork, sizePx)
    }
    fun loadShow(context: Context, id: String, sizePx: Int): Bitmap? {
        if (Looper.myLooper() == Looper.getMainLooper() || BrinkStorage.restoring) return null
        val header = runCatching { BrinkCatalogStore.header(context, id) }.getOrNull() ?: return null
        return load(context, header.optString("artworkUrl"), BrinkArtworkFallback.forShow(id), sizePx)
    }
    @Synchronized fun load(context: Context, artUrl: String, resId: Int, sizePx: Int): Bitmap? {
        if (Looper.myLooper() == Looper.getMainLooper()) return null
        val size = boundedSize(sizePx)
        val key = "${generation.get()}:$artUrl:$resId:$size"
        val now = SystemClock.elapsedRealtime()
        cache.get(key)?.takeIf { now - it.first in 0..300_000 }?.let { return it.second }
        val remote = artUrl.takeIf { it.startsWith("https://", true) || it.startsWith("http://", true) }?.let { url ->
            runCatching {
                SingletonImageLoader.get(context).diskCache?.let { BrinkArtworkFetcher.openCached(it, url, size) }?.use { snapshot ->
                    val file = snapshot.data.toFile()
                    if (file.length() !in 1..MAX_FILE_BYTES) return@use null
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(file.path, bounds)
                    if (bounds.outWidth !in 1..32768 || bounds.outHeight !in 1..32768) return@use null
                    BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply {
                        inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, size)
                        inPreferredConfig = Bitmap.Config.ARGB_8888
                    })
                }
            }.getOrNull()
        }
        val bitmap = (remote ?: loadResource(context, resId, size))?.let { original ->
            val scale = minOf(1f, size.toFloat() / maxOf(original.width, original.height))
            if (scale == 1f) original else original.scale(
                (original.width * scale).toInt().coerceAtLeast(1),
                (original.height * scale).toInt().coerceAtLeast(1),
                true,
            ).also { scaled -> if (scaled !== original) original.recycle() }
        }
        if (bitmap != null) cache.put(key, now to bitmap)
        return bitmap
    }
    /** Raster bounds and sample are applied before decoding, including bundled 3000px publisher covers. */
    internal fun loadResource(context: Context, resId: Int, sizePx: Int): Bitmap? = runCatching {
        if (resId == 0 || Looper.myLooper() == Looper.getMainLooper()) return@runCatching null
        val size = boundedSize(sizePx)
        val resource = android.util.TypedValue()
        context.resources.getValue(resId, resource, true)
        if (resource.string?.toString()?.endsWith(".xml") == true) {
            // Only XML forms without an arbitrary raster child may be drawn directly.
            val vector = context.resources.getXml(resId).use { parser ->
                while (parser.eventType != org.xmlpull.v1.XmlPullParser.START_TAG && parser.eventType != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) parser.next()
                parser.name in setOf("vector", "shape") || parser.name == "adaptive-icon" && resId in setOf(R.mipmap.ic_launcher, R.mipmap.ic_launcher_round)
            }
            if (!vector) return@runCatching null
            val drawable = androidx.appcompat.content.res.AppCompatResources.getDrawable(context, resId) ?: return@runCatching null
            createBitmap(size, size).also {
                drawable.setBounds(0, 0, size, size); drawable.draw(Canvas(it))
            }
        } else {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true; inScaled = false }
            BitmapFactory.decodeResource(context.resources, resId, bounds)
            if (bounds.outWidth !in 1..32768 || bounds.outHeight !in 1..32768) return@runCatching null
            BitmapFactory.decodeResource(context.resources, resId, BitmapFactory.Options().apply {
                inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight, size)
                inScaled = false; inPreferredConfig = Bitmap.Config.ARGB_8888
            })
        }
    }.getOrNull()

}
