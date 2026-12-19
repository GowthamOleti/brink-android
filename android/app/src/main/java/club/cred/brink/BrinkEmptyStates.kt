@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Build
import android.provider.Settings as AndroidSettings
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.roundToInt

internal enum class BrinkEmptyStyle(val pastel: Int) {
    Collection(0), Downloads(1), Offline(2), Search(3), Queue(4);

    val shape get() = when (this) {
        Collection -> BrinkShapes.EmptyState
        Downloads -> MaterialShapes.Cookie4Sided
        Offline -> MaterialShapes.Puffy
        Search -> MaterialShapes.Sunny
        Queue -> MaterialShapes.Clover4Leaf
    }

    /** The two small shapes that sit on the big one's edge, each in a neighbouring pastel. */
    val accents: Pair<RoundedPolygon, RoundedPolygon> get() = when (this) {
        Collection -> MaterialShapes.Flower to MaterialShapes.Gem
        Downloads -> MaterialShapes.SoftBurst to MaterialShapes.Pentagon
        Offline -> MaterialShapes.Cookie9Sided to MaterialShapes.Ghostish
        Search -> MaterialShapes.Puffy to MaterialShapes.Diamond
        Queue -> MaterialShapes.Sunny to MaterialShapes.PuffyDiamond
    }
}

/**
 * The empty state everywhere: no container, just a big pastel shape holding the icon with two small shapes on its
 * edge, then the title, the message and an optional action. The shapes sway gently unless the phone is low on
 * memory or animations are off.
 */
