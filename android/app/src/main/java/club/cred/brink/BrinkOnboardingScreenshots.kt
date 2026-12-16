package club.cred.brink

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

internal data class BrinkScreenshotLine(val text: String, val heightFraction: Float)
internal data class BrinkScreenshotMatch(val detectedTitle: String, val show: Show)
internal data class BrinkScreenshotReview(val matches: List<BrinkScreenshotMatch>, val unreadableImages: Int)

internal object BrinkOnboardingScreenshots {
    const val ImageLimit = 10
    private const val QueryLimit = 24
    private const val DecodeLimit = 2_400
    private val chrome = setOf("pocket casts", "podcasts", "discover", "filters", "profile", "sort by",
        "search", "library", "settings", "now playing", "up next", "downloaded", "favorites", "downloads",
        "playlists", "new releases", "shows", "episodes", "unplayed", "play", "pause", "see all", "view all")
    private val directExecutor = Executor { it.run() }
    private val clock = Regex("[0-9]{1,2}:[0-9]{2}(\\s*[ap]m)?", RegexOption.IGNORE_CASE)

    suspend fun scan(context: Context, images: List<Uri>, search: suspend (String) -> List<Show>): BrinkScreenshotReview {
        require(images.isNotEmpty() && images.size <= ImageLimit)
        val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        val lines = mutableListOf<BrinkScreenshotLine>()
        var unreadableImages = 0
        try {
            for (image in images.distinct()) {
                val extracted = try { recognize(context, recognizer, image) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { unreadableImages++; emptyList() }
                lines.addAll(extracted)
            }
        } finally { recognizer.close() }

        val candidates = candidates(lines)
        val permits = Semaphore(3)
        val results = coroutineScope {
            candidates.map { title ->
                async {
                    permits.withPermit {
                        withTimeoutOrNull(7_000) {
                            try { matches(title, search(title)) }
                            catch (cancelled: CancellationException) { throw cancelled }
                            catch (_: Exception) { null }
                        }
                    }
                }
            }.awaitAll()
        }
        if (results.isNotEmpty() && results.all { it == null }) {
            error(context.getString(R.string.brink_onboarding_screenshot_unavailable))
        }
        return BrinkScreenshotReview(results.filterNotNull().flatten().distinctBy { it.show.feedUrl }, unreadableImages)
    }

    /** One image's text lines with their relative heights; also used by Search's photo search. */
    internal suspend fun recognize(context: Context, recognizer: TextRecognizer, image: Uri): List<BrinkScreenshotLine> =
        withContext(Dispatchers.IO) {
            ensureActive()
            val bitmap = readBitmap(context, image)
            // Cancellation can stop waiting before the recognizer has finished using the bitmap.
            val task = try { recognizer.process(InputImage.fromBitmap(bitmap, 0)) }
            catch (failure: Exception) { bitmap.recycle(); throw failure }
            val height = bitmap.height
            task.addOnCompleteListener(directExecutor) { bitmap.recycle() }
            task.await().textBlocks.flatMap { block ->
                val rows = block.lines.map { line ->
                    BrinkScreenshotLine(line.text, (line.boundingBox?.height() ?: 0).toFloat() / height)
                }
                if (rows.size == 2 && rows.all { it.text.length in 3..55 }) {
                    rows + BrinkScreenshotLine(rows.joinToString(" ") { it.text }, rows.minOf { it.heightFraction })
                } else rows
            }
        }

    internal fun candidates(lines: List<BrinkScreenshotLine>): List<String> = lines.asSequence()
        .filter { it.heightFraction >= .004f }
        .sortedByDescending { it.heightFraction }
        .mapNotNull { BrinkSearchHistory.normalize(it.text) }
        .filter { it.length in 3..88 && it.count(Char::isLetter) * 2 >= it.length && it.count { char -> char == ' ' } <= 10 &&
            '@' !in it && "://" !in it && !clock.matches(it) }
        .filter { BrinkSearchPolicy.normalizedText(it) !in chrome }
        .distinctBy(BrinkSearchPolicy::normalizedText)
        .take(QueryLimit)
        .toList()

    internal fun matches(detected: String, shows: List<Show>): List<BrinkScreenshotMatch> {
        val normalized = BrinkSearchPolicy.normalizedText(detected)
        if (normalized.isEmpty()) return emptyList()
        val tokens = BrinkSearchPolicy.keywordTokens(detected)
        val exact = shows.filter { BrinkSearchPolicy.normalizedText(it.title) == normalized }
        val candidates = exact.ifEmpty { shows.filter {
            val title = BrinkSearchPolicy.normalizedText(it.title)
            val titleTokens = BrinkSearchPolicy.keywordTokens(it.title)
            oneOcrEdit(normalized, title) || tokens.size >= 2 && (tokens == titleTokens ||
                title.startsWith("$normalized ") && titleTokens.size - tokens.size in 1..2)
        } }
        return candidates.distinctBy(Show::feedUrl).take(3).map { BrinkScreenshotMatch(detected, it) }
    }

    private fun oneOcrEdit(a: String, b: String): Boolean {
        val (shorter, longer) = if (a.length <= b.length) a to b else b to a
        val lengthDifference = longer.length - shorter.length
        if (shorter.length < 7 || lengthDifference > 1) return false
        val firstDifference = shorter.indices.firstOrNull { shorter[it] != longer[it] } ?: return lengthDifference == 1
        val ignored = 1 - lengthDifference
        return shorter.regionMatches(firstDifference + ignored, longer, firstDifference + 1,
            shorter.length - firstDifference - ignored)
    }

    private fun readBitmap(context: Context, uri: Uri): Bitmap {
        val resolver = context.contentResolver
        val limit = if (BrinkDeviceProfile.from(context).constrained) 1_800 else DecodeLimit
        if (Build.VERSION.SDK_INT >= 28) {
            return ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, info, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.memorySizePolicy = ImageDecoder.MEMORY_POLICY_LOW_RAM
                val longest = maxOf(info.size.width, info.size.height)
                if (longest > limit) {
                    val scale = limit.toFloat() / longest
                    decoder.setTargetSize((info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1))
                }
            }
        }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        check(bounds.outWidth > 0 && bounds.outHeight > 0)
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > limit) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return checkNotNull(resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, options) })
    }
}
