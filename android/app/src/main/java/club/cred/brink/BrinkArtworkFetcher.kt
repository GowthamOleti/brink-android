// minSdk 26: the platform ExifInterface is the maintained rewrite that the androidx copy backports.
@file:Suppress("ExifInterface")
package club.cred.brink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import android.os.SystemClock
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.disk.DiskCache
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.network.HttpException
import coil3.network.NetworkClient
import coil3.network.NetworkRequest
import coil3.request.Options
import coil3.size.Dimension
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.roundToInt
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.ForwardingSink
import okio.Path.Companion.toOkioPath
import okio.buffer
import okio.sink

/**
 * Remote artwork for a sized request. The disk cache keeps a copy shrunk to a bucket (see
 * BrinkArtworkSizing.storedBucket), never the publisher original: 64 MB held ~100 originals (avg 630 KB,
 * up to 11 MB), so scrolling evicted and re-downloaded them. Requests without a pixel size fall through
 * to Coil's network fetcher.
 */
internal class BrinkArtworkFetcher private constructor(
    private val url: String, private val bucket: Int, private val options: Options,
    private val imageLoader: ImageLoader, private val data: Uri, private val factory: Factory,
) : Fetcher {
    /** Requests look up [bucket] and larger; a download is stored (and deduplicated) at [stored]. */
    private val stored = BrinkArtworkSizing.storedBucket(bucket)
    private val key = BrinkArtworkSizing.cacheKey(url, stored)

    override suspend fun fetch(): FetchResult? {
        val cache = imageLoader.diskCache
        val read = cache != null && options.diskCachePolicy.readEnabled
        val online = options.networkCachePolicy.readEnabled
        // Colour sampling and widgets read the cache only; any bucket of the same cover will do.
        if (read) cached(cache!!, anySize = !online)?.let { return it }
        // Covers cached by builds before buckets are still keyed by their URL.
        if (!online) return factory.network.create(data, options, imageLoader)?.fetch()
        return factory.singleWithWait(key) { waited ->
            if (read && waited) cached(cache!!, anySize = false)?.let { return@singleWithWait it }
            if (read) legacy(cache!!)?.let { return@singleWithWait it }
            try {
                // During a fling, rows carried past cancel here, before a request is sent.
                if (factory.flings.holding(SystemClock.uptimeMillis())) delay(BrinkArtworkFlingGuard.HOLD_MS)
                download(cache)
            } catch (cancelled: CancellationException) {
                factory.flings.cancelled(SystemClock.uptimeMillis())
                throw cancelled
            }
        }
    }

    private fun cached(cache: DiskCache, anySize: Boolean): FetchResult? {
        for (candidate in BrinkArtworkSizing.lookupOrder(bucket, anySize)) {
            val candidateKey = BrinkArtworkSizing.cacheKey(url, candidate)
            val snapshot = cache.openSnapshot(candidateKey) ?: continue
            return SourceFetchResult(ImageSource(snapshot.data, cache.fileSystem, candidateKey, snapshot), null, DataSource.DISK)
        }
        return null
    }

    /** Shrink an original from an earlier build into this bucket, then drop the original. */
    private suspend fun legacy(cache: DiskCache): FetchResult? {
        val snapshot = cache.openSnapshot(url) ?: return null
        if (!options.diskCachePolicy.writeEnabled) {
            return SourceFetchResult(ImageSource(snapshot.data, cache.fileSystem, url, snapshot), null, DataSource.DISK)
        }
        val caller = currentCoroutineContext()[Job]
        val result = snapshot.use {
            withContext(NonCancellable) { store(cache, snapshot.data.toFile(), null, DataSource.DISK) { caller?.isActive == false } }
        }
        cache.remove(url)
        return result
    }

    private suspend fun download(cache: DiskCache?): FetchResult {
        val sized = BrinkArtworkSizing.sizedUrl(url, stored)
        val staged = factory.stagingFile()
        try {
            val mimeType = try {
                get(sized, staged)
            } catch (failure: HttpException) {
                // A CDN that stops serving a size must not cost the cover: fall back to the original.
                val code = failure.response.code
                if (sized == url || code !in 400..499 || code == 408 || code == 429) throw failure
                get(url, staged)
            }
            // The bytes are already here; finishing the copy is cheaper than downloading it again, unless
            // covers still on screen are waiting to be shrunk (see BrinkArtworkShrinkGate).
            val caller = currentCoroutineContext()[Job]
            return withContext(NonCancellable) { store(cache, staged, mimeType, DataSource.NETWORK) { caller?.isActive == false } }
        } finally {
            staged.delete()
        }
    }

    private suspend fun get(source: String, target: File): String? {
        val caller = currentCoroutineContext()[Job]
        return factory.client().executeRequest(NetworkRequest(source)) { response ->
            if (response.code !in 200..299) throw HttpException(response)
            val body = response.body ?: throw IOException("Artwork response has no body")
            target.sink().use { file ->
                val limited = object : ForwardingSink(file) {
                    var total = 0L
                    override fun write(source: Buffer, byteCount: Long) {
                        // Coil's client only cancels a call before its headers arrive; after that the body
                        // read blocks to the end. A row a fling carried past kept pulling a 1-6 MB original
                        // over the shared HTTP/2 connection while the rows the list stopped on waited behind
                        // it. Stop reading instead: closing the unread body resets just this stream.
                        caller?.ensureActive()
                        total += byteCount
                        if (total > MAX_DOWNLOAD_BYTES) throw ArtworkTooLargeException()
                        super.write(source, byteCount)
                    }
                }.buffer()
                body.writeTo(limited)
                limited.flush()
            }
            response.headers["Content-Type"]
        }
    }

    /**
     * Writes the shrunk copy (or the original when already small) and returns it as the image source.
     * [orphaned] reports that the cover's row has left the screen; see BrinkArtworkShrinkGate.
     */
    private suspend fun store(cache: DiskCache?, input: File, mimeType: String?, dataSource: DataSource,
        orphaned: () -> Boolean): FetchResult {
        if (cache != null && options.diskCachePolicy.writeEnabled) {
            cache.openEditor(key)?.let { editor ->
                try {
                    val written = write(input, cache.fileSystem, editor.data, orphaned) ?: mimeType
                    editor.commitAndOpenSnapshot()?.let { snapshot ->
                        return SourceFetchResult(ImageSource(snapshot.data, cache.fileSystem, key, snapshot), written, dataSource)
                    }
                } catch (failure: Throwable) {
                    editor.abort()
                    throw failure
                }
            }
        }
        // No cache entry: the copy lives exactly as long as Coil's image source.
        val copy = factory.stagingFile()
        try {
            val written = write(input, FileSystem.SYSTEM, copy.toOkioPath(), orphaned) ?: mimeType
            return SourceFetchResult(ImageSource(copy.toOkioPath(), FileSystem.SYSTEM, null, AutoCloseable { copy.delete() }),
                written, dataSource)
        } catch (failure: Throwable) {
            copy.delete()
            throw failure
        }
    }

    /** The shrunk image's MIME type, or null after copying an original that is already small. */
    private suspend fun write(input: File, fileSystem: FileSystem, target: okio.Path, orphaned: () -> Boolean): String? {
        var shrunk: String? = null
        val ran = factory.decodes.run(orphaned) {
            shrunk = fileSystem.sink(target).buffer().outputStream().use { BrinkArtworkDownscale.write(input, stored, it) }
            if (shrunk == null) fileSystem.write(target) { FileSystem.SYSTEM.source(input.toOkioPath()).use { writeAll(it) } }
        }
        if (!ran) throw CancellationException("Artwork row left the screen while covers on screen wait to be shrunk")
        return shrunk
    }

    class Factory(
        context: Context, private val networkClient: () -> NetworkClient,
        internal val network: Fetcher.Factory<Uri>, constrained: Boolean,
    ) : Fetcher.Factory<Uri> {
        private val cacheDir = context.applicationContext.cacheDir
        private val running = ConcurrentHashMap<String, CompletableDeferred<Unit>>()
        internal val flings = BrinkArtworkFlingGuard()
        private val client by lazy(networkClient)
        /** Decoding a 3000 px original with inSampleSize takes ~2-9 MB of native memory; bound concurrency. */
        internal val decodes = BrinkArtworkShrinkGate(if (constrained) 2 else 4)
        // Created on the first fetch (an IO thread). Leftovers from a killed process are discarded.
        private val staging by lazy { File(cacheDir, "artwork-staging").apply { deleteRecursively(); mkdirs() } }

        internal fun client(): NetworkClient = client
        internal fun stagingFile(): File = File.createTempFile("art", ".tmp", staging.apply { mkdirs() })

        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val scheme = data.scheme?.lowercase()
            if (scheme != "http" && scheme != "https") return null
            // A caller-chosen cache key is that caller's contract with Coil's own network cache.
            if (options.diskCacheKey != null) return null
            val bucket = BrinkArtworkSizing.bucket(targetPx(options) ?: return null) ?: return null
            return BrinkArtworkFetcher(data.toString(), bucket, options, imageLoader, data, this)
        }

        /** One download per cover and stored bucket; concurrent requests wait, then read the cache. */
        internal suspend fun <T> single(key: String, block: suspend () -> T): T = singleWithWait(key) { block() }

        /**
         * One download per cover and stored bucket; concurrent requests wait and receive [waited] = true
         * so callers only re-check the disk cache if another coroutine finished writing it first.
         */
        internal suspend fun <T> singleWithWait(key: String, block: suspend (waited: Boolean) -> T): T {
            var waited = false
            while (true) {
                val mine = CompletableDeferred<Unit>()
                val other = running.putIfAbsent(key, mine)
                if (other == null) {
                    try {
                        return block(waited)
                    } catch (failure: Exception) {
                        // Rows sharing a broken URL should fail together. Cancellation belongs
                        // only to the departing row, so let a visible waiter take over then.
                        if (failure !is CancellationException) {
                            currentCoroutineContext().ensureActive()
                            mine.completeExceptionally(failure)
                        }
                        throw failure
                    } finally {
                        running.remove(key, mine)
                        mine.complete(Unit)
                    }
                }
                other.await()
                waited = true
            }
        }
    }

    internal class ArtworkTooLargeException : IllegalStateException("Artwork is larger than ${MAX_DOWNLOAD_BYTES / 1024 / 1024} MB")

    internal companion object {
        const val MAX_DOWNLOAD_BYTES = 40L * 1024 * 1024

        /** Cache-only readers outside Coil (widgets, car, shortcuts): any bucket, then a pre-bucket original. */
        fun openCached(cache: DiskCache, link: String, px: Int): DiskCache.Snapshot? {
            // Coil stored the cover under the link it actually fetched (see BrinkArtworkLinks.Mapper).
            val url = BrinkArtworkLinks.secure(link)
            val bucket = BrinkArtworkSizing.bucket(px) ?: BrinkArtworkSizing.BUCKETS.last()
            return BrinkArtworkSizing.lookupOrder(bucket, anySize = true).firstNotNullOfOrNull {
                cache.openSnapshot(BrinkArtworkSizing.cacheKey(url, it))
            } ?: cache.openSnapshot(url)
        }

        fun targetPx(options: Options): Int? {
            val width = (options.size.width as? Dimension.Pixels)?.px
            val height = (options.size.height as? Dimension.Pixels)?.px
            return listOfNotNull(width, height).maxOrNull()
        }
    }
}

