package club.cred.brink

import androidx.core.graphics.scale

import androidx.core.graphics.createBitmap

import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import java.lang.ref.WeakReference

/** Widget colours as ARGB ints, ready for RemoteViews tint calls. */
internal data class BrinkWidgetPalette(
    val surface: Int, val ink: Int, val muted: Int, val container: Int, val accent: Int, val onAccent: Int,
)

/**
 * Material 3 Expressive dressing for the RemoteViews widgets: artwork clipped to a cookie shape and a palette taken
 * from the artwork. Both are computed once per artwork bitmap and kept only for the last one, so a widget refresh
 * costs one small sample and at most one extra bitmap the size of the widget artwork (160 px).
 */
internal object BrinkWidgetArt {
    private const val SAMPLE = 24

    private var shapedFor: WeakReference<Bitmap>? = null
    private var shaped: Bitmap? = null
    private var dominantFor: WeakReference<Bitmap>? = null
    private var dominantPaletteCache: BrinkWidgetPalette? = null
    private var paletteFor: WeakReference<Bitmap>? = null
    private var paletteNight = false
    private var palette: BrinkWidgetPalette? = null

    // RemoteViews cannot host a Compose shape. Rasterize the same library polygon as the app.
    @OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
    private fun coverPath(size: Float) = Path().apply {
        val curves = androidx.compose.material3.MaterialShapes.Cookie12Sided.cubics
        moveTo(curves.first().anchor0X * size, curves.first().anchor0Y * size)
        for (curve in curves) {
            cubicTo(curve.control0X * size, curve.control0Y * size,
                curve.control1X * size, curve.control1Y * size,
                curve.anchor1X * size, curve.anchor1Y * size)
        }
        close()
    }

