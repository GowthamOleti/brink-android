@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.animation.Animatable
import androidx.compose.animation.core.AnimationSpec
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** One root-owned connection. Pixel offsets never enter root/Home composition. */
@Stable
internal class BrinkHomeBackdropState(initialCanvas: Color = Color.White) {
    private var list by mutableStateOf<LazyListState?>(null)
    /** The artwork colour the backdrop settles on, before conditioning. Transparent leaves the canvas. */
    internal var targetColor by mutableStateOf(Color.Transparent)
        private set
    /** What is drawn: the conditioned target, or the way there. */
    private var shown by mutableStateOf(Color.Transparent)
    // Snapshot state, so [follow] restarts the hold for each card the carousel comes to rest on.
    private var activeHero by mutableStateOf<String?>(null)
    private var holding = false
    private val colors = object : LinkedHashMap<String, BrinkHomeBackdropPolicy.HeroColor>(64, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, BrinkHomeBackdropPolicy.HeroColor>?): Boolean = size > 64
    }
    private val itemSizes = HashMap<Int, Int>()
    internal var statusColor by mutableStateOf(initialCanvas)
    var darkHeaderInk by mutableStateOf(BrinkHomeBackdropPolicy.darkInk(initialCanvas))
    // The header and gradient scroll together. Sample the centre of the first item in content coordinates.
    internal fun headerCenterPx(): Float {
        val info = list?.layoutInfo ?: return 0f
        val header = info.visibleItemsInfo.firstOrNull { it.key == "home-header" } ?: return 0f
        return info.beforeContentPadding + header.size / 2f
    }
    val darkStatusIcons by derivedStateOf { BrinkHomeBackdropPolicy.darkInk(statusColor) }

    fun attach(listState: LazyListState) {
        if (list !== listState) { itemSizes.clear(); list = listState }
    }
    fun detach(listState: LazyListState) {
        if (list === listState) { list = null; itemSizes.clear() }
    }
    /**
     * The card the carousel came to rest on, or null when there is none. The backdrop used to blend every composed
     * card by its live width, so it followed each card a fling passed, and the side cards' colours arriving or
     * changing moved it while the centre card stood still.
     */
    fun selectHero(id: String?) {
        if (id == activeHero) return
        activeHero = id
        // Until this card's own colour is known the last colour stays, instead of fading through the canvas or
        // the show-cover stand-in on the way. The colours already published are kept (bounded, keyed by episode).
        holding = true
        retarget()
    }
    /** Read only by drawing/contrast sampling: sliding never recomposes the Home feed. */
    internal fun displayedColor(): Color = shown
    /** [ownCover] is the card's own cover sample; otherwise [color] is a loading placeholder or show-cover stand-in. */
    fun publishHeroColor(id: String, color: Color, ownCover: Boolean) {
        val known = colors[id]
        val next = BrinkHomeBackdropPolicy.merge(known, color, ownCover) ?: return
        if (next != known) colors[id] = next
        if (activeHero == id) retarget()
    }
    /** The settled card's own colour did not arrive in time: show what it has, its stand-in or the canvas. */
    internal fun stopHolding(id: String?) {
        if (id == activeHero && holding) { holding = false; retarget() }
    }
    private fun retarget() {
        targetColor = BrinkHomeBackdropPolicy.target(activeHero?.let { colors[it] }, targetColor, holding)
    }
    /** Runs while the backdrop is shown: one effects-spring transition per target, and the hold's deadline. */
    internal suspend fun follow(spec: () -> AnimationSpec<Color>) {
        coroutineScope {
            launch {
                snapshotFlow { activeHero }.collectLatest { id -> delay(BrinkHomeBackdropPolicy.HOLD_MS); stopHolding(id) }
            }
            // Hidden meanwhile: show the target as it is rather than replay a change nobody saw.
            val color = Animatable(BrinkHomeBackdropPolicy.conditioned(targetColor))
            shown = color.value
            snapshotFlow { targetColor }.collectLatest { target ->
                val goal = BrinkHomeBackdropPolicy.conditioned(target).takeIf { it.alpha > 0f } ?: color.value.copy(alpha = 0f)
                // From the bare canvas only the opacity rises; the hue never passes through black.
                if (color.value.alpha <= 0f) { color.snapTo(goal.copy(alpha = 0f)); shown = color.value }
                color.animateTo(goal, spec()) { shown = value }
            }
        }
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
        val colorSpec by rememberUpdatedState(MaterialTheme.motionScheme.slowEffectsSpec<Color>())
        LaunchedEffect(state) { state.follow { colorSpec } }
        // Pixel offsets update the top fade in drawing. The system icons observe only the contrast threshold.
        LaunchedEffect(state, darkTheme, canvasColor, heightPx) {
            snapshotFlow {
                val offset = state.scrollOffsetPx()
                BrinkHomeBackdropPolicy.topColor(state.displayedColor(), darkTheme, canvasColor, offset, heightPx, extension)
            }.collect { state.statusColor = it }
        }
        LaunchedEffect(state, darkTheme, canvasColor, heightPx) {
            snapshotFlow {
                BrinkHomeBackdropPolicy.darkInk(BrinkHomeBackdropPolicy.topColor(state.displayedColor(),
                    darkTheme, canvasColor, state.headerCenterPx(), heightPx, extension))
            }.collect { state.darkHeaderInk = it }
        }
        // Keep shader and contrast sampling geometry identical in short landscape windows.
        // The outer viewport clips this finite, top-aligned layer to the visible Home page.
        Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).requiredHeight(heightDp).graphicsLayer {
            translationY = BrinkHomeBackdropPolicy.translation(state.scrollOffsetPx(), extension, heightPx)
        }.drawWithCache {
            // Only palette interpolation invalidates brushes. Scroll updates this render node's
            // translation; it does not rebuild a brush, rerun HSB math, or compose feed rows.
            val palette = BrinkHomeBackdropPolicy.palette(state.displayedColor(), darkTheme, canvasColor)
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

    /** How long a settled card still loading its own cover keeps the previous colour. */
    const val HOLD_MS = 1_500L

    /** A card's colour as the backdrop knows it. [ownCover] marks the card's own cover sample. */
    data class HeroColor(val color: Color, val ownCover: Boolean)

    /**
     * Fold a card's newly published colour into what is known about it. A loading placeholder adds nothing, a
     * show-cover stand-in is kept only until the card's own sample, and that sample is never replaced by a stand-in
     * again (a recomposed or re-entered card starts from one). Monochrome covers keep the canvas, in light and dark.
     */
    fun merge(known: HeroColor?, color: Color, ownCover: Boolean): HeroColor? = when {
        ownCover -> HeroColor(if (chromatic(color)) color else Color.Transparent, true)
        known?.ownCover == true -> known
        chromatic(color) -> HeroColor(color, false)
        else -> known
    }

    /**
     * What the backdrop settles on for the card at rest: its own colour as soon as it is known. While [holding], a
     * card still loading keeps [current], so the backdrop moves once; afterwards it shows the stand-in or the canvas.
     */
    fun target(card: HeroColor?, current: Color, holding: Boolean): Color = when {
        card != null && card.ownCover -> card.color
        holding -> current
        else -> card?.color ?: Color.Transparent
    }

    /** Loading and monochrome covers keep the neutral canvas; never invent a green hue. */
    fun conditioned(color: Color): Color = if (color.alpha > 0f) balanced(color) else Color.Transparent

    private fun chromatic(color: Color): Boolean =
        color.alpha > 0f && max(color.red, max(color.green, color.blue)) - min(color.red, min(color.green, color.blue)) >= .02f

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
