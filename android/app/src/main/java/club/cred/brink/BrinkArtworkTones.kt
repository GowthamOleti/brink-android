package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance

internal data class BrinkArtworkSwatch(val background: Color, val accent: Color, val stroke: Color, val source: Color? = null,
    val showEdges: BrinkArtworkEdgeSample.Edges? = null, val playerEdges: BrinkArtworkEdgeSample.Edges? = null,
    val playerAmbient: Color? = null, val dominant: Color? = null, val aspectRatio: Float = 1f)

/** Resolve one artwork family once at image sampling time, not on animation frames. */
internal object BrinkArtworkTones {
    val neutral = BrinkArtworkSwatch(Color(0xFFF1F1F1), Color(0xFF7B7B7B), Color(0xFF4A4A4A))
    /** Loading cards on a dark canvas. */
    val neutralDark = BrinkArtworkSwatch(Color(0xFF262626), Color(0xFFBDBDBD), Color(0xFF8A8A8A))
    fun contrast(a: Color, b: Color): Float {
        val high = maxOf(a.luminance(), b.luminance())
        val low = minOf(a.luminance(), b.luminance())
        return (high + .05f) / (low + .05f)
    }
    fun ink(surface: Color): Color = if (surface.luminance() > .179f) Color.Black else Color.White
    private fun chroma(color: Color): Float =
        maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)

    fun hue(color: Color): Float {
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

    fun swatch(background: Color, secondary: List<Color>): BrinkArtworkSwatch {
        // Preserve a real dominant hue, but don't let neutral typography suppress a coloured cover.
        val familyColor = if (chroma(background) >= .04f) background
            else secondary.firstOrNull { chroma(it) >= .08f } ?: return neutral.copy(source = background)
        val family = hue(familyColor)
        val pastel = Color.hsv(family, .32f, .98f)
        var value = maxOf(familyColor.red, familyColor.green, familyColor.blue).coerceIn(.55f, .95f)
        val saturation = .70f
        var accent = Color.hsv(family, saturation, value)
        while (contrast(pastel, accent) < 3f && value > .2f) {
            value -= .02f
            accent = Color.hsv(family, saturation, value)
        }
        val stroke = Color.hsv(family, .45f, .30f)
        return BrinkArtworkSwatch(pastel, accent, stroke, background)
    }
    // Bright chromatic controls, never the dark accent used by primary playback.
    fun controlContainer(background: Color, accent: Color): Color {
        val chroma = maxOf(background.red, background.green, background.blue) - minOf(background.red, background.green, background.blue)
        if (chroma < .04f) return lerp(background, Color.White, .65f)
        val family = hue(background)
        var result = Color.hsv(family, .52f, .99f)
        while (result.luminance() < .28f) result = lerp(result, Color.White, .08f)
        return result
    }
    fun showBackground(swatch: BrinkArtworkSwatch): Color = swatch.source ?: swatch.background
    fun dominantBackground(swatch: BrinkArtworkSwatch): Color = swatch.dominant ?: showBackground(swatch)
    fun carouselBackground(swatch: BrinkArtworkSwatch): Color {
        val dominant = dominantBackground(swatch)
        // White margins can win the pixel count even when the artwork has a clear color family.
        return if (chroma(dominant) < .04f && minOf(dominant.red, dominant.green, dominant.blue) >= .92f)
            swatch.background else dominant
    }
    fun episodePlayFill(swatch: BrinkArtworkSwatch, surface: Color): Color {
        val dominant = dominantBackground(swatch)
        val candidate = if (chroma(dominant) >= .08f) dominant else swatch.accent
        return actionFill(surface, candidate)
    }

    fun actionFill(surface: Color, candidate: Color, minimumContrast: Float = 3f): Color {
        if (contrast(surface, candidate) >= minimumContrast) return candidate
        val target = ink(surface)
        for (step in 1..20) {
            val fill = lerp(candidate, target, step / 20f)
            if (contrast(surface, fill) >= minimumContrast) return fill
        }
        return target
    }
}
