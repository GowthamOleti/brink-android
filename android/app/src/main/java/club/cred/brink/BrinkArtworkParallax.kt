package club.cred.brink

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp

/** Apply inside the clipped square so the cover moves independently of its edge fade. */
@Composable
internal fun Modifier.brinkArtworkParallax(
    listState: LazyListState?,
    topExtension: Dp,
    separateExtension: Boolean = false,
    paneScroll: ScrollState? = null,
    pageOffset: () -> Float = { 0f },
): Modifier {
    if (!rememberBrinkDeviceProfile().decorativeEffects) return this
    val blurStepCache = remember(LocalDensity.current.density) {
        if (android.os.Build.VERSION.SDK_INT >= 31) arrayOfNulls<androidx.compose.ui.graphics.RenderEffect>(21) else null
    }
    return graphicsLayer {
        val offset = pageOffset()
        val absOffset = kotlin.math.abs(offset)
        val topPx = topExtension.toPx()
        val scrollY = when {
            paneScroll != null -> paneScroll.value.toFloat()
            listState == null -> 0f
            listState.firstVisibleItemIndex == 0 -> listState.firstVisibleItemScrollOffset.toFloat()
            // Detail pages put the toolbar extension in its own item before the cover.
            separateExtension && listState.firstVisibleItemIndex == 1 -> topPx + listState.firstVisibleItemScrollOffset
            else -> size.height
        }
        val shiftX = offset * size.width * 0.08f
        val shiftY = ((scrollY - topPx).coerceAtLeast(0f) * 0.42f).coerceAtMost(size.height * 0.35f)
        val scaleForX = if (size.width > 0f) (kotlin.math.abs(shiftX) * 2f) / size.width else 0f
        scaleX = 1f + scaleForX
        scaleY = 1f + scaleForX
        translationX = shiftX
        translationY = shiftY
        if (android.os.Build.VERSION.SDK_INT >= 31 && blurStepCache != null) {
            // Soft normal isotropic blur while swiping horizontally or scrolling vertically, razor sharp at rest.
            val swipeMotion = (1f - kotlin.math.abs(absOffset * 2f - 1f)).coerceIn(0f, 1f)
            val scrollMotion = if (size.height > 0f) (scrollY / (size.height * 0.55f)).coerceIn(0f, 1f) else 0f
            val blurDp = maxOf(swipeMotion * 6f, scrollMotion * 10f)
            // Quantize to 0.5 dp buckets and reuse RenderEffects so scrolling never allocates native effects per frame.
            val bucket = (blurDp * 2f).toInt().coerceIn(0, blurStepCache.lastIndex)
            renderEffect = if (bucket > 0) {
                blurStepCache[bucket] ?: run {
                    val px = (bucket * 0.5f * density).coerceAtLeast(0.5f)
                    android.graphics.RenderEffect.createBlurEffect(
                        px, px, android.graphics.Shader.TileMode.CLAMP,
                    ).asComposeRenderEffect().also { blurStepCache[bucket] = it }
                }
            } else null
        }
    }
}
