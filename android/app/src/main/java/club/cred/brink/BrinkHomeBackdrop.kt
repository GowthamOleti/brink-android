@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** One root-owned connection. Pixel offsets never enter root/Home composition. */
@Stable
internal class BrinkHomeBackdropState(initialCanvas: Color = Color.White) {
    private var list by mutableStateOf<LazyListState?>(null)
    internal var targetColor by mutableStateOf<Color?>(null)
        private set
    private var activeHero: String? = null
    private val colors = object : LinkedHashMap<String, Color>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Color>?): Boolean = size > 64
    }
    private val weights = mutableStateMapOf<String, () -> Float>()
    private var paletteRevision by mutableIntStateOf(0)
    private val itemSizes = HashMap<Int, Int>()
    internal var statusColor by mutableStateOf(initialCanvas)
    val darkStatusIcons by derivedStateOf { BrinkHomeBackdropPolicy.darkInk(statusColor) }

    fun attach(listState: LazyListState) {
        if (list !== listState) { itemSizes.clear(); list = listState }
    }
    fun detach(listState: LazyListState) {
        if (list === listState) { list = null; itemSizes.clear() }
    }
    fun selectHero(id: String?) {
        if (id == null) {
            // Keep the colours already published: clearing them when the carousel briefly emptied or shrank
            // left every card that did not happen to recompose without a colour, so the dark canvas showed
            // behind the carousel until something redrew it. The map is bounded and keyed by episode.
            activeHero = null; targetColor = null
        } else {
            activeHero = id
            targetColor = colors[id]?.takeIf { value -> value.alpha > 0f }
        }
    }
    fun observeHero(id: String, weight: () -> Float) { weights[id] = weight }
    fun forgetHero(id: String, weight: () -> Float) { if (weights[id] === weight) weights.remove(id) }
    /** Read only by drawing/contrast sampling: sliding never recomposes the Home feed. */
    internal fun blendedColor(): Color {
        paletteRevision
        return if (weights.isEmpty()) targetColor?.let(BrinkHomeBackdropPolicy::balanced) ?: Color.Transparent
        else BrinkHomeBackdropPolicy.blend(weights.map { (id, weight) -> colors[id] to weight() })
    }
    fun publishHeroColor(id: String, color: Color) {
        // Loading and monochrome covers keep the neutral canvas; never invent a green hue.
        val chroma = maxOf(color.red, color.green, color.blue) - minOf(color.red, color.green, color.blue)
        // A card that already published its artwork colour keeps it while it is briefly unsampled again (a
        // recomposed or re-entered card): dropping to transparent flashed the dark canvas behind the carousel.
        val resolved = color.takeIf { it.alpha > 0f && chroma >= .02f }
            ?: colors[id]?.takeIf { it.alpha > 0f && (color == BrinkArtworkTones.neutral.background || color == BrinkArtworkTones.neutralDark.background) } ?: Color.Transparent
        if (colors[id] != resolved) { colors[id] = resolved; paletteRevision++ }
        if (activeHero == id) targetColor = resolved.takeIf { it.alpha > 0f }
    }
    internal fun scrollOffsetPx(): Float {
        val current = list ?: return 0f
        val index = current.firstVisibleItemIndex
        // Only the first few rows can overlap this finite decoration. Retain bounded prefix
        // measurements while scrolling; a deep restored list intentionally starts off-canvas.
        current.layoutInfo.visibleItemsInfo.forEach { if (it.index < 32) itemSizes[it.index] = it.size }
        if (index >= 32) return Float.POSITIVE_INFINITY
        var prefix = 0L
        for (i in 0 until index) prefix += itemSizes[i] ?: return Float.POSITIVE_INFINITY
        return prefix.toFloat() + current.firstVisibleItemScrollOffset.coerceAtLeast(0)
    }
}

internal val LocalBrinkHomeBackdrop = staticCompositionLocalOf<BrinkHomeBackdropState?> { null }

