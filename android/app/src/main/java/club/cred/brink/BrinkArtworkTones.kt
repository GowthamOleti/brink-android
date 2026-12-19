package club.cred.brink

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlin.math.abs
import kotlin.math.pow

internal data class BrinkArtworkSwatch(val background: Color, val accent: Color, val stroke: Color, val source: Color? = null,
    val showEdges: BrinkArtworkEdgeSample.Edges? = null, val playerEdges: BrinkArtworkEdgeSample.Edges? = null,
    val playerAmbient: Color? = null, val dominant: Color? = null, val aspectRatio: Float = 1f)

/** Resolve one artwork family once at image sampling time, not on animation frames. */
internal object BrinkArtworkTones {
    private const val HUE_BUCKETS = 24
    val neutral = BrinkArtworkSwatch(Color(0xFFF1F1F1), Color(0xFF7B7B7B), Color(0xFF4A4A4A))
    /** Loading cards on a dark canvas. */
    val neutralDark = BrinkArtworkSwatch(Color(0xFF262626), Color(0xFFBDBDBD), Color(0xFF8A8A8A))
    fun contrast(a: Color, b: Color): Float {
        val high = maxOf(a.luminance(), b.luminance())
        val low = minOf(a.luminance(), b.luminance())
        return (high + .05f) / (low + .05f)
    }
    /**
     * Black or white text for [surface]. The WCAG ratio alone put black on saturated mid-tones (Radiolab's orange,
     * reds, magentas) where it reads poorly; perceptual contrast prefers white there. White is used only when it reads
     * better and is [readable]; otherwise black, which is then at least 4.5:1. Either way the ink is [readable].
     */
    fun ink(surface: Color): Color {
        val white = perceptualContrast(Color.White, surface)
        val black = perceptualContrast(Color.Black, surface)
        val whiteRatio = contrast(surface, Color.White)
        return if (white > black && whiteRatio >= 3f && (whiteRatio >= 4.5f || white >= BODY_TEXT_LC)) Color.White else Color.Black
    }

    /** Text reads on [surface]: WCAG 4.5:1, or APCA body-text contrast for saturated mid-tones where WCAG misjudges. */
    fun readable(surface: Color, ink: Color): Boolean =
        contrast(surface, ink) >= 4.5f || (contrast(surface, ink) >= 3f && perceptualContrast(ink, surface) >= BODY_TEXT_LC)
    private const val BODY_TEXT_LC = 60f

    /** APCA lightness contrast (0.0.98G-4g) as a magnitude: about 60 reads as body text, 75 is comfortable. */
    fun perceptualContrast(text: Color, surface: Color): Float {
        fun screenY(color: Color): Double {
            val y = .2126729 * color.red.toDouble().pow(2.4) + .7151522 * color.green.toDouble().pow(2.4) +
                .0721750 * color.blue.toDouble().pow(2.4)
            return if (y < .022) y + (.022 - y).pow(1.414) else y
        }
        val foreground = screenY(text)
        val background = screenY(surface)
        val signal = if (background > foreground) (background.pow(.56) - foreground.pow(.57)) * 1.14
            else (background.pow(.65) - foreground.pow(.62)) * 1.14
        return if (abs(signal) < .1) 0f else ((abs(signal) - .027) * 100).toFloat()
    }

    /**
     * A tonal control on a tinted card needs a visible edge: warm covers made both the same peach (1.04:1, the buttons
     * vanished). Deepens [control] toward [accent] (same artwork family), then toward black, until it reaches [minimum]
     * contrast with [surface]. Material's own tonal buttons sit near 1.24:1 on their surface.
     */
    fun separated(control: Color, surface: Color, accent: Color, minimum: Float = 1.2f): Color {
        if (contrast(control, surface) >= minimum) return control
        val deeper = if (accent.luminance() < surface.luminance()) accent else Color.Black
        for (step in 1..20) {
            val candidate = lerp(control, deeper, step * .05f)
            if (contrast(candidate, surface) >= minimum) return candidate
        }
        for (step in 1..20) {
            val candidate = lerp(control, Color.Black, step * .02f)
            if (contrast(candidate, surface) >= minimum) return candidate
        }
        return lerp(control, Color.Black, .4f)
    }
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

    fun sample(pixels: IntArray, width: Int, height: Int, aspectRatio: Float): BrinkArtworkSwatch? {
        // 12-bit color buckets (0..4095) in a flat primitive array: zero boxing or HashMap nodes per pixel.
        val counts = IntArray(4096)
        val firstPixels = IntArray(4096)
        val hues = IntArray(HUE_BUCKETS * 4)
        var visible = 0
        var dominantKey = -1
        var dominantCount = 0
        for (pixel in pixels) {
            if (pixel ushr 24 < 200) continue
            visible++
            val key = colorBucket(pixel)
            val nextCount = counts[key] + 1
            if (nextCount == 1) firstPixels[key] = pixel
            counts[key] = nextCount
            if (nextCount > dominantCount) {
                dominantCount = nextCount
                dominantKey = key
            }
            val red = pixel ushr 16 and 255
            val green = pixel ushr 8 and 255
            val blue = pixel and 255
            val highest = maxOf(red, green, blue)
            val lowest = minOf(red, green, blue)
            val delta = highest - lowest
            if (highest < 30 || delta < 18) continue
            val hueDeg = hueFromRgb(red, green, blue, highest, delta)
            val bin = (hueDeg * (HUE_BUCKETS / 360f)).toInt().coerceAtMost(HUE_BUCKETS - 1) * 4
            hues[bin]++
            hues[bin + 1] += red
            hues[bin + 2] += green
            hues[bin + 3] += blue
        }
        if (dominantKey < 0) return null
        val dominant = Color(firstPixels[dominantKey]).copy(alpha = 1f)
        return swatch(dominant, accentFamily(hues, visible)).copy(
            showEdges = BrinkArtworkEdgeSample.sample(pixels, width, height, percent = 5),
            playerEdges = BrinkArtworkEdgeSample.sample(pixels, width, height, percent = 10),
            dominant = dominant,
            aspectRatio = aspectRatio,
        )
    }