@Composable
internal fun EmptyCollection(
    title: String,
    message: String,
    modifier: Modifier = Modifier,
    icon: ImageVector = BrinkSymbols.Headphones,
    style: BrinkEmptyStyle = BrinkEmptyStyle.Collection,
    compact: Boolean = false,
    centerInList: Boolean = false,
    action: (@Composable () -> Unit)? = null,
) {
    if (centerInList) BrinkListRemainder {
        EmptyCollection(title, message, icon = icon, style = style, compact = compact, modifier = modifier, centerInList = false, action = action)
    } else Box(modifier.fillMaxWidth().padding(horizontal = if (compact) 0.dp else BrinkSpacing.space300,
        vertical = if (compact) BrinkSpacing.space100 else BrinkSpacing.space200), contentAlignment = Alignment.Center) {
        Column(Modifier.widthIn(max = 400.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) BrinkSpacing.space150 else BrinkSpacing.space250)) {
            BrinkEmptyShapes(icon, style, compact)
            Column(horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(if (compact) BrinkSpacing.space50 else BrinkSpacing.space100)) {
                Text(title, Modifier.semantics { heading() }, textAlign = TextAlign.Center,
                    style = if (compact) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.headlineSmallEmphasized)
                if (message.isNotBlank()) Text(message, textAlign = TextAlign.Center,
                    style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            action?.invoke()
        }
    }
}

/**
 * A full-page empty state as a lazy list's or grid's last item, placed straight in its `item {}`: as tall as the
 * list's visible space below the items above it, less the page's floating bottom controls, with the empty state
 * in its middle. Taller content keeps its own height. Its place comes from the frame before, so it stays hidden
 * for that first frame, and it keeps the lowest place seen for a list height, so scrolling never makes it grow.
 */
@Composable
private fun BrinkListRemainder(content: @Composable () -> Unit) {
    val bottom = LocalBrinkPageBottomInset.current + BrinkSpacing.space300
    val place = remember { BrinkListPlace() }
    Layout(content, Modifier.onPlaced { coordinates ->
        place.update(coordinates.parentLayoutCoordinates?.size?.height ?: -1, coordinates.positionInParent().y.roundToInt())
    }) { measurables, constraints ->
        val placeable = measurables.first().measure(constraints.copy(minHeight = 0))
        val viewport = place.viewport
        val target = if (viewport > 0) viewport - place.top - bottom.roundToPx() else 0
        val height = maxOf(placeable.height, target).coerceIn(constraints.minHeight, constraints.maxHeight)
        val shown = viewport != 0
        layout(placeable.width, height) {
            placeable.placeWithLayer(0, (height - placeable.height) / 2) { alpha = if (shown) 1f else 0f }
        }
    }
}

private class BrinkListPlace {
    /** The list's height, or -1 outside a list; 0 until first placed. */
    var viewport by mutableIntStateOf(0)
        private set
    var top by mutableIntStateOf(0)
        private set

    fun update(listHeight: Int, itemTop: Int) {
        val clamped = itemTop.coerceAtLeast(0)
        if (listHeight != viewport) {
            viewport = listHeight
            top = clamped
        } else if (clamped > top) top = clamped
    }
}

/** One swing from side to side. */
private const val EmptySwayMs = 4200
/**
 * The sway goes back and forth this many times, then rests where it started. Swaying for as long as the state was
 * shown cost a frame on both threads 36 times a second, and re-recorded the bottom bar's blur of the page beneath:
 * an offline Discover page left open kept RenderThread near a full core (12-05 and 12-08 screen walks).
 */
internal const val EmptySwayCycles = 2
/**
 * Pause between sway updates, about 28 a second. The slow swing looks the same at this rate as at the full frame
 * rate, and each update still costs a frame on both threads.
 */
private const val EmptySwayStepMs = 28L
private val EmptySwayEasing = FastOutSlowInEasing

/** The sway at [elapsedMs]: -1 to 1 and back, eased at each end. */
internal fun brinkEmptySway(elapsedMs: Long): Float {
    val phase = (elapsedMs % (EmptySwayMs * 2L)).toFloat() / EmptySwayMs
    return if (phase < 1f) -1f + 2f * EmptySwayEasing.transform(phase) else 1f - 2f * EmptySwayEasing.transform(phase - 1f)
}

/**
 * The top-left corner of a [shape]-pixel square placed in a [box]-pixel square: centred, or in a corner inset by
 * [pad]. It rounds the way Box alignment and padding do, so the drawn shapes land on the pixels the old child boxes
 * used. [end] corners swap sides in right-to-left layouts, like [Alignment.TopEnd].
 */
internal fun brinkEmptyShapeOffset(box: Int, shape: Int, pad: Int = 0, corner: BrinkEmptyCorner?, rtl: Boolean): IntOffset {
    if (corner == null) return IntOffset(((box - shape) / 2f).roundToInt(), ((box - shape) / 2f).roundToInt())
    val near = pad
    val far = box - shape - pad
    val atEnd = corner.end != rtl
    return IntOffset(if (atEnd) far else near, if (corner.top) near else far)
}

internal enum class BrinkEmptyCorner(val top: Boolean, val end: Boolean) { TopEnd(true, true), BottomStart(false, false) }

/**
 * The three shapes are drawn by one node inside its own small layer, and the sway is read only while drawing.
 *
 * They used to be three child boxes whose graphicsLayer rotation and translation followed the sway. Those are
 * positional layer properties: every update made Compose call Owner.onLayoutChange for each box, which marks the
 * window's accessibility and content-capture semantics stale and recomputes the rects of the boxes. Rotating the
 * canvas while drawing changes only this layer's display list: no layout, semantics or rect work, and the page's
 * blur source is not recorded again because the page sits in its own layer (see [brinkBackdropSource]).
 */
@Composable
private fun BrinkEmptyShapes(icon: ImageVector, style: BrinkEmptyStyle, compact: Boolean) {
    val (container, ink) = brinkPastelPair(style.pastel)
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val sway = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(decorative) {
        if (!decorative || (coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f) <= 0f) {
            sway.floatValue = 0f
            return@LaunchedEffect
        }
        // Start mid-swing, where the shapes already rest, so the first update does not jump.
        val start = withFrameMillis { it } - EmptySwayMs / 2
        val end = EmptySwayMs / 2 + EmptySwayCycles * EmptySwayMs * 2L
        while (true) {
            val elapsed = withFrameMillis { it } - start
            if (elapsed >= end) break
            sway.floatValue = brinkEmptySway(elapsed)
            delay(EmptySwayStepMs)
        }
        // Whole cycles end on the starting pose, so the shapes settle without a jump.
        sway.floatValue = brinkEmptySway(end)
    }
    val extent = if (compact) 72.dp else 120.dp
    val main = style.shape.toShape()
    val (firstPolygon, secondPolygon) = style.accents
    val first = firstPolygon.toShape()
    val second = secondPolygon.toShape()
    val firstColor = brinkPastelAccent(style.pastel + 1)
    val secondColor = brinkPastelAccent(style.pastel + 3)
    Box(Modifier.size(extent * 1.4f).clearAndSetSemantics { }.graphicsLayer().drawWithCache {
        val box = this.size.width.roundToInt()
        val rtl = layoutDirection == LayoutDirection.Rtl
        val extentPx = extent.toPx()
        val mainSide = extent.roundToPx()
        val firstSide = (extent * .32f).roundToPx()
        val secondSide = (extent * .22f).roundToPx()
        val mainAt = brinkEmptyShapeOffset(box, mainSide, corner = null, rtl = rtl)
        val firstAt = brinkEmptyShapeOffset(box, firstSide, (extent * .05f).roundToPx(), BrinkEmptyCorner.TopEnd, rtl)
        val secondAt = brinkEmptyShapeOffset(box, secondSide, (extent * .08f).roundToPx(), BrinkEmptyCorner.BottomStart, rtl)
        val mainOutline = main.createOutline(Size(mainSide.toFloat(), mainSide.toFloat()), layoutDirection, this)
        val firstOutline = first.createOutline(Size(firstSide.toFloat(), firstSide.toFloat()), layoutDirection, this)
        val secondOutline = second.createOutline(Size(secondSide.toFloat(), secondSide.toFloat()), layoutDirection, this)
        // Each shape turns about its own centre after its vertical shift, as its graphicsLayer did.
        fun DrawScope.shape(outline: Outline, at: IntOffset, side: Int, color: Color, shiftY: Float, degrees: Float) {
            withTransform({
                translate(at.x.toFloat(), at.y + shiftY)
                rotate(degrees, Offset(side / 2f, side / 2f))
            }) { drawOutline(outline, color) }
        }
        onDrawWithContent {
            val swing = sway.floatValue
            shape(mainOutline, mainAt, mainSide, container, 0f, swing * 10f)
            drawContent()
            shape(firstOutline, firstAt, firstSide, firstColor, swing * extentPx * .03f, 12f - swing * 24f)
            shape(secondOutline, secondAt, secondSide, secondColor, -swing * extentPx * .025f, swing * 30f)
        }
    }, contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(extent * .4f), tint = ink)
    }
}