@Composable
internal fun rememberBrinkHomeBackdropState(): BrinkHomeBackdropState {
    val canvas = MaterialTheme.colorScheme.background
    return remember { BrinkHomeBackdropState(canvas) }
}

/** Cached native gradient brushes on one translated leaf; no image blur or offscreen bitmap. */
@Composable
internal fun BrinkHomeBackdrop(state: BrinkHomeBackdropState, darkTheme: Boolean, canvasColor: Color, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    BoxWithConstraints(modifier.fillMaxSize().background(canvasColor).clipToBounds()) {
        val extension = with(density) { 140.dp.toPx() }
        val heightPx = with(density) { max(480.dp.toPx(), maxHeight.toPx() * .75f) + extension }
        val heightDp = with(density) { heightPx.toDp() }
        // Pixel offsets update the top fade in drawing. The system icons observe only the contrast threshold.
        LaunchedEffect(state, darkTheme, canvasColor, heightPx) {
            snapshotFlow {
                val offset = state.scrollOffsetPx()
                BrinkHomeBackdropPolicy.topColor(state.blendedColor(), darkTheme, canvasColor, offset, heightPx, extension)
            }.collect { state.statusColor = it }
        }
        // Keep shader and contrast sampling geometry identical in short landscape windows.
        // The outer viewport clips this finite, top-aligned layer to the visible Home page.
        Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).requiredHeight(heightDp).graphicsLayer {
            translationY = BrinkHomeBackdropPolicy.translation(state.scrollOffsetPx(), extension, heightPx)
        }.drawWithCache {
            // Only palette interpolation invalidates brushes. Scroll updates this render node's
            // translation; it does not rebuild a brush, rerun HSB math, or compose feed rows.
            val palette = BrinkHomeBackdropPolicy.palette(state.blendedColor(), darkTheme, canvasColor)
            val main = Brush.verticalGradient(*palette.main.map { it.position to it.color }.toTypedArray(), endY = size.height)
            val wash = Brush.verticalGradient(*palette.wash.map { it.position to it.color }.toTypedArray(), endY = size.height)
            onDrawBehind { drawRect(main); drawRect(wash) }
        })
    }
}

/** Pure equivalent of iOS HomeCarouselPageBackground's HSB conditioning and layer stops. */
internal object BrinkHomeBackdropPolicy {
    data class Stop(val position: Float, val color: Color)
    data class Palette(val main: List<Stop>, val wash: List<Stop>)

    fun expansion(size: Float, minSize: Float, maxSize: Float): Float =
        if (!size.isFinite() || !minSize.isFinite() || !maxSize.isFinite()) 0f
        else if (maxSize <= minSize) 1f else ((size - minSize) / (maxSize - minSize)).coerceIn(0f, 1f)

    /** Condition each artwork before mixing. Missing/neutral art fades to the neutral canvas. */
    fun blend(samples: List<Pair<Color?, Float>>): Color {
        var total = 0f; var alpha = 0f; var red = 0f; var green = 0f; var blue = 0f
        for ((source, weight) in samples) {
            if (!weight.isFinite() || weight <= 0f) continue
            total += weight
            if (source == null || source.alpha <= 0f) continue
            val color = balanced(source)
            val amount = weight * source.alpha
            alpha += amount; red += color.red * amount; green += color.green * amount; blue += color.blue * amount
        }
        return if (total <= 0f || alpha <= 0f) Color.Transparent
        else Color(red / alpha, green / alpha, blue / alpha, (alpha / total).coerceIn(0f, 1f))
    }

