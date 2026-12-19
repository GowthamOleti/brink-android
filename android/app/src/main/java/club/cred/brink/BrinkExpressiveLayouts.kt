@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measured
import androidx.compose.ui.layout.VerticalAlignmentLine
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Pastel accents over the monochrome scheme: lavender, peach, sky, blush and
 * butter (muted in dark mode), always with black/white ink. Deliberately no mint or green, and no wallpaper colour.
 */
private val BrinkPastelsLight = listOf(0xFFE9E3FF, 0xFFFFE4D6, 0xFFDDEBFF, 0xFFFFDDE6, 0xFFFFF0C7).map(::Color)
private val BrinkPastelsDark = listOf(0xFF3A3452, 0xFF4A3529, 0xFF2B3A50, 0xFF4A2C38, 0xFF453D24).map(::Color)
/** The same five hues at about tone 80 for dark pages: darkening peach and butter turns them brown and olive. */
private val BrinkPastelsLifted = listOf(0xFFCDC2FF, 0xFFFFC4A6, 0xFFADCBFF, 0xFFFFB8CB, 0xFFF0D98C).map(::Color)

/**
 * Set by pages built from many pastel pieces (Listening stats and its recap). In dark mode their pastels become
 * [BrinkPastelsLifted] accents with black ink, and large panels go through [brinkPastelPanel] instead.
 */
internal val LocalBrinkLiftedPastels = staticCompositionLocalOf { false }

/** Pastel container and its ink, cycled by index so neighbouring tiles and badges never share a colour. */
@Composable
internal fun brinkPastelPair(index: Int): Pair<Color, Color> {
    val dark = LocalBrinkDarkTheme.current
    val slot = Math.floorMod(index, BrinkPastelsLight.size)
    if (dark && LocalBrinkLiftedPastels.current) return BrinkPastelsLifted[slot] to Color.Black
    val palette = if (dark) BrinkPastelsDark else BrinkPastelsLight
    return palette[slot] to if (dark) Color.White else Color.Black
}

/** The same hue at tone 80: a shape on its own light pastel, or the colour that stays on a black (selected) tile. */
internal fun brinkPastelAccent(index: Int): Color = BrinkPastelsLifted[Math.floorMod(index, BrinkPastelsLifted.size)]

/**
 * A large pastel panel (a hero, a stat tile). Same as [brinkPastelPair] except on lifted dark pages, where a bright
 * panel would glare: there it is the neutral container with a trace of the hue, and white ink.
 */
@Composable
internal fun brinkPastelPanel(index: Int): Pair<Color, Color> {
    if (!LocalBrinkDarkTheme.current || !LocalBrinkLiftedPastels.current) return brinkPastelPair(index)
    val hue = BrinkPastelsLifted[Math.floorMod(index, BrinkPastelsLifted.size)]
    return lerp(MaterialTheme.colorScheme.surfaceContainerHigh, hue, .12f) to Color.White
}

/**
 * Pastel indices for a run of rows that each prefer their own pastel (a settings category's ordinal, say). A row
 * whose pastel would repeat the row above takes the next one, so items keep stable colours and neighbours never match.
 */
internal fun brinkNeighbourPastels(preferred: List<Int>): List<Int> {
    val count = BrinkPastelsLight.size
    val result = ArrayList<Int>(preferred.size)
    preferred.forEach { wanted ->
        val index = Math.floorMod(wanted, count)
        result += if (result.lastOrNull() == index) (index + 1) % count else index
    }
    return result
}

/**
 * M3 Expressive segmented list group: every child becomes its own segment, separated by a [gap], with
 * large outer corners on the group and small inner corners between segments. One layout, one cached path:
 * children keep their own backgrounds and ripples, clipped to their segment.
 */
@Composable
internal fun BrinkSegmentedColumn(
    containerColor: Color,
    modifier: Modifier = Modifier,
    gap: Dp = BrinkSpacing.space25,
    outerCorner: Dp = 24.dp,
    innerCorner: Dp = 4.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    val segments = remember { BrinkSegments() }
    Layout(content = { BrinkSegmentScope.content() }, modifier = modifier.drawWithContent {
        segments.version.intValue // Re-record whenever layout moves a segment.
        val path = segments.path(size.width, outerCorner.toPx(), innerCorner.toPx())
        drawPath(path, containerColor)
        clipPath(path) { this@drawWithContent.drawContent() }
    }) { measurables, constraints ->
        val gapPx = gap.roundToPx()
        val width = constraints.maxWidth.takeIf { it != Constraints.Infinity } ?: constraints.minWidth
        val child = Constraints(minWidth = 0, maxWidth = width, minHeight = 0, maxHeight = Constraints.Infinity)
        val placeables = measurables.map { it.measure(child) }.filter { it.height > 0 }
        val tops = IntArray(placeables.size)
        var y = 0
        placeables.forEachIndexed { index, placeable ->
            if (index > 0) y += gapPx
            tops[index] = y; y += placeable.height
        }
        segments.update(tops, IntArray(placeables.size) { placeables[it].height })
        layout(width, y) {
            placeables.forEachIndexed { index, placeable -> placeable.placeRelative(0, tops[index]) }
        }
    }
}

private class BrinkSegments {
    val version = mutableIntStateOf(0)
    private var tops = IntArray(0)
    private var heights = IntArray(0)
    private var cached: Path? = null
    private var cacheKey = FloatArray(3)

    fun update(nextTops: IntArray, nextHeights: IntArray) {
        if (nextTops.contentEquals(tops) && nextHeights.contentEquals(heights)) return
        tops = nextTops; heights = nextHeights; cached = null
        version.intValue++
    }

    fun path(width: Float, outer: Float, inner: Float): Path {
        cached?.takeIf { cacheKey[0] == width && cacheKey[1] == outer && cacheKey[2] == inner }?.let { return it }
        val path = Path()
        tops.indices.forEach { index ->
            val top = if (index == 0) outer else inner
            val bottom = if (index == tops.lastIndex) outer else inner
            path.addRoundRect(RoundRect(0f, tops[index].toFloat(), width, (tops[index] + heights[index]).toFloat(),
                topLeftCornerRadius = CornerRadius(top), topRightCornerRadius = CornerRadius(top),
                bottomRightCornerRadius = CornerRadius(bottom), bottomLeftCornerRadius = CornerRadius(bottom)))
        }
        cached = path; cacheKey = floatArrayOf(width, outer, inner)
        return path
    }
}

/** Lets section bodies keep their Column-style modifiers; segments are always full width and stacked. */
private object BrinkSegmentScope : ColumnScope {
    override fun Modifier.weight(weight: Float, fill: Boolean): Modifier = this
    override fun Modifier.align(alignment: Alignment.Horizontal): Modifier = this.fillMaxWidth().wrapContentWidth(alignment)
    override fun Modifier.alignBy(alignmentLine: VerticalAlignmentLine): Modifier = this
    override fun Modifier.alignBy(alignmentLineBlock: (Measured) -> Int): Modifier = this
}