/**
 * Rows that a fling carries past cancel their cover requests 0.2–0.5 s after starting (median 220 ms
 * on the Pixel 7), and most had already been sent: on HTTP/2 the server keeps sending until the cancel
 * lands, so a 1–6 MB original is partly downloaded for a row nobody saw. While cancellations arrive in
 * a burst, new downloads wait [HOLD_MS] first, so passing rows cancel before sending anything. When
 * scrolling stops the bursts stop, and covers load without waiting.
 */
internal class BrinkArtworkFlingGuard(private val windowMs: Long = 1_000, private val burst: Int = 4) {
    private val recent = ArrayDeque<Long>()

    @Synchronized fun cancelled(now: Long) {
        recent.addLast(now)
        prune(now)
    }

    /**
     * Only while cancellations are still landing. The burst stays inside [windowMs] for up to a second
     * after a fling ends, and holding then made every row the list stopped on wait [HOLD_MS] for nothing.
     */
    @Synchronized fun holding(now: Long): Boolean {
        prune(now)
        return recent.size >= burst && now - recent.last() <= HOLD_MS
    }

    private fun prune(now: Long) {
        while (recent.isNotEmpty() && (now - recent.first() > windowMs || recent.size > MAX_TRACKED)) recent.removeFirst()
    }

    companion object {
        const val HOLD_MS = 150L
        private const val MAX_TRACKED = 64
    }
}

