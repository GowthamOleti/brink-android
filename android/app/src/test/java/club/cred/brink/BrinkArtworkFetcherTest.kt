package club.cred.brink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import org.robolectric.RuntimeEnvironment
import coil3.ImageLoader
import coil3.decode.DataSource
import coil3.disk.DiskCache
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.network.HttpException
import coil3.network.NetworkClient
import coil3.network.NetworkRequest
import coil3.network.NetworkResponse
import coil3.network.NetworkResponseBody
import coil3.request.CachePolicy
import coil3.request.Options
import coil3.size.Size
import coil3.toUri
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okio.Buffer
import okio.buffer
import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BrinkArtworkFetcherTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private lateinit var folder: File
    private lateinit var cache: DiskCache
    private lateinit var loader: ImageLoader
    private val served = mutableMapOf<String, Pair<Int, ByteArray>>()
    private val requested = mutableListOf<String>()
    private val network = object : NetworkClient {
        override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (response: NetworkResponse) -> T): T {
            requested += request.url
            val (code, bytes) = served[request.url] ?: (404 to ByteArray(0))
            return block(NetworkResponse(code = code, body = NetworkResponseBody(Buffer().write(bytes))))
        }
    }
    private val offlineFallback = object : Fetcher.Factory<coil3.Uri> {
        override fun create(data: coil3.Uri, options: Options, imageLoader: ImageLoader): Fetcher? = null
    }
    private lateinit var factory: BrinkArtworkFetcher.Factory

    @Before fun setUp() {
        folder = Files.createTempDirectory("artwork").toFile()
        cache = DiskCache.Builder().directory(folder.resolve("cache").toOkioPath()).maxSizeBytes(64L * 1024 * 1024).build()
        loader = ImageLoader.Builder(context).diskCache { cache }.build()
        factory = BrinkArtworkFetcher.Factory(context, { network }, offlineFallback, constrained = false)
    }

    @After fun tearDown() { folder.deleteRecursively() }

    private fun fetch(url: String, px: Int, disk: CachePolicy = CachePolicy.ENABLED, online: Boolean = true) = runBlocking {
        val options = Options(context, size = Size(px, px), diskCachePolicy = disk,
            networkCachePolicy = if (online) CachePolicy.ENABLED else CachePolicy.DISABLED)
        factory.create(url.toUri(), options, loader)?.fetch() as SourceFetchResult?
    }

    private fun SourceFetchResult.bounds() = source.use { source ->
        BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(source.file().toString(), it) }
    }

    private fun image(width: Int, height: Int, format: Bitmap.CompressFormat = Bitmap.CompressFormat.PNG, alpha: Boolean = false,
        noise: Boolean = true): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(if (alpha) Color.argb(120, 200, 40, 40) else Color.rgb(200, 40, 40))
        // Noise keeps the PNG from compressing below the "already small" threshold.
        if (noise) for (x in 0 until width step 3) for (y in 0 until height step 3) {
            bitmap.setPixel(x, y, if (alpha) Color.argb(90, x % 255, y % 255, 9) else Color.rgb(x % 255, y % 255, 9))
        }
        bitmap.setHasAlpha(alpha)
        return ByteArrayOutputStream().also { bitmap.compress(format, if (noise) 100 else 70, it) }.toByteArray()
    }

    @Test fun showRowsUseThePreferredNonBlankCover() {
        assertEquals("episode", brinkShowRowArtwork("show", "episode", true))
        assertEquals("show", brinkShowRowArtwork("show", "episode", false))
        assertEquals("show", brinkShowRowArtwork("show", "  ", true))
        assertEquals("episode", brinkShowRowArtwork("", "episode", false))
    }

    @Test fun concurrentRowsShareFailureAndALaterRequestCanRetry() = runBlocking {
        val release = CompletableDeferred<Unit>()
        var attempts = 0
        fun row() = async(start = CoroutineStart.UNDISPATCHED) {
            runCatching {
                factory.single("cover") {
                    attempts++
                    release.await()
                    throw java.io.IOException("offline")
                }
            }.exceptionOrNull()
        }
        val rows = List(5) { row() }
        release.complete(Unit)
        rows.forEach { assertTrue(it.await() is java.io.IOException) }
        assertEquals(1, attempts)
        assertEquals("fresh", factory.single("cover") { "fresh" })
    }

    @Test fun visibleRowTakesOverWhenTheFirstRowLeaves() = runBlocking {
        val first = launch(start = CoroutineStart.UNDISPATCHED) {
            factory.single("cover") { kotlinx.coroutines.awaitCancellation() }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) { factory.single("cover") { "visible" } }
        first.cancelAndJoin()
        assertEquals("visible", second.await())
    }

    @Test fun originalsAreCachedOnlyAsAShrunkCopy() {
        val url = "https://f.prxu.org/3492/images/a/TILE_3000X3000.png"
        served[url] = 200 to image(2400, 2400)
        val first = fetch(url, 147)!!
        assertEquals(DataSource.NETWORK, first.dataSource)
        assertEquals("image/jpeg", first.mimeType)
        val bounds = first.bounds()
        // A Library row is stored at the Library size, not the 1024 one the player draws.
        assertEquals(512, bounds.outWidth); assertEquals(512, bounds.outHeight)
        assertNull("the original is not kept", cache.openSnapshot(url))

        // The small and large grids read the row's copy.
        val again = fetch(url, 200)!!
        assertEquals(DataSource.DISK, again.dataSource); again.source.close()
        val grid = fetch(url, 493)!!
        assertEquals(DataSource.DISK, grid.dataSource); grid.source.close()
        assertEquals(listOf(url), requested)

        // The player needs more pixels than the Library copy has: it downloads once and keeps 1024.
        val player = fetch(url, 945)!!
        assertEquals(DataSource.NETWORK, player.dataSource)
        assertEquals(1024, player.bounds().outWidth)
        val playerAgain = fetch(url, 1080)!!
        assertEquals(DataSource.DISK, playerAgain.dataSource); playerAgain.source.close()
        // Colour sampling (64 px, cache only) and larger cached buckets serve smaller requests.
        val sample = fetch(url, 64, CachePolicy.READ_ONLY, online = false)!!
        assertEquals(DataSource.DISK, sample.dataSource); sample.source.close()
        assertEquals(listOf(url, url), requested)

        assertNotNull(cache.openSnapshot(BrinkArtworkSizing.cacheKey(url, 512))?.also { it.close() })
        assertNotNull(cache.openSnapshot(BrinkArtworkSizing.cacheKey(url, 1024))?.also { it.close() })
        assertNull(cache.openSnapshot(BrinkArtworkSizing.cacheKey(url, 256)))
        BrinkArtworkFetcher.openCached(cache, url, 256)!!.close()
    }

    @Test fun offlineLargeRequestsFallBackToTheLibraryCopy() {
        val url = "https://f.prxu.org/3492/images/b/TILE.png"
        served[url] = 200 to image(2400, 2400)
        fetch(url, 168)!!.source.close()
        val offline = fetch(url, 945, CachePolicy.READ_ONLY, online = false)!!
        assertEquals(DataSource.DISK, offline.dataSource)
        assertEquals(512, offline.bounds().outWidth)
        assertEquals(listOf(url), requested)
    }

    @Test fun libraryListAndGridShareOneResizedCopy() {
        val url = "https://image.simplecastcdn.com/images/a/b/3000x3000/tile.jpg?aid=rss_feed"
        // 640 is Simplecast's first size at or above the Library bucket.
        val sized = url.replace("3000x3000", "640x640")
        served[sized] = 200 to image(640, 640, Bitmap.CompressFormat.JPEG)
        fetch(url, 168)!!.source.close()
        val grid = fetch(url, 493)!!
        assertEquals(DataSource.DISK, grid.dataSource); grid.source.close()
        assertEquals(listOf(sized), requested)
    }

    @Test fun resizableHostsAreAskedForTheBucketAndFallBackWhenRefused() {
        val url = "https://image.simplecastcdn.com/images/a/b/3000x3000/tile.jpg?aid=rss_feed"
        val sized = url.replace("3000x3000", "1400x1400")
        served[sized] = 200 to image(1400, 1400, Bitmap.CompressFormat.JPEG)
        fetch(url, 945)!!.source.close()
        assertEquals(listOf(sized), requested)

        requested.clear()
        val other = "https://image.simplecastcdn.com/images/c/d/3000x3000/tile.jpg"
        val larger = other.replace("3000x3000", "640x640")
        served[larger] = 403 to ByteArray(0)
        served[other] = 200 to image(1000, 1000)
        val fallback = fetch(other, 400)!!
        assertEquals(listOf(larger, other), requested)
        assertEquals(512, fallback.bounds().outWidth)
    }

    @Test fun smallRequestsAreStoredAtTheLibraryBucketAndLargeOnesAtTheirOwn() {
        assertEquals(512, BrinkArtworkSizing.storedBucket(256))
        assertEquals(512, BrinkArtworkSizing.storedBucket(512))
        assertEquals(1024, BrinkArtworkSizing.storedBucket(1024))
        assertEquals(2048, BrinkArtworkSizing.storedBucket(2048))
    }

    @Test fun serverErrorsStillReachTheCoverRetryPolicy() {
        val url = "https://image.simplecastcdn.com/images/a/b/3000x3000/tile.jpg"
        served[url.replace("3000x3000", "640x640")] = 503 to ByteArray(0)
        val failure = assertThrows(HttpException::class.java) { fetch(url, 100) }
        assertEquals(503, failure.response.code)
        assertTrue(File(context.cacheDir, "artwork-staging").listFiles().orEmpty().isEmpty())
    }

    @Test fun smallOriginalsAreStoredUnchanged() {
        val url = "https://images.castfire.com/image/661/a.jpg"
        val bytes = image(240, 240, Bitmap.CompressFormat.JPEG, noise = false)
        served[url] = 200 to bytes
        fetch(url, 200)!!.source.close()
        BrinkArtworkFetcher.openCached(cache, url, 200)!!.use { assertArrayEquals(bytes, it.data.toFile().readBytes()) }
    }

    @Test fun rotatedJpegsAreStoredUpright() {
        val url = "https://static.libsyn.com/p/assets/phone-photo.jpg"
        val original = File(folder, "rotated.jpg").apply { writeBytes(image(800, 400, Bitmap.CompressFormat.JPEG)) }
        android.media.ExifInterface(original.path).apply {
            setAttribute(android.media.ExifInterface.TAG_ORIENTATION, android.media.ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        served[url] = 200 to original.readBytes()
        val bounds = fetch(url, 200)!!.bounds()
        assertEquals(400, bounds.outWidth)
        assertEquals(800, bounds.outHeight)
    }

    @Test fun transparentCoversKeepTheirAlpha() {
        val url = "https://static.libsyn.com/p/assets/logo.png"
        served[url] = 200 to image(2400, 2400, alpha = true)
        val result = fetch(url, 200)!!
        assertEquals("image/webp", result.mimeType)
        result.source.close()
    }

    @Test fun opaqueRgbaPngsEncodeAsJpegInsteadOfWebp() {
        val opaque = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        Canvas(opaque).drawColor(Color.rgb(40, 120, 200))
        opaque.setHasAlpha(true)
        assertFalse(BrinkArtworkDownscale.hasTransparency(opaque))

        val interiorAlpha = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        Canvas(interiorAlpha).drawColor(Color.rgb(40, 120, 200))
        interiorAlpha.setHasAlpha(true)
        interiorAlpha.setPixel(32, 32, Color.argb(128, 40, 120, 200))
        assertTrue(BrinkArtworkDownscale.hasTransparency(interiorAlpha))

        val large = Bitmap.createBitmap(1600, 1600, Bitmap.Config.ARGB_8888)
        Canvas(large).drawColor(Color.rgb(200, 40, 40))
        for (x in 0 until 1600 step 3) for (y in 0 until 1600 step 3) {
            large.setPixel(x, y, Color.rgb(x % 255, y % 255, 9))
        }
        large.setHasAlpha(true)
        val url = "https://static.libsyn.com/p/assets/opaque-rgba.png"
        served[url] = 200 to ByteArrayOutputStream().also { large.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        val result = fetch(url, 200)!!
        assertEquals("image/jpeg", result.mimeType)
        result.source.close()
    }

    @Test fun originalsFromEarlierBuildsAreShrunkWithoutDownloading() {
        val url = "https://d3t3ozftmdmh3i.cloudfront.net/staging/episode.jpg"
        cache.openEditor(url)!!.apply { data.toFile().writeBytes(image(1600, 1600)) }.commit()
        val result = fetch(url, 120)!!
        assertEquals(DataSource.DISK, result.dataSource)
        assertEquals(512, result.bounds().outWidth)
        assertTrue(requested.isEmpty())
        assertNull(cache.openSnapshot(url))
    }

    @Test fun unsizedAndOversizedRequestsUseCoilsOwnFetcher() {
        val url = "https://f.prxu.org/a.png"
        val unsized = Options(context, size = Size.ORIGINAL)
        assertNull(factory.create(url.toUri(), unsized, loader))
        assertNull(factory.create(url.toUri(), Options(context, size = Size(3000, 3000)), loader))
        assertNull(factory.create("file:///sdcard/a.png".toUri(), Options(context, size = Size(100, 100)), loader))
        assertNull(factory.create(url.toUri(), Options(context, size = Size(100, 100), diskCacheKey = "custom"), loader))
    }

    @Test fun flingGuardHoldsOnlyDuringCancellationBursts() {
        val guard = BrinkArtworkFlingGuard(windowMs = 1_000, burst = 4)
        assertFalse(guard.holding(0))
        repeat(3) { guard.cancelled(100L + it) }
        assertFalse("a few cancellations are ordinary navigation", guard.holding(200))
        guard.cancelled(300)
        assertTrue(guard.holding(400))
        assertTrue(guard.holding(300 + BrinkArtworkFlingGuard.HOLD_MS))
        assertFalse("rows the list stops on do not wait once cancellations stop landing",
            guard.holding(301 + BrinkArtworkFlingGuard.HOLD_MS))
        assertFalse("the burst ends once scrolling stops", guard.holding(1_400))
    }

    @Test fun rowsCarriedPastStopReadingTheirOriginal() = runBlocking {
        val url = "https://megaphone-images.spotifycdn.com/podcasts/a/image/c.png?max-w=3000"
        val total = 4L * 1024 * 1024
        var read = 0L
        lateinit var row: kotlinx.coroutines.Job
        val slow = object : NetworkClient {
            override suspend fun <T> executeRequest(request: NetworkRequest, block: suspend (response: NetworkResponse) -> T): T {
                val body = object : okio.Source {
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (read >= total) return -1
                        // The row scrolls off once the first part of the original has arrived.
                        if (read >= 64 * 1024) row.cancel()
                        val chunk = minOf(byteCount, 8_192L, total - read)
                        sink.write(ByteArray(chunk.toInt()))
                        read += chunk
                        return chunk
                    }
                    override fun timeout() = okio.Timeout.NONE
                    override fun close() = Unit
                }
                return block(NetworkResponse(code = 200, body = NetworkResponseBody(body.buffer())))
            }
        }
        val streaming = BrinkArtworkFetcher.Factory(context, { slow }, offlineFallback, constrained = false)
        // Started only once assigned: the body is read on an IO thread, and its cancel hook reads [row].
        row = launch(Dispatchers.IO, start = kotlinx.coroutines.CoroutineStart.LAZY) {
            streaming.create(url.toUri(), Options(context, size = Size(147, 147)), loader)!!.fetch()
        }
        row.start()
        row.join()
        assertTrue("read $read of $total bytes", read < 256 * 1024)
        assertNull(BrinkArtworkFetcher.openCached(cache, url, 147))
        assertTrue(File(context.cacheDir, "artwork-staging").listFiles().orEmpty().isEmpty())
    }

    @Test fun coversStillOnScreenAreShrunkBeforeRowsCarriedPast() = runBlocking {
        val gate = BrinkArtworkShrinkGate(1)
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val passingLeft = java.util.concurrent.atomic.AtomicBoolean(false)
        val busy = launch(Dispatchers.IO) { gate.run({ false }) { runBlocking { release.await() }; order += "busy" } }
        delay(50)
        // Queued while its row was on screen, then carried past before a permit freed up.
        val passing = async(Dispatchers.IO) { gate.run({ passingLeft.get() }) { order += "passing" } }
        delay(50)
        val visible = async(Dispatchers.IO) { gate.run({ false }) { order += "visible" } }
        delay(50)
        passingLeft.set(true)
        release.complete(Unit)
        busy.join()
        assertFalse("the passing row hands its permit to the visible one", passing.await())
        assertTrue(visible.await())
        assertEquals(listOf("busy", "visible"), order)
        // With nothing waiting, a finished download for a row carried past is still kept.
        assertTrue(gate.run({ true }) { order += "idle" })
        assertEquals("idle", order.last())
    }

    @Test fun rowsCancelledDuringAFlingNeverReachTheNetwork() = runBlocking {
        val url = "https://megaphone-images.spotifycdn.com/podcasts/a/image/b.png?ixlib=rails-4.3.1&max-w=3000"
        served[url] = 200 to image(1600, 1600)
        repeat(4) { factory.flings.cancelled(android.os.SystemClock.uptimeMillis()) }
        val options = Options(context, size = Size(147, 147))
        val passing = launch(Dispatchers.IO) { factory.create(url.toUri(), options, loader)!!.fetch() }
        delay(100)
        passing.cancelAndJoin()
        assertTrue(requested.isEmpty())
        // A row the list stops on still loads once the hold ends.
        val settled = async(Dispatchers.IO) { factory.create(url.toUri(), options, loader)!!.fetch() as SourceFetchResult }
        settled.await().source.close()
        assertEquals(listOf(url), requested)
    }

    @Test fun downscalePlansFillTheShortSideAndCapTheLongSide() {
        assertEquals(BrinkArtworkDownscale.Target(8, 256, 256), BrinkArtworkDownscale.plan(3000, 3000, 3_000_000, 256))
        assertEquals(BrinkArtworkDownscale.Target(2, 1024, 1024), BrinkArtworkDownscale.plan(3000, 3000, 3_000_000, 1024))
        assertEquals(BrinkArtworkDownscale.Target(4, 512, 128), BrinkArtworkDownscale.plan(4000, 1000, 900_000, 256))
        // Near the bucket in both pixels and bytes: keep it. Heavy files at the bucket size are re-encoded.
        assertNull(BrinkArtworkDownscale.plan(300, 300, 15_000, 256))
        assertEquals(BrinkArtworkDownscale.Target(1, 1024, 1024), BrinkArtworkDownscale.plan(1024, 1024, 1_500_000, 1024))
        assertNull(BrinkArtworkDownscale.plan(0, 300, 15_000, 256))
    }
}
