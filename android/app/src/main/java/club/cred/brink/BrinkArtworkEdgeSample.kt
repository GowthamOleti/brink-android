package club.cred.brink

import androidx.compose.ui.graphics.Color
import kotlin.math.abs

/** Edge samples use the uncropped cover, not the dominant title or center color. */
internal object BrinkArtworkEdgeSample {
    data class Edges(val top: Color?, val bottom: Color?)

    fun sample(pixels: IntArray, width: Int, height: Int, percent: Int): Edges {
        if (width <= 0 || height <= 0 || width > pixels.size / height) return Edges(null, null)
        val band = ((height.toLong() * percent.coerceIn(1, 100)) / 100).toInt().coerceAtLeast(1)
        val corner = (width + 19) / 20
        fun edge(startY: Int): Color? {
            val color = majority(pixels, width, startY, band, 0, width) ?: return null
            if (saturation(color) >= .18f || brightness(color) >= .35f) return color
            val left = majority(pixels, width, startY, band, 0, corner) ?: return color
            val right = majority(pixels, width, startY, band, width - corner, width) ?: return color
            if (minOf(saturation(left), saturation(right)) <= .30f || minOf(brightness(left), brightness(right)) <= .45f) return color
            if (maxOf(abs(left.red - right.red), abs(left.green - right.green), abs(left.blue - right.blue)) >= .12f) return color
            return Color((left.red + right.red) / 2, (left.green + right.green) / 2, (left.blue + right.blue) / 2)
        }
        return Edges(edge(0), edge(height - band))
    }

    /** Player ambient tint follows iOS's weighted sRGB histograms, not the edges. */
    fun playerAmbient(pixels: IntArray): Color? {
        val general = DoubleArray(512 * 4)
        val vibrant = DoubleArray(512 * 4)
        fun add(bins: DoubleArray, k: Int, r: Double, g: Double, b: Double, w: Double) {
            bins[k] += w; bins[k + 1] += r * w; bins[k + 2] += g * w; bins[k + 3] += b * w
        }
        fun winner(bins: DoubleArray): Int {
            var best = 0
            for (k in bins.indices step 4) if (bins[k] > bins[best]) best = k
            return best
        }
        for (pixel in pixels) {
            val a = (pixel ushr 24) / 255.0
            if (a <= .25) continue
            val r = (pixel ushr 16 and 255) / 255.0
            val g = (pixel ushr 8 and 255) / 255.0
            val b = (pixel and 255) / 255.0
            val v = maxOf(r, g, b)
            val d = v - minOf(r, g, b)
            if (v <= .08) continue
            val s = d / v
            if (s < .04 && v > .92) continue
            val h = hue(r, g, b, v, d)
            val skinPenalty = if (h in 0.02..0.14 && s < .58 && v > .20) .36 else 1.0
            val common = a * (.55 + v * .45) * skinPenalty
            val k = ((r.times(7).toInt() shl 6) or (g.times(7).toInt() shl 3) or b.times(7).toInt()) * 4
            add(general, k, r, g, b, common * maxOf(.06, s))
            if (s >= .22 && v in 0.14..0.95) add(vibrant, k, r, g, b, common * (.85 * s + .15))
        }
        val generalKey = winner(general)
        if (general[generalKey] <= 0) return null
        val vibrantKey = winner(vibrant)
        val useVibrant = vibrant[vibrantKey] >= general[generalKey] * .30
        val bins = if (useVibrant) vibrant else general
        val k = if (useVibrant) vibrantKey else generalKey
        val r = bins[k + 1] / bins[k]
        val g = bins[k + 2] / bins[k]
        val b = bins[k + 3] / bins[k]
        val v = maxOf(r, g, b)
        val d = v - minOf(r, g, b)
        return Color.hsv((hue(r, g, b, v, d) * 360).toFloat(), (d / v * 1.35).toFloat().coerceIn(.10f, .98f),
            (v * 1.08).toFloat().coerceIn(.20f, .98f))
    }

    private fun hue(r: Double, g: Double, b: Double, max: Double, delta: Double): Double {
        if (delta == 0.0) return 0.0
        val sector = when (max) {
            r -> (g - b) / delta
            g -> (b - r) / delta + 2
            else -> (r - g) / delta + 4
        }
        return ((sector / 6) + 1) % 1
    }

    private fun brightness(c: Color) = maxOf(c.red, c.green, c.blue)
    private fun saturation(c: Color): Float {
        val max = brightness(c)
        return if (max == 0f) 0f else (max - minOf(c.red, c.green, c.blue)) / max
    }

    private fun majority(pixels: IntArray, stride: Int, startY: Int, height: Int, left: Int, right: Int): Color? {
        val buckets = IntArray(512 * 4)
        for (y in startY until (startY + height)) for (x in left until right) {
            val pixel = pixels[y * stride + x]
            if (pixel ushr 24 <= 63) continue
            val r = pixel ushr 16 and 255
            val g = pixel ushr 8 and 255
            val b = pixel and 255
            val index = (((r * 7 / 255) shl 6) or ((g * 7 / 255) shl 3) or (b * 7 / 255)) * 4
            buckets[index]++
            buckets[index + 1] += r
            buckets[index + 2] += g
            buckets[index + 3] += b
        }
        var winner = 0
        for (i in buckets.indices step 4) if (buckets[i] > buckets[winner]) winner = i
        val count = buckets[winner]
        if (count == 0) return null
        return Color(buckets[winner + 1] / (255f * count), buckets[winner + 2] / (255f * count), buckets[winner + 3] / (255f * count))
    }
}
