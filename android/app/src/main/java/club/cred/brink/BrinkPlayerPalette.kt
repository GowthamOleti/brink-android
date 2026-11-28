package club.cred.brink

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import android.content.Context
import androidx.compose.ui.platform.LocalContext
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.CachePolicy
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock

internal data class BrinkEdgeArtworkTheme(val colors: ColorScheme, val top: Color, val playColor: Color = colors.primary)
internal data class BrinkCarouselArtwork(val colors: ColorScheme, val aspectRatio: Float)
internal val LocalBrinkCoverTop = compositionLocalOf<Color?> { null }

@Composable
internal fun rememberEdgeArtworkTheme(resource: Int, artworkUrl: String, fallbackUrl: String = "", player: Boolean = false): BrinkEdgeArtworkTheme {
    val sample = key(resource, artworkUrl, fallbackUrl) { rememberArtworkSample(resource, artworkUrl, fallbackUrl, cacheOnly = true) }
    val ambient = if (player && fallbackUrl.isNotBlank() && artworkUrl != fallbackUrl) key(resource, fallbackUrl) {
        rememberArtworkSample(resource, fallbackUrl, "", cacheOnly = true)?.playerAmbient
    } else sample?.playerAmbient
    return remember(sample, player, ambient) {
        val swatch = (sample ?: BrinkArtworkTones.neutral).copy(playerAmbient = ambient)
        val colors = artworkColorScheme(swatch, if (player) ArtworkSurface.Player else ArtworkSurface.ShowEdges)
        val edges = if (player) swatch.playerEdges else swatch.showEdges
        val top = edges?.top ?: colors.background
        BrinkEdgeArtworkTheme(colors, top, playColor = if (player) brinkPlayerPlayColor(swatch) else colors.primary)
    }
}

@Composable
internal fun rememberArtworkColors(resource: Int, artworkUrl: String, cacheOnly: Boolean = false): ColorScheme =
    key(resource, artworkUrl) {
        val dominant = rememberArtworkSample(resource, artworkUrl, fallbackUrl = "", cacheOnly = cacheOnly)
        remember(dominant) { artworkColorScheme(dominant ?: BrinkArtworkTones.neutral, ArtworkSurface.Pastel) }
    }

/** Inbox covers already own image loading; deriving button tones never starts another fetch.
 * Row tints queue behind a small worker budget so a fling cannot fan out one decode per row. */
@Composable
internal fun rememberInboxButtonColors(resource: Int, artworkUrl: String): ColorScheme =
    key(resource, artworkUrl) {
        val dominant = rememberArtworkSample(resource, artworkUrl, fallbackUrl = "", cacheOnly = true, rowAccent = true)
        remember(dominant) { artworkColorScheme(dominant ?: BrinkArtworkTones.neutral, ArtworkSurface.Pastel) }
    }

/** A folder's front cover already owns its image load; sampling never fetches and shares the row budget. */
@Composable
internal fun rememberFolderStackSwatch(resource: Int, artworkUrl: String): BrinkArtworkSwatch? =
    key(resource, artworkUrl) { rememberArtworkSample(resource, artworkUrl, "", cacheOnly = true, rowAccent = true) }

@Composable
internal fun rememberCarouselArtwork(resource: Int, artworkUrl: String): BrinkCarouselArtwork {
    val sample = key(resource, artworkUrl) { rememberArtworkSample(resource, artworkUrl, "", cacheOnly = true) }
    return remember(sample) {
        val swatch = sample ?: BrinkArtworkTones.neutral
        BrinkCarouselArtwork(artworkColorScheme(swatch, ArtworkSurface.Carousel), swatch.aspectRatio)
    }
}

private enum class ArtworkSurface { Pastel, ShowEdges, Player, Carousel }

// A swatch is a handful of colours. Keep enough that scrolling back through a long Inbox or
// show page never re-decodes covers that were already sampled this session.
private val artworkColorCache = android.util.LruCache<String, BrinkArtworkSwatch>(512)
private val artworkSampleLocks = Array(16) { Mutex() }
/** Per-row accents each decode a cover from disk; two at a time leaves cores for frames. */
private val rowAccentSamples = Semaphore(2)
internal fun clearBrinkArtworkColors() { artworkColorCache.evictAll(); BrinkArtworkSwatchStore.clear() }
internal fun cachedBrinkArtworkSwatch(resource: Int, url: String): BrinkArtworkSwatch? {
    val key = BrinkArtworkLoadSignals.key(resource, url)
    return artworkColorCache.get(key) ?: BrinkArtworkSwatchStore.peek(key)
}

