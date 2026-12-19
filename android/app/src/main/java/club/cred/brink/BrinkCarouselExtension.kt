package club.cred.brink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.util.LruCache
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private const val Side = 96
private const val Overlap = 10
// Eight 96 x 106 ARGB strips, under 320 KiB. Never retain the original covers.
private val extensions by lazy { LruCache<Int, ImageBitmap>(8) }

@Composable
internal fun rememberCarouselExtension(artwork: Int, url: String, fallback: String): CarouselExtension? {
    if (rememberBrinkDeviceProfile().constrained || url.isBlank()) return null
    return key(artwork, url, fallback, LocalBrinkArtworkGeneration.current) {
        val scope = rememberCoroutineScope()
        remember { CarouselExtension(scope) }
    }
}

internal class CarouselExtension(private val scope: CoroutineScope) {
    var image by mutableStateOf<ImageBitmap?>(null)
        private set
    private var render: Job? = null
    val onCover: (Bitmap?) -> Unit = { cover ->
        render?.cancel()
        image = null
        if (cover != null && !cover.isRecycled && cover.config != Bitmap.Config.HARDWARE) {
            val id = cover.generationId
            image = extensions.get(id)
            if (image == null) render = scope.launch {
                val result = withContext(Dispatchers.Default) { renderExtension(cover) }
                extensions.put(id, result)
                image = result
            }
        }
    }
}

// Overlap the cover so the stretched pixels fade in before the seam.
internal fun Modifier.carouselExtension(image: ImageBitmap?): Modifier = if (image == null) this else drawBehind {
    val overlap = (size.width * Overlap / Side).roundToInt()
    val height = size.height.roundToInt()
    val rows = (size.height * Side / size.width.coerceAtLeast(1f)).roundToInt().coerceIn(1, Side)
    drawImage(image, srcSize = IntSize(Side, Overlap + rows),
        dstOffset = IntOffset(0, -overlap), dstSize = IntSize(size.width.roundToInt(), height + overlap))
}

private fun renderExtension(cover: Bitmap): ImageBitmap {
    val side = minOf(cover.width, cover.height)
    val x = (cover.width - side) / 2
    val y = (cover.height - side) / 2
    val small = Bitmap.createBitmap(Side, 1, Bitmap.Config.ARGB_8888)
    Canvas(small).drawBitmap(cover, Rect(x, y + side - 1, x + side, y + side), Rect(0, 0, Side, 1), Paint(Paint.FILTER_BITMAP_FLAG))
    val pixels = IntArray(Side)
    small.getPixels(pixels, 0, Side, 0, 0, Side, 1)
    return Bitmap.createBitmap(carouselExtensionPixels(pixels), Side, Side + Overlap, Bitmap.Config.ARGB_8888).asImageBitmap()
}

// Blur horizontally, then stretch the same edge down through the entire details area.
internal fun carouselExtensionPixels(pixels: IntArray): IntArray {
    val output = IntArray(Side * (Side + Overlap))
    for (x in 0 until Side) {
        val first = maxOf(0, x - 14)
        val last = minOf(Side - 1, x + 14)
        var r = 0
        var g = 0
        var b = 0
        var a = 0
        for (i in first..last) {
            val color = pixels[i]
            val alpha = color ushr 24
            a += alpha
            r += (color shr 16 and 255) * alpha
            g += (color shr 8 and 255) * alpha
            b += (color and 255) * alpha
        }
        if (a == 0) continue
        val rgb = (r / a shl 16) or (g / a shl 8) or (b / a)
        val alpha = a / (last - first + 1)
        for (row in -Overlap until Side) {
            // The cover already fades to the card surface. Keep this tint continuous
            // across the join so a white edge cannot paint a stripe through the title.
            val t = ((row + Overlap) / Overlap.toFloat()).coerceIn(0f, 1f)
            val opacity = .14f * t * t * (3f - 2f * t)
            output[(row + Overlap) * Side + x] = rgb or ((alpha * opacity).roundToInt() shl 24)
        }
    }
    return output
}
