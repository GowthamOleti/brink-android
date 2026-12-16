package club.cred.brink

import android.os.Build
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.blur.BlurStop
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/** Scroll-driven strength of the edge effects under a floating top bar. */
internal object BrinkProgressiveBlurPolicy {
    /** Strongest blur at the very top edge. */
    val MaxRadius = 20.dp
    /** Scroll distance over which the effects ease in, so a resting page stays sharp. */
    val Ramp = 96.dp
    /** Steps keep scrolling from rebuilding the blur shader every frame. */
    const val Steps = 4

    fun progress(firstIndex: Int, firstOffsetPx: Int, rampPx: Float): Float = when {
        firstIndex > 0 -> 1f
        rampPx <= 0f -> if (firstOffsetPx > 0) 1f else 0f
        else -> (ceil(firstOffsetPx / rampPx * Steps) / Steps).coerceIn(0f, 1f)
    }

    /** Compose's native progressive blur needs RuntimeShader (API 33); the shared policy rules out constrained devices. */
    fun available(sdk: Int, backdropEnabled: Boolean): Boolean = sdk >= 33 && backdropEnabled
}

/** How far a page has scrolled under its floating bar, read only in layer and draw blocks. */
@Stable
internal fun interface BrinkScrollEdge {
    fun progress(rampPx: Float): Float
}

@Composable
internal fun rememberBrinkScrollEdge(state: LazyListState): BrinkScrollEdge = remember(state) {
    BrinkScrollEdge { BrinkProgressiveBlurPolicy.progress(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, it) }
}

@Composable
internal fun rememberBrinkScrollEdge(state: LazyGridState): BrinkScrollEdge = remember(state) {
    BrinkScrollEdge { BrinkProgressiveBlurPolicy.progress(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, it) }
}

@Composable
internal fun rememberBrinkScrollEdge(state: ScrollState): BrinkScrollEdge = remember(state) {
    BrinkScrollEdge { BrinkProgressiveBlurPolicy.progress(0, state.value, it) }
}

@Composable
private fun brinkProgressiveBlurAvailable(): Boolean =
    BrinkProgressiveBlurPolicy.available(Build.VERSION.SDK_INT, LocalBrinkBackdropBlur.current.enabled)

/**
 * Blurs scrolled content progressively beneath a floating top bar [barHeight] tall (status bar included): full
 * strength at the top edge, sharp again below the bar. The scroll position is read in the layer block only, so
 * scrolling never recomposes the page, and a page at rest carries no render effect.
 */
@Composable
internal fun Modifier.brinkProgressiveTopBlur(edge: BrinkScrollEdge, barHeight: Dp): Modifier {
    if (!brinkProgressiveBlurAvailable()) return this
    return blur {
        val progress = edge.progress(BrinkProgressiveBlurPolicy.Ramp.toPx())
        if (progress <= 0f || size.height <= 0.dp || barHeight <= 0.dp) return@blur
        val end = (barHeight / size.height).coerceIn(.01f, 1f)
        val radius = BrinkProgressiveBlurPolicy.MaxRadius * progress
        blurRadiusSpec = BlurRadiusSpec.verticalGradient(listOf(
            BlurStop(0f, radius), BlurStop(end * .45f, radius * .6f), BlurStop(end, 0.dp)))
    }
}

@Composable
internal fun Modifier.brinkProgressiveTopBlur(listState: LazyListState, barHeight: Dp): Modifier =
    brinkProgressiveTopBlur(rememberBrinkScrollEdge(listState), barHeight)

/**
 * A soft wash of the page colour under the status bar and bar buttons that eases in with scrolling. Over the blur
 * it only steadies the status icons; without blur (older or constrained devices) it carries the separation alone.
 */
@Composable
internal fun BrinkProgressiveTopScrim(edge: BrinkScrollEdge, barHeight: Dp) {
    val page = MaterialTheme.colorScheme.background
    val top = if (brinkProgressiveBlurAvailable()) .55f else .9f
    val brush = remember(page, top) {
        Brush.verticalGradient(0f to page.copy(alpha = top), .5f to page.copy(alpha = top * .6f), 1f to page.copy(alpha = 0f))
    }
    Spacer(Modifier.fillMaxWidth().height(barHeight).drawWithCache {
        onDrawBehind {
            val progress = edge.progress(BrinkProgressiveBlurPolicy.Ramp.toPx())
            if (progress > 0f) drawRect(brush, alpha = progress)
        }
    })
}

@Composable
internal fun BrinkProgressiveTopScrim(listState: LazyListState, barHeight: Dp) =
    BrinkProgressiveTopScrim(rememberBrinkScrollEdge(listState), barHeight)

/**
 * A page whose content scrolls the full height while [bar] (Back and the page actions) floats over it and stays put.
 * [content] receives the modifier for its scrolling container and the bar's measured height, which it adds to its
 * top content padding so the first row starts below the bar. The bar must carry its own status-bar inset and draw no
 * container of its own.
 */
@Composable
internal fun BrinkFloatingTopBarPage(
    edge: BrinkScrollEdge,
    modifier: Modifier = Modifier,
    bar: @Composable () -> Unit,
    content: @Composable BoxScope.(scrollModifier: Modifier, barHeight: Dp) -> Unit,
) {
    var barPx by remember { mutableIntStateOf(0) }
    val barHeight = with(LocalDensity.current) { barPx.toDp() }
    Box(modifier) {
        content(Modifier.brinkProgressiveTopBlur(edge, barHeight), barHeight)
        BrinkProgressiveTopScrim(edge, barHeight)
        Box(Modifier.fillMaxWidth().onSizeChanged { barPx = it.height }) { bar() }
    }
}

/**
 * A fixed progressive blur behind the status bar for pages with no floating bar (the tab pages): content scrolling up
 * under the clock and icons softens, then is sharp again at the bottom of the bar. The spec never changes, so scrolling
 * does not rebuild the shader; constrained and older devices keep the tint alone.
 */
@Composable
internal fun Modifier.brinkStatusBarBlur(inset: Dp): Modifier {
    if (inset <= 0.dp || !brinkProgressiveBlurAvailable()) return this
    // The layer includes tab headers, so the blur must end where their content begins.
    return blur {
        if (size.height <= inset) return@blur
        val end = inset / size.height
        blurRadiusSpec = BlurRadiusSpec.verticalGradient(listOf(
            BlurStop(0f, BrinkStatusBarBlurRadius), BlurStop(end * .6f, BrinkStatusBarBlurRadius * .5f), BlurStop(end, 0.dp)))
    }
}

private val BrinkStatusBarBlurRadius = 16.dp
