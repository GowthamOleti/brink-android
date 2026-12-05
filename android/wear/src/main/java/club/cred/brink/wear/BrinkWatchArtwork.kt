package club.cred.brink.wear

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.edit
import androidx.wear.compose.material3.MaterialTheme
import java.io.ByteArrayOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Colours a show's screens from its cover, the way the phone's show pages and player do, within the watch's budget:
 * one small cover per show is fetched when a show screen opens, sampled at a few dozen pixels and dropped. Only
 * two colours per show are kept (a bounded SharedPreferences map), so lists never hold bitmaps.
 *
 * [accent] is the saturated colour reserved for play/pause, progress and the main action. [container] is a soft,
 * dark tint of the same hue for secondary controls on the black watch canvas.
 */
internal data class WatchTones(val accent: Color, val onAccent: Color, val container: Color) {
    val onContainer: Color get() = Color.White
}

internal object BrinkWatchArtwork {
    private const val MAX_BYTES = 1_500_000
    private const val MAX_SHOWS = 300
    private const val SAMPLE_PX = 48
    private const val HUE_BUCKETS = 24
    private const val NONE = "none"
    private const val SKIN_MAX_SATURATION = .65f
    /** A colour family needs 1/14 of the cover's (weighted) pixels: enough for a wordmark, not for a stray accent. */
    private const val FAMILY_SHARE = 14
    /** ...of which 1/40 of the cover must be saturated, non-skin colour. */
    private const val DESIGNED_SHARE = 40

    private fun preferences(context: Context) = context.getSharedPreferences("watch-artwork-tones", Context.MODE_PRIVATE)

    /** Cached tones for a show, or null when unknown. A cover without a colour family is remembered as monochrome. */
    fun cached(context: Context, key: String): Result<WatchTones?>? {
        val raw = preferences(context).getString(key, null) ?: return null
        if (raw == NONE) return Result.success(null)
        val parts = raw.split('|').mapNotNull(String::toLongOrNull)
        if (parts.size != 2) return null
        return Result.success(tonesFor(Color(parts[0].toInt()), Color(parts[1].toInt())))
    }

    suspend fun tones(context: Context, podcast: WatchPodcast, store: BrinkWatchCatalogStore): WatchTones? = withContext(Dispatchers.IO) {
        cached(context, podcast.key)?.let { return@withContext it.getOrNull() }
        val tones = try {
            // Shows from the phone's history arrive without a cover link; the feed header names it.
            val artwork = podcast.artwork.ifBlank { store.followedArtwork(podcast.key) }.ifBlank { BrinkWatchCatalog.cover(podcast.feed) }
            if (artwork.isBlank()) null else sample(download(smallCover(artwork)))
        }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { return@withContext null } // Retry on the next visit; never cache a network failure.
        remember(context, podcast.key, tones)
        tones
    }

    private fun remember(context: Context, key: String, tones: WatchTones?) {
        val prefs = preferences(context)
        val known = prefs.all.keys
        prefs.edit {
            if (known.size >= MAX_SHOWS) known.take(known.size - MAX_SHOWS + 1).forEach(::remove)
            putString(key, tones?.let { "${it.accent.toArgb().toLong()}|${it.container.toArgb().toLong()}" } ?: NONE)
        }
    }

    /** Apple's CDN serves any size; ask for 100 px instead of a 3000 px original. */
    internal fun smallCover(url: String): String =
        url.replace(Regex("/[0-9]{2,4}x[0-9]{2,4}(bb|cc|sr)?\\.(jpg|jpeg|png|webp)$", RegexOption.IGNORE_CASE), "/100x100bb.jpg")

    private suspend fun download(url: String): ByteArray = BrinkWatchCatalog.get(url, MAX_BYTES) { input, _ ->
        ByteArrayOutputStream().also { input.copyTo(it) }.toByteArray()
    }