@Composable
private fun rememberArtworkSample(resource: Int, artworkUrl: String, fallbackUrl: String, cacheOnly: Boolean,
    rowAccent: Boolean = false): BrinkArtworkSwatch? {
    val context = LocalContext.current.applicationContext
    val sourceKey = BrinkArtworkLoadSignals.key(resource, artworkUrl)
    val fallback = fallbackUrl.takeIf { it.isNotBlank() && it != artworkUrl }
    val fallbackKey = fallback?.let { BrinkArtworkLoadSignals.key(resource, it) }
    val artworkGeneration = LocalBrinkArtworkGeneration.current
    val ready = remember(sourceKey, artworkGeneration) { mutableIntStateOf(0) }
    DisposableEffect(sourceKey, fallbackKey, ready) {
        BrinkArtworkLoadSignals.subscribe(sourceKey, ready)
        fallbackKey?.let { BrinkArtworkLoadSignals.subscribe(it, ready) }
        onDispose {
            BrinkArtworkLoadSignals.unsubscribe(sourceKey, ready)
            fallbackKey?.let { BrinkArtworkLoadSignals.unsubscribe(it, ready) }
        }
    }
    val artwork: Any = artworkUrl.ifBlank { null } ?: resource
    // Load signals restart sampling inside the producer. Reading the counter during composition
    // recomposed the caller each time any cover with this artwork loaded, memory-cache hits
    // included. For the player and show colours that caller is the whole app, so every show-page
    // row that scrolled in recomposed the root.
    // A swatch saved in an earlier session colours the first frame; the producer confirms it.
    val dominant by produceState(artworkColorCache.get(sourceKey) ?: BrinkArtworkSwatchStore.peek(sourceKey),
        sourceKey, fallbackUrl, artworkGeneration, ready) {
        snapshotFlow { ready.intValue }.collectLatest {
            artworkColorCache.get(sourceKey)?.let { value = it; return@collectLatest }
            withContext(Dispatchers.IO) { BrinkArtworkSwatchStore.get(context, sourceKey) }?.let { saved ->
                artworkColorCache.put(sourceKey, saved); value = saved; return@collectLatest
            }
            val budget = rowAccentSamples.takeIf { rowAccent }
            budget?.acquire()
            try {
                artworkSampleLocks[sourceKey.hashCode().mod(artworkSampleLocks.size)].withLock {
                    artworkColorCache.get(sourceKey)?.let { value = it; return@withLock }
                    val (swatch, cacheable) = try { sampleArtwork(context, artwork, fallback, resource, cacheOnly) }
                        catch (cancelled: CancellationException) { throw cancelled }
                        catch (_: Exception) { null to false }
                    value = swatch
                    if (cacheable && swatch != null) {
                        artworkColorCache.put(sourceKey, swatch)
                        BrinkArtworkSwatchStore.put(context, sourceKey, swatch)
                    }
                }
            } finally { budget?.release() }
        }
    }
    return dominant
}

