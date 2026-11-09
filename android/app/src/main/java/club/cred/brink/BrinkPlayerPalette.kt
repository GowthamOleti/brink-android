package club.cred.brink

import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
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

/** Sample a small cached Coil image once per artwork, never on playback-position updates. */
@Composable
internal fun rememberPlayerColors(episode: Episode): ColorScheme = rememberArtworkColors(episode.artwork, brinkEpisodeArtwork(episode, BrinkArtworkSurface.Player))

@Composable
internal fun rememberArtworkColors(resource: Int, artworkUrl: String): ColorScheme {
    return key(resource, artworkUrl) { loadArtworkColors(resource, artworkUrl, ArtworkSurface.Pastel) }
}

/** Inbox covers already own image loading; deriving button tones never starts another fetch. */
@Composable
internal fun rememberInboxButtonColors(resource: Int, artworkUrl: String): ColorScheme =
    key(resource, artworkUrl) { loadArtworkColors(resource, artworkUrl, ArtworkSurface.Pastel, cacheOnly = true) }

@Composable
internal fun rememberShowColors(resource: Int, artworkUrl: String): ColorScheme =
    key(resource, artworkUrl) { loadArtworkColors(resource, artworkUrl, ArtworkSurface.Show) }

@Composable
internal fun rememberCarouselColors(resource: Int, artworkUrl: String): ColorScheme =
    key(resource, artworkUrl) { loadArtworkColors(resource, artworkUrl, ArtworkSurface.Carousel) }

private enum class ArtworkSurface { Pastel, Show, Carousel }

private val artworkColorCache = android.util.LruCache<String, BrinkArtworkSwatch>(64)

@Composable
private fun loadArtworkColors(resource: Int, artworkUrl: String, surface: ArtworkSurface, cacheOnly: Boolean = false): ColorScheme {
    val context = LocalContext.current.applicationContext
    val cacheKey = BrinkArtworkLoadSignals.key(resource, artworkUrl)
    val ready = remember(cacheKey) { mutableIntStateOf(0) }
    DisposableEffect(cacheKey, ready) {
        BrinkArtworkLoadSignals.subscribe(cacheKey, ready)
        onDispose { BrinkArtworkLoadSignals.unsubscribe(cacheKey, ready) }
    }
    val artwork: Any = artworkUrl.ifBlank { null } ?: resource
    val dominant by produceState<BrinkArtworkSwatch?>(artworkColorCache.get(cacheKey), cacheKey, ready.intValue) {
        artworkColorCache.get(cacheKey)?.let { value = it; return@produceState }
        var cacheable = false
        value = try {
            withContext(Dispatchers.IO) {
                val request = ImageRequest.Builder(context).data(artwork).size(64).allowHardware(false).apply {
                    if (cacheOnly) { networkCachePolicy(CachePolicy.DISABLED); diskCachePolicy(CachePolicy.READ_ONLY) }
                }.build()
                val result = context.imageLoader.execute(request)
                cacheable = result is SuccessResult
                val image = (result as? SuccessResult)?.image ?: (context.imageLoader.execute(
                    ImageRequest.Builder(context).data(resource).size(64).allowHardware(false).build()) as? SuccessResult)?.image
                val bitmap = image?.toBitmap()
                if (bitmap == null) null else {
                    val buckets = mutableMapOf<Int, Int>()
                    val allBuckets = mutableMapOf<Int, Int>()
                    for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
                        val pixel = bitmap.getPixel(x, y)
                        if (android.graphics.Color.alpha(pixel) < 200) continue
                        val red = android.graphics.Color.red(pixel)
                        val green = android.graphics.Color.green(pixel)
                        val blue = android.graphics.Color.blue(pixel)
                        val key = ((red shr 4) shl 8) or ((green shr 4) shl 4) or (blue shr 4)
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
                    ranked.firstOrNull()?.let { background -> BrinkArtworkTones.swatch(background, ranked.drop(1)) }

                }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        if (cacheable) value?.let { artworkColorCache.put(cacheKey, it) }
    }
    return remember(dominant, surface) {
        val swatch = dominant ?: BrinkArtworkTones.neutral
        val background = when (surface) {
            ArtworkSurface.Pastel -> swatch.background
            ArtworkSurface.Show -> BrinkArtworkTones.showBackground(swatch)
            ArtworkSurface.Carousel -> BrinkArtworkTones.carouselBackground(swatch)
        }
        val accent = BrinkArtworkTones.actionFill(background, swatch.accent)
        val container = BrinkArtworkTones.controlContainer(swatch.background, accent)
        val controlInk = BrinkArtworkTones.ink(container)
        val ink = BrinkArtworkTones.ink(background)
        val stroke = if (surface == ArtworkSurface.Pastel) swatch.stroke else ink
        val muted = ink.copy(alpha = .72f)
        // Surface and controls come from the same artwork, with separately validated foreground ink.
        monochromeColors(false).copy(background = background, surface = background,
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
}