@Composable
internal fun BrinkEmptyAction(label: String, icon: ImageVector? = null, onClick: () -> Unit) {
    val feedback = LocalBrinkFeedback.current
    FilledTonalButton(onClick = { feedback(BrinkHaptic.Press); onClick() }, shapes = ButtonDefaults.shapes(),
        modifier = Modifier.heightIn(min = 48.dp)) {
        if (icon != null) {
            Icon(icon, null, Modifier.size(ButtonDefaults.IconSize))
            Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        }
        Text(label)
    }
}

/** Compact status for a page that still has usable content. */
@Composable
internal fun BrinkCollectionStatus(title: String, message: String, icon: ImageVector, style: BrinkEmptyStyle,
    actionIcon: ImageVector, actionLabel: String, onAction: () -> Unit) {
    val (container, ink) = brinkPastelPair(style.pastel)
    Surface(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space300, vertical = BrinkSpacing.space50),
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
        Row(Modifier.padding(BrinkSpacing.space150), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space150),
            verticalAlignment = Alignment.CenterVertically) {
            BrinkShapedIcon(icon, style.shape, container, ink, size = 44.dp)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(BrinkSpacing.space50)) {
                Text(title, style = MaterialTheme.typography.titleSmallEmphasized)
                Text(message, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            ActionIcon(actionIcon, actionLabel, onClick = onAction)
        }
    }
}

@Composable
internal fun BrinkOfflineState(message: String, hasContent: Boolean = false, compact: Boolean = false,
    centerInList: Boolean = false) {
    val context = LocalContext.current
    val title = stringResource(R.string.brink_empty_offline)
    val label = stringResource(R.string.brink_empty_internet_settings)
    val openSettings: () -> Unit = {
        val action = if (Build.VERSION.SDK_INT >= 29) AndroidSettings.Panel.ACTION_INTERNET_CONNECTIVITY else AndroidSettings.ACTION_WIRELESS_SETTINGS
        try {
            context.startActivity(Intent(action))
        } catch (_: ActivityNotFoundException) {
            context.startActivity(Intent(AndroidSettings.ACTION_SETTINGS))
        }
    }
    if (hasContent) {
        BrinkCollectionStatus(title, message, BrinkSymbols.WifiOff, BrinkEmptyStyle.Offline,
            BrinkSymbols.SettingsIcon, label, openSettings)
    } else {
        EmptyCollection(title, message, icon = BrinkSymbols.WifiOff, style = BrinkEmptyStyle.Offline, compact = compact, centerInList = centerInList) {
            BrinkEmptyAction(label, onClick = openSettings)
        }
    }
}