/**
 * Permits for shrinking downloaded originals (100-400 ms of decode and encode each, so few run at once).
 * A download that finishes after its row left the screen is still shrunk, since the bytes are already
 * here, but only when no other cover is waiting: after a fling, queued shrinks for rows carried past used
 * to hold the one or two permits while the rows the list stopped on stayed blank behind them.
 */
internal class BrinkArtworkShrinkGate(permits: Int) {
    private val semaphore = Semaphore(permits)
    private val waiting = AtomicInteger()

    /** Runs [block] under a permit and returns true, or returns false without running it for an [orphaned] cover. */
    suspend fun run(orphaned: () -> Boolean, block: () -> Unit): Boolean {
        if (!acquire(orphaned)) return false
        try {
            block()
        } finally {
            semaphore.release()
        }
        return true
    }

    private suspend fun acquire(orphaned: () -> Boolean): Boolean {
        if (orphaned()) return waiting.get() == 0 && semaphore.tryAcquire()
        waiting.incrementAndGet()
        try {
            semaphore.acquire()
        } finally {
            waiting.decrementAndGet()
        }
        // Its row left while it queued: pass the permit on to a cover that is still waiting.
        if (orphaned() && waiting.get() > 0) {
            semaphore.release()
            return false
        }
        return true
    }
}