    fun balanced(source: Color): Color {
        val r = source.red; val g = source.green; val b = source.blue
        val high = max(r, max(g, b)); val low = min(r, min(g, b)); val delta = high - low
        val hue = when {
            delta == 0f -> 0f
            high == r -> ((g - b) / delta / 6f).let { if (it < 0) it + 1f else it }
            high == g -> ((b - r) / delta + 2f) / 6f
            else -> ((r - g) / delta + 4f) / 6f
        }
        val saturation = ((if (high == 0f) 0f else delta / high) * 1.18f + .10f).coerceIn(.32f, .88f)
        val brightness = (high * .78f + .12f).coerceIn(.24f, .72f)
        val sector = hue * 6f
        val fraction = sector - sector.toInt()
        val p = brightness * (1 - saturation)
        val q = brightness * (1 - saturation * fraction)
        val t = brightness * (1 - saturation * (1 - fraction))
        return when (sector.toInt() % 6) {
            0 -> Color(brightness, t, p)
            1 -> Color(q, brightness, p)
            2 -> Color(p, brightness, t)
            3 -> Color(p, q, brightness)
            4 -> Color(t, p, brightness)
            else -> Color(brightness, p, q)
        }
    }
    private fun mix(a: Color, b: Color, fraction: Float): Color {
        val t = fraction.coerceIn(0f, 1f)
        return Color(a.red + (b.red - a.red) * t, a.green + (b.green - a.green) * t,
            a.blue + (b.blue - a.blue) * t, a.alpha + (b.alpha - a.alpha) * t)
    }
    fun palette(base: Color, dark: Boolean, canvas: Color): Palette {
        val mid: Color
        val shade: Color
        val top: Color
        if (dark) {
            top = base; mid = Color(base.red * .76f, base.green * .76f, base.blue * .76f, base.alpha)
            shade = Color(base.red * .52f, base.green * .52f, base.blue * .52f, base.alpha)
        } else {
            top = mix(canvas, base.copy(alpha = 1f), .24f).copy(alpha = base.alpha)
            mid = mix(canvas, base.copy(alpha = 1f), .14f).copy(alpha = base.alpha)
            shade = mix(canvas, base.copy(alpha = 1f), .06f).copy(alpha = base.alpha)
        }
        return Palette(listOf(Stop(0f, top), Stop(.42f, mid), Stop(.74f, shade), Stop(.98f, shade.copy(alpha = 0f))),
            listOf(Stop(0f, base.copy(alpha = base.alpha * if (dark) .22f else .06f)),
                Stop(.48f, base.copy(alpha = base.alpha * if (dark) .12f else .03f)), Stop(.88f, base.copy(alpha = 0f))))
    }
    private fun sample(stops: List<Stop>, position: Float): Color {
        if (position <= stops.first().position) return stops.first().color
        val end = stops.indexOfFirst { it.position >= position }
        if (end < 0) return stops.last().color
        val before = stops[end - 1]; val after = stops[end]
        return mix(before.color, after.color, (position - before.position) / (after.position - before.position))
    }
    private fun composite(front: Color, back: Color): Color {
        val a = front.alpha + back.alpha * (1 - front.alpha)
        if (a <= 0f) return Color.Transparent
        fun channel(f: Float, b: Float) = (f * front.alpha + b * back.alpha * (1 - front.alpha)) / a
        return Color(channel(front.red, back.red), channel(front.green, back.green), channel(front.blue, back.blue), a)
    }
    fun topColor(base: Color, dark: Boolean, canvas: Color, scrollPx: Float, heightPx: Float, extensionPx: Float): Color {
        if (!scrollPx.isFinite() || heightPx <= 0f) return canvas
        val y = ((extensionPx + scrollPx.coerceAtLeast(0f)) / heightPx).coerceIn(0f, 1f)
        val palette = palette(base, dark, canvas)
        return composite(sample(palette.wash, y), composite(sample(palette.main, y), canvas))
    }
    fun translation(scrollPx: Float, extensionPx: Float, heightPx: Float): Float =
        if (!scrollPx.isFinite()) -heightPx else (-extensionPx - scrollPx.coerceAtLeast(0f)).coerceAtLeast(-heightPx)
    fun darkInk(color: Color): Boolean {
        fun linear(value: Float): Double = if (value <= .04045f) value / 12.92 else ((value + .055) / 1.055).pow(2.4)
        return .2126 * linear(color.red) + .7152 * linear(color.green) + .0722 * linear(color.blue) > .179
    }
}