    private fun sample(bytes: ByteArray): WatchTones? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SAMPLE_PX) sample *= 2
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample; inPreferredConfig = Bitmap.Config.ARGB_8888 }) ?: return null
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        bitmap.recycle()
        return family(pixels)?.let(::fromFamily)
    }

    /** The cover's colour family: nearby hues vote together and need [FAMILY_SHARE] of the visible pixels. */
    internal fun family(pixels: IntArray): Color? {
        val hues = IntArray(HUE_BUCKETS * 4)
        val designed = IntArray(HUE_BUCKETS)
        var visible = 0
        for (pixel in pixels) {
            if (pixel ushr 24 < 200) continue
            visible++
            val red = pixel ushr 16 and 255
            val green = pixel ushr 8 and 255
            val blue = pixel and 255
            val highest = maxOf(red, green, blue)
            if (highest < 30 || highest - minOf(red, green, blue) < 18) continue
            val hue = hue(Color(pixel))
            val saturation = (highest - minOf(red, green, blue)) / highest.toFloat()
            // Faces on black-and-white photo covers otherwise turn every such show orange, and a washed-out backdrop would
            // be boosted into a vivid accent the cover doesn't have. Skin-like pixels (warm hue, moderate saturation) and
            // near-grey pixels get a quarter vote; designed colour counts in full.
            val skin = hue <= 45f && saturation in .12f..SKIN_MAX_SATURATION && highest >= 77
            val weight = if (skin || saturation < .25f) 1 else 4
            val bin = (hue * (HUE_BUCKETS / 360f)).toInt().coerceAtMost(HUE_BUCKETS - 1) * 4
            if (weight == 4) designed[bin / 4]++
            hues[bin] += weight; hues[bin + 1] += red * weight; hues[bin + 2] += green * weight; hues[bin + 3] += blue * weight
        }
        visible *= 4
        var best = 0
        var bestCount = 0
        for (bin in hues.indices step 4) {
            val count = hues[(bin - 4).mod(hues.size)] + hues[bin] + hues[(bin + 4).mod(hues.size)]
            if (count > bestCount) { best = bin; bestCount = count }
        }
        if (visible == 0 || bestCount * FAMILY_SHARE < visible) return null
        // A family made of faces alone (a portrait cover) stays monochrome: it needs some designed colour of its own.
        val b = best / 4
        val designedCount = designed[(b - 1).mod(HUE_BUCKETS)] + designed[b] + designed[(b + 1).mod(HUE_BUCKETS)]
        if (designedCount * DESIGNED_SHARE * 4 < visible) return null
        val near = intArrayOf((best - 4).mod(hues.size), best, (best + 4).mod(hues.size))
        fun average(channel: Int) = near.sumOf { hues[it + channel] } / (255f * bestCount)
        return Color(average(1), average(2), average(3))
    }

    /** A bright accent that reads on black, and a dark tint of the same hue that keeps white text comfortable. */
    internal fun fromFamily(family: Color): WatchTones {
        val hue = hue(family)
        val brightness = maxOf(family.red, family.green, family.blue)
        val saturation = ((brightness - minOf(family.red, family.green, family.blue)) / brightness).coerceIn(.35f, .75f)
        // The accent is the one saturated colour on screen (play/pause, progress, main action), so push it a little.
        var accentSaturation = (saturation * 1.3f).coerceIn(.5f, .85f)
        var accent = Color.hsv(hue, accentSaturation, .95f)
        // Deep blues and purples are dark at full value; lift them toward a pastel until they read on black.
        while (contrast(accent, Color.Black) < 5f && accentSaturation > .2f) {
            accentSaturation -= .04f
            accent = Color.hsv(hue, accentSaturation, .97f)
        }
        val container = Color.hsv(hue, (saturation * .7f).coerceAtMost(.5f), .26f)
        return tonesFor(accent, container)
    }

    private fun tonesFor(accent: Color, container: Color) =
        WatchTones(accent, if (contrast(accent, Color.Black) >= contrast(accent, Color.White)) Color.Black else Color.White, container)

    internal fun contrast(a: Color, b: Color): Float {
        val high = maxOf(a.luminance(), b.luminance())
        val low = minOf(a.luminance(), b.luminance())
        return (high + .05f) / (low + .05f)
    }

    internal fun hue(color: Color): Float {
        val high = maxOf(color.red, color.green, color.blue)
        val delta = high - minOf(color.red, color.green, color.blue)
        if (delta < .04f) return 0f
        val sector = when (high) {
            color.red -> ((color.green - color.blue) / delta) % 6f
            color.green -> (color.blue - color.red) / delta + 2f
            else -> (color.red - color.green) / delta + 4f
        }
        return ((sector * 60f) + 360f) % 360f
    }
}

/** Tones for [podcast]: cached ones immediately, otherwise after one small cover fetch. Null keeps the monochrome theme. */
@Composable
internal fun rememberWatchTones(podcast: WatchPodcast?): WatchTones? {
    val context = LocalContext.current
    val tones by produceState(podcast?.let { BrinkWatchArtwork.cached(context, it.key)?.getOrNull() }, podcast?.key, podcast?.artwork) {
        if (podcast != null) value = BrinkWatchArtwork.tones(context, podcast, BrinkWatchApplication.catalog(context))
    }
    return tones
}

/**
 * Re-colours Material roles for one show's screens. The canvas stays black ("build from black"); the accent drives
 * filled buttons, the edge button, play/pause and progress, and the dark tint drives tonal controls. Colours ease in.
 */
@Composable
internal fun BrinkWatchArtworkTheme(tones: WatchTones?, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val motion = tween<Color>(450)
    val accent by animateColorAsState(tones?.accent ?: base.primary, motion, label = "accent")
    val onAccent by animateColorAsState(tones?.onAccent ?: base.onPrimary, motion, label = "onAccent")
    val container by animateColorAsState(tones?.container ?: base.surfaceContainer, motion, label = "container")
    val scheme = base.copy(
        primary = accent, primaryDim = lerp(accent, Color.Black, .12f), onPrimary = onAccent,
        primaryContainer = lerp(container, accent, .25f), onPrimaryContainer = Color.White,
        secondaryContainer = container, onSecondaryContainer = Color.White,
        surfaceContainerLow = lerp(container, Color.Black, .35f), surfaceContainer = container,
        surfaceContainerHigh = lerp(container, Color.White, .08f),
        onSurfaceVariant = lerp(Color(0xFFBDBDBD), accent, .3f),
    )
    MaterialTheme(colorScheme = scheme, typography = MaterialTheme.typography, shapes = MaterialTheme.shapes,
        motionScheme = MaterialTheme.motionScheme, content = content)
}