internal object BrinkArtworkDownscale {
    data class Target(val sampleSize: Int, val width: Int, val height: Int)

    /**
     * Fill [bucket] on the short side (cropped square covers) and at most twice it on the long side.
     * Null keeps the original: it is already near the bucket in both pixels and bytes.
     */
    fun plan(width: Int, height: Int, bytes: Long, bucket: Int): Target? {
        if (width <= 0 || height <= 0 || bucket <= 0) return null
        val short = minOf(width, height)
        val long = maxOf(width, height)
        if (long <= bucket * 5 / 4 && bytes <= bucket.toLong() * bucket * 3 / 5) return null
        val scale = minOf(1.0, bucket.toDouble() / short, 2.0 * bucket / long)
        val targetWidth = (width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (height * scale).roundToInt().coerceAtLeast(1)
        var sample = 1
        while (width / (sample * 2) >= targetWidth && height / (sample * 2) >= targetHeight) sample *= 2
        return Target(sample, targetWidth, targetHeight)
    }

    /**
     * Writes a shrunk JPEG (WebP when the cover has transparency) and returns its MIME type, or returns
     * null without writing when the original should be kept. EXIF rotation is applied, since the copy
     * drops the original's metadata.
     */
    fun write(input: File, bucket: Int, output: OutputStream): String? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(input.path, bounds)
        // Formats BitmapFactory cannot read here are kept for Coil's own decoders, as before.
        if (bounds.outWidth !in 1..32_768 || bounds.outHeight !in 1..32_768) return null
        // Undefined (0) and out-of-range tags mean upright, as they do for Coil's own decoder.
        val orientation = (if (bounds.outMimeType == "image/jpeg") runCatching {
            ExifInterface(input.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrNull() else null)?.takeIf { it in 2..8 } ?: ExifInterface.ORIENTATION_NORMAL
        val turned = orientation in setOf(ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270)
        val width = if (turned) bounds.outHeight else bounds.outWidth
        val height = if (turned) bounds.outWidth else bounds.outHeight
        val target = plan(width, height, input.length(), bucket)
            ?: if (orientation == ExifInterface.ORIENTATION_NORMAL) return null
            else Target(1, width, height)
        val decoded = BitmapFactory.decodeFile(input.path, BitmapFactory.Options().apply {
            inSampleSize = target.sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }) ?: throw IOException("Artwork could not be decoded")
        val matrix = orientationMatrix(orientation)
        val decodedWidth = if (turned) decoded.height else decoded.width
        val scale = target.width.toFloat() / decodedWidth
        if (scale < 1f) matrix.postScale(scale, scale)
        val shrunk = if (matrix.isIdentity) decoded
            else Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
        if (shrunk !== decoded) decoded.recycle()
        try {
            val transparent = hasTransparency(shrunk)
            @Suppress("DEPRECATION")
            val format = when {
                !transparent -> Bitmap.CompressFormat.JPEG
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> Bitmap.CompressFormat.WEBP_LOSSY
                else -> Bitmap.CompressFormat.WEBP
            }
            if (!shrunk.compress(format, QUALITY, output)) throw IOException("Artwork could not be encoded")
            return if (transparent) "image/webp" else "image/jpeg"
        } finally {
            shrunk.recycle()
        }
    }

    private const val QUALITY = 85

    /** True only if [bitmap] has at least one pixel with alpha < 255, avoiding slow WebP encoding for opaque PNGs. */
    internal fun hasTransparency(bitmap: Bitmap): Boolean {
        if (!bitmap.hasAlpha()) return false
        val w = bitmap.width
        val h = bitmap.height
        if (w <= 0 || h <= 0) return false
        if ((bitmap.getPixel(0, 0) ushr 24) < 255 ||
            (bitmap.getPixel(w - 1, 0) ushr 24) < 255 ||
            (bitmap.getPixel(0, h - 1) ushr 24) < 255 ||
            (bitmap.getPixel(w - 1, h - 1) ushr 24) < 255) {
            return true
        }
        val row = IntArray(w)
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                if ((row[x] ushr 24) < 255) return true
            }
        }
        return false
    }

    private fun orientationMatrix(orientation: Int) = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> { setRotate(180f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(-90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(-90f)
        }
    }
}