    @Synchronized fun cookie(source: Bitmap): Bitmap? {
        if (shapedFor?.get() === source) shaped?.let { return it }
        val size = minOf(source.width, source.height)
        if (size <= 0) return null
        val out = runCatching { createBitmap(size, size) }.getOrNull() ?: return null
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            // Centre-crop non-square covers.
            setLocalMatrix(android.graphics.Matrix().apply {
                setTranslate(-(source.width - size) / 2f, -(source.height - size) / 2f)
            })
        }
        Canvas(out).drawPath(coverPath(size.toFloat()), Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader })
        shaped = out
        shapedFor = WeakReference(source)
        return out
    }

    /** Centre-cropped rounded-square artwork for pre-API-31 RemoteViews where clipToOutline is unavailable. */
    fun rounded(source: Bitmap, cornerRadiusPx: Float): Bitmap? {
        val size = minOf(source.width, source.height)
        if (size <= 0) return null
        val out = runCatching { createBitmap(size, size) }.getOrNull() ?: return null
        val shader = BitmapShader(source, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(android.graphics.Matrix().apply {
                setTranslate(-(source.width - size) / 2f, -(source.height - size) / 2f)
            })
        }
        val radius = cornerRadiusPx.coerceIn(0f, size / 2f)
        Canvas(out).drawRoundRect(
            0f, 0f, size.toFloat(), size.toFloat(), radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply { this.shader = shader },
        )
        return out
    }

    fun night(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES

    /** Artwork tones, or null for neutral covers so the widget keeps its monochrome surface. */
    @Synchronized fun palette(source: Bitmap, night: Boolean): BrinkWidgetPalette? {
        if (paletteFor?.get() === source && paletteNight == night) return palette
        val result = runCatching { sample(source, night) }.getOrNull()
        palette = result
        paletteFor = WeakReference(source)
        paletteNight = night
        return result
    }

    private fun sample(source: Bitmap, night: Boolean): BrinkWidgetPalette? {
        val small = source.scale(SAMPLE, SAMPLE, true)
        val pixels = IntArray(SAMPLE * SAMPLE)
        small.getPixels(pixels, 0, SAMPLE, 0, 0, SAMPLE, SAMPLE)
        if (small !== source) small.recycle()
        val swatch = BrinkArtworkTones.sample(pixels, SAMPLE, SAMPLE, 1f) ?: return null
        val family = swatch.playerAmbient ?: return null
        return fromFamily(family, swatch.background, swatch.accent, night)
    }

    internal fun fromFamily(family: Color, pastel: Color, lightAccent: Color, night: Boolean): BrinkWidgetPalette {
        val hue = BrinkArtworkTones.hue(family)
        val high = maxOf(family.red, family.green, family.blue)
        val saturation = if (high <= 0f) 0f else (high - minOf(family.red, family.green, family.blue)) / high
        val surface: Color
        var accent: Color
        if (night) {
            surface = Color.hsv(hue, (saturation * .7f).coerceAtMost(.42f), .20f)
            accent = Color.hsv(hue, saturation.coerceAtMost(.45f), .90f)
        } else {
            surface = pastel
            accent = lightAccent
        }
        accent = BrinkArtworkTones.actionFill(surface, accent)
        val ink = BrinkArtworkTones.ink(surface)
        return BrinkWidgetPalette(
            surface = surface.toArgb(),
            ink = ink.toArgb(),
            muted = lerp(ink, surface, .32f).toArgb(),
            container = lerp(surface, accent, if (night) .22f else .16f).toArgb(),
            accent = accent.toArgb(),
            onAccent = BrinkArtworkTones.ink(accent).toArgb(),
        )
    }

    /** Dominant cover colour palette, or null for pure neutral covers so the widget stays monochrome. */
    @Synchronized fun dominant(source: Bitmap): BrinkWidgetPalette? {
        if (dominantFor?.get() === source) return dominantPaletteCache
        val result = runCatching { sampleDominant(source) }.getOrNull()
        dominantPaletteCache = result
        dominantFor = WeakReference(source)
        return result
    }

    private fun sampleDominant(source: Bitmap): BrinkWidgetPalette? {
        val small = source.scale(SAMPLE, SAMPLE, true)
        val pixels = IntArray(SAMPLE * SAMPLE)
        small.getPixels(pixels, 0, SAMPLE, 0, 0, SAMPLE, SAMPLE)
        if (small !== source) small.recycle()
        val swatch = BrinkArtworkTones.sample(pixels, SAMPLE, SAMPLE, 1f) ?: return null
        val dom = swatch.dominant
        val domChroma = dom?.let { maxOf(it.red, it.green, it.blue) - minOf(it.red, it.green, it.blue) } ?: 0f
        if (swatch.playerAmbient == null && domChroma < .04f) return null
        return dominantPalette(swatch)
    }

    internal fun dominantPalette(swatch: BrinkArtworkSwatch): BrinkWidgetPalette {
        val surface = BrinkArtworkTones.carouselBackground(swatch)
        val ink = BrinkArtworkTones.ink(surface)
        val accent = BrinkArtworkTones.actionFill(surface, swatch.playerAmbient ?: swatch.accent, minimumContrast = 3f)
        return BrinkWidgetPalette(
            surface = surface.toArgb(),
            ink = ink.toArgb(),
            muted = lerp(ink, surface, .28f).toArgb(),
            container = lerp(surface, ink, .14f).toArgb(),
            accent = accent.toArgb(),
            onAccent = BrinkArtworkTones.ink(accent).toArgb(),
        )
    }

    // Explicitly reset tints when a launcher reuses views after a cover or preference change.
    fun colors(context: Context, art: Bitmap?): BrinkWidgetPalette? {
        if (android.os.Build.VERSION.SDK_INT < 31) return null
        val night = night(context)
        if (BrinkWidgetColors.enabled(context)) return wallpaper(context, night)
        return art?.let(::dominant) ?: BrinkWidgetPalette(
            context.getColor(R.color.brink_widget_surface), context.getColor(R.color.brink_widget_ink),
            context.getColor(R.color.brink_widget_muted), context.getColor(R.color.brink_widget_button),
            context.getColor(R.color.brink_widget_accent), context.getColor(R.color.brink_widget_accent_ink),
        )
    }

    /** Wallpaper tones matching Pocket Casts' Glance theme tokens (Android 12+ only). */
    fun wallpaper(context: Context, night: Boolean): BrinkWidgetPalette? {
        if (android.os.Build.VERSION.SDK_INT < 31) return null
        fun c(id: Int) = context.getColor(id)
        fun muted(color: Int) = (color and 0x00FFFFFF) or 0x99000000.toInt()
        return if (night) {
            val ink = c(android.R.color.system_accent2_100)
            BrinkWidgetPalette(
                surface = c(android.R.color.system_accent2_700),
                ink = ink,
                muted = muted(ink),
                container = c(android.R.color.system_accent2_800),
                accent = c(android.R.color.system_accent2_200),
                onAccent = c(android.R.color.system_accent2_800),
            )
        } else {
            val ink = c(android.R.color.system_accent2_900)
            BrinkWidgetPalette(
                surface = c(android.R.color.system_accent2_100),
                ink = ink,
                muted = muted(ink),
                container = c(android.R.color.system_accent2_0),
                accent = c(android.R.color.system_accent2_600),
                onAccent = c(android.R.color.system_accent2_0),
            )
        }
    }
}