/** Decode a 64px copy of the cover off the main thread. Only the requested artwork is cacheable. */
private suspend fun sampleArtwork(context: Context, artwork: Any, fallback: String?, resource: Int,
    cacheOnly: Boolean): Pair<BrinkArtworkSwatch?, Boolean> = withContext(Dispatchers.IO) {
    suspend fun read(data: Any) = context.imageLoader.execute(
        ImageRequest.Builder(context).data(data).size(64).allowHardware(false).apply {
            if (cacheOnly) { networkCachePolicy(CachePolicy.DISABLED); diskCachePolicy(CachePolicy.READ_ONLY) }
        }.build())
    val result = read(artwork)
    val cacheable = result is SuccessResult
    val image = (result as? SuccessResult)?.image ?: fallback?.let {
        (read(it) as? SuccessResult)?.image
    } ?: (read(resource) as? SuccessResult)?.image
    val bitmap = image?.toBitmap()
    val swatch = if (bitmap == null) null else {
        val width = bitmap.width.coerceAtMost(64)
        val height = bitmap.height.coerceAtMost(64)
        val pixels = IntArray(width * height)
        if (width == bitmap.width && height == bitmap.height) bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
        else {
            // One JNI copy, then the same nearest-pixel grid as before (not 4,096 getPixel calls).
            val source = IntArray(bitmap.width * bitmap.height)
            bitmap.getPixels(source, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            for (index in pixels.indices) {
                val x = ((index % width + .5) * bitmap.width / width).toInt()
                val y = ((index / width + .5) * bitmap.height / height).toInt()
                pixels[index] = source[y * bitmap.width + x]
            }
        }
        val buckets = mutableMapOf<Int, Int>()
        val allBuckets = mutableMapOf<Int, Int>()
        fun bucket(red: Int, green: Int, blue: Int) = ((red shr 4) shl 8) or ((green shr 4) shl 4) or (blue shr 4)
        for (pixel in pixels) {
            if (android.graphics.Color.alpha(pixel) < 200) continue
            val red = android.graphics.Color.red(pixel)
            val green = android.graphics.Color.green(pixel)
            val blue = android.graphics.Color.blue(pixel)
            val key = bucket(red, green, blue)
            allBuckets[key] = (allBuckets[key] ?: 0) + 1
            // Prefer actual cover color over white margins and black typography.
            val brightness = maxOf(red, green, blue)
            if (brightness < 30 || minOf(red, green, blue) > 235) continue
            buckets[key] = (buckets[key] ?: 0) + 1
        }
        fun swatchColor(key: Int) = Color(((key shr 8) and 15) * 17, ((key shr 4) and 15) * 17, (key and 15) * 17)
        val minimumCount = maxOf(4, allBuckets.values.sum() / 512)
        val candidates = buckets.filterValues { it >= minimumCount }.ifEmpty { buckets }.ifEmpty { allBuckets }
        val ranked = candidates.entries.sortedByDescending { it.value }.map { swatchColor(it.key) }
        // The carousel blends into the most common cover color, including neutral backgrounds.
        val dominantKey = allBuckets.maxByOrNull { it.value }?.key
        val dominantPixel = dominantKey?.let { key ->
            pixels.firstOrNull { pixel -> android.graphics.Color.alpha(pixel) >= 200 &&
                bucket(android.graphics.Color.red(pixel), android.graphics.Color.green(pixel), android.graphics.Color.blue(pixel)) == key }
        }
        val dominantColor = dominantPixel?.let { Color(it).copy(alpha = 1f) }
        val base = (ranked.firstOrNull()?.let { background -> BrinkArtworkTones.swatch(background, ranked.drop(1)) }
            ?: BrinkArtworkTones.neutral).copy(
                dominant = dominantColor,
                aspectRatio = bitmap.width.toFloat() / bitmap.height,
            )
        base.copy(showEdges = BrinkArtworkEdgeSample.sample(pixels, width, height, percent = 5),
            playerEdges = BrinkArtworkEdgeSample.sample(pixels, width, height, percent = 10),
            playerAmbient = BrinkArtworkEdgeSample.playerAmbient(pixels))
    }
    swatch to cacheable
}

/** Match the original Play/Pause palette, including the artwork-edge contrast adjustment. */
internal fun brinkPlayerPlayColor(swatch: BrinkArtworkSwatch): Color {
    val ambient = swatch.playerAmbient
    val originalSurface = swatch.playerEdges?.bottom ?: ambient ?: Color.Black
    return BrinkArtworkTones.actionFill(originalSurface, ambient ?: Color.White)
}

internal fun brinkPlayerBottomColor(swatch: BrinkArtworkSwatch): Color =
    swatch.playerEdges?.bottom ?: BrinkArtworkTones.dominantBackground(swatch)

internal fun brinkPlayerContrastAccent(accent: Color, coverPastel: Color, artworkEdge: Color? = null): Color {
    val reference = lerp(lerp(artworkEdge ?: coverPastel, coverPastel, .42f), Color.White, .55f)
    return BrinkArtworkTones.actionFill(reference, accent, 4.5f)
}

private fun artworkColorScheme(swatch: BrinkArtworkSwatch, surface: ArtworkSurface): ColorScheme {
        val background = when (surface) {
            ArtworkSurface.Pastel -> swatch.background
            ArtworkSurface.ShowEdges -> swatch.showEdges?.bottom ?: BrinkArtworkTones.showBackground(swatch)
            ArtworkSurface.Player -> brinkPlayerBottomColor(swatch)
            ArtworkSurface.Carousel -> BrinkArtworkTones.dominantBackground(swatch)
        }
        val isPlayer = surface == ArtworkSurface.Player
        val accent = if (isPlayer) brinkPlayerContrastAccent(swatch.accent, swatch.background, swatch.playerEdges?.bottom ?: swatch.playerAmbient)
            else BrinkArtworkTones.actionFill(background, swatch.accent)
        val container = if (isPlayer) brinkPlayerButtonPalette(background).fill
            else BrinkArtworkTones.controlContainer(swatch.background, accent)
        val controlInk = BrinkArtworkTones.ink(container)
        val ink = BrinkArtworkTones.ink(background)
        val stroke = if (surface == ArtworkSurface.Pastel) swatch.stroke else ink
        val muted = ink.copy(alpha = .72f)
        // Surface and controls come from the same artwork, with separately validated foreground ink.
        return monochromeColors(false).copy(background = background, surface = background,
            onBackground = ink, onSurface = ink, primary = accent, onPrimary = BrinkArtworkTones.ink(accent),
            primaryContainer = container, onPrimaryContainer = controlInk,
            secondary = accent, onSecondary = BrinkArtworkTones.ink(accent),
            secondaryContainer = container, onSecondaryContainer = controlInk,
            tertiary = accent, onTertiary = BrinkArtworkTones.ink(accent),
            tertiaryContainer = container, onTertiaryContainer = controlInk,
            onSurfaceVariant = muted, outline = stroke, outlineVariant = ink.copy(alpha = .12f),
            surfaceVariant = container, surfaceTint = Color.Transparent,
            surfaceDim = background, surfaceBright = background, surfaceContainerLowest = background,
            primaryFixed = accent, primaryFixedDim = container, onPrimaryFixed = ink, onPrimaryFixedVariant = controlInk,
            secondaryFixed = accent, secondaryFixedDim = container, onSecondaryFixed = ink, onSecondaryFixedVariant = controlInk,
            tertiaryFixed = accent, tertiaryFixedDim = container, onTertiaryFixed = ink, onTertiaryFixedVariant = controlInk,
            surfaceContainerLow = background, surfaceContainer = background, surfaceContainerHigh = background,
            surfaceContainerHighest = background)
}
