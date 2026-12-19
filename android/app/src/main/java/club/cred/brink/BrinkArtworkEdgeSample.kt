package club.cred.brink

import androidx.compose.ui.graphics.Color
import kotlin.math.abs

/** Match the adjacent surfaces at the seams and leave the middle 90% of the cover untouched. */
internal fun brinkCoverEdgeStops(top: Color, bottom: Color) = arrayOf(
    0f to top, .025f to top.copy(alpha = .35f), .05f to top.copy(alpha = 0f),
    .95f to bottom.copy(alpha = 0f), .975f to bottom.copy(alpha = .35f), 1f to bottom,
)

/** Edge samples use the uncropped cover, not the dominant title or center color. */
internal object BrinkArtworkEdgeSample {
    data class Edges(val top: Color?, val bottom: Color?)

    fun sample(pixels: IntArray, width: Int, height: Int, percent: Int): Edges {
        if (width <= 0 || height <= 0 || width > pixels.size / height) return Edges(null, null)
        val band = ((height.toLong() * percent.coerceIn(1, 100)) / 100).toInt().coerceAtLeast(1)
        val corner = (width + 19) / 20
        val buckets = IntArray(512 * 4)
        fun edge(startY: Int): Color? {
            val color = majority(pixels, width, startY, band, 0, width, buckets) ?: return null
            if (saturation(color) >= .18f || brightness(color) >= .35f) return color
            val left = majority(pixels, width, startY, band, 0, corner, buckets) ?: return color
            val right = majority(pixels, width, startY, band, width - corner, width, buckets) ?: return color
            if (minOf(saturation(left), saturation(right)) <= .30f || minOf(brightness(left), brightness(right)) <= .45f) return color
            if (maxOf(abs(left.red - right.red), abs(left.green - right.green), abs(left.blue - right.blue)) >= .12f) return color
            return Color((left.red + right.red) / 2, (left.green + right.green) / 2, (left.blue + right.blue) / 2)
        }
        return Edges(edge(0), edge(height - band))
    }

    private fun brightness(c: Color) = maxOf(c.red, c.green, c.blue)
    private fun saturation(c: Color): Float {
        val max = brightness(c)
        return if (max == 0f) 0f else (max - minOf(c.red, c.green, c.blue)) / max
    }

    private fun majority(pixels: IntArray, stride: Int, startY: Int, height: Int, left: Int, right: Int, buckets: IntArray): Color? {
        buckets.fill(0)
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