    private fun hueFromRgb(red: Int, green: Int, blue: Int, highest: Int, delta: Int): Float {
        if (delta < 11) return 0f
        val d = delta.toFloat()
        val sector = when (highest) {
            red -> ((green - blue) / d) % 6f
            green -> (blue - red) / d + 2f
            else -> (red - green) / d + 4f
        }
        return ((sector * 60f) + 360f) % 360f
    }

    private fun colorBucket(pixel: Int): Int =
        ((pixel ushr 12) and 0xf00) or ((pixel ushr 8) and 0xf0) or ((pixel ushr 4) and 0xf)

    private fun accentFamily(hues: IntArray, visible: Int): Color? {
        // Nearby shades vote together. A hue needs at least a tenth of the visible cover.
        var bestBin = 0
        var bestCount = 0
        for (bin in hues.indices step 4) {
            val left = (bin - 4).mod(hues.size)
            val right = (bin + 4).mod(hues.size)
            val count = hues[left] + hues[bin] + hues[right]
            if (count > bestCount) {
                bestBin = bin
                bestCount = count
            }
        }
        if (bestCount * 10 < visible) return null
        val left = (bestBin - 4).mod(hues.size)
        val right = (bestBin + 4).mod(hues.size)
        fun average(channel: Int) = (hues[left + channel] + hues[bestBin + channel] + hues[right + channel]) / (255f * bestCount)
        return Color(average(1), average(2), average(3))
    }

    private fun swatch(background: Color, familyColor: Color?): BrinkArtworkSwatch {
        if (familyColor == null) return neutral.copy(source = background)
        val family = hue(familyColor)
        val brightness = maxOf(familyColor.red, familyColor.green, familyColor.blue)
        val saturation = chroma(familyColor) / brightness
        val pastel = Color.hsv(family, saturation.coerceAtMost(.32f), .98f)
        var value = brightness.coerceIn(.55f, .95f)
        val accentSaturation = saturation.coerceAtMost(.70f)
        var accent = Color.hsv(family, accentSaturation, value)
        while (contrast(pastel, accent) < 3f && value > .2f) {
            value -= .02f
            accent = Color.hsv(family, accentSaturation, value)
        }
        val stroke = Color.hsv(family, .45f, .30f)
        return BrinkArtworkSwatch(pastel, accent, stroke, background, playerAmbient = familyColor)
    }

    fun controlContainer(background: Color): Color {
        val spread = chroma(background)
        if (spread < .04f) return lerp(background, Color.White, .65f)
        val brightness = maxOf(background.red, background.green, background.blue)
        return Color.hsv(hue(background), (spread / brightness).coerceAtMost(.28f), .99f)
    }
    fun showBackground(swatch: BrinkArtworkSwatch): Color = swatch.source ?: swatch.background
    fun dominantBackground(swatch: BrinkArtworkSwatch): Color = swatch.dominant ?: showBackground(swatch)
    fun darkEpisodeSurface(swatch: BrinkArtworkSwatch, neutralSurface: Color): Color {
        // A plain border or page of lettering can outnumber the actual cover illustration.
        val dominant = dominantBackground(swatch)
        val tint = dominant.takeIf { chroma(it) >= .04f }
            ?: swatch.playerAmbient?.takeIf { chroma(it) >= .04f }
            ?: swatch.accent.takeIf { chroma(it) >= .04f }
            ?: return neutralSurface
        // Muted covers lose their hue when darkened without a saturation floor.
        val saturation = chroma(tint) / maxOf(tint.red, tint.green, tint.blue)
        return Color.hsv(hue(tint), saturation.coerceIn(.34f, .46f), .25f)
    }

    fun carouselBackground(swatch: BrinkArtworkSwatch): Color {
        val dominant = dominantBackground(swatch)
        // White margins can win the pixel count even when the artwork has a clear color family.
        return if (chroma(dominant) < .04f && minOf(dominant.red, dominant.green, dominant.blue) >= .92f)
            swatch.background else dominant
    }
    fun miniPlayerFill(surface: Color, dominant: Color, accent: Color): Color {
        val color = if (chroma(dominant) >= .04f) dominant else accent
        return actionFill(surface, color, minimumContrast = 3f)
    }

    fun episodePlayFill(swatch: BrinkArtworkSwatch, surface: Color): Color =
        actionFill(surface, swatch.playerAmbient ?: swatch.accent)

    fun actionFill(surface: Color, candidate: Color, minimumContrast: Float = 3f): Color {
        if (contrast(surface, candidate) >= minimumContrast) return candidate
        // Fills separate by luminance, so they head for whichever extreme has the most contrast, not the text ink.
        val target = if (surface.luminance() > .179f) Color.Black else Color.White
        for (step in 1..20) {
            val fill = lerp(candidate, target, step / 20f)
            if (contrast(surface, fill) >= minimumContrast) return fill
        }
        return target
    }
}
