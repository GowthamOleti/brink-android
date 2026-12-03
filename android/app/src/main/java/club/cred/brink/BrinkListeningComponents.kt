@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.currentCompositeKeyHashCode
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon

/**
 * Entrances already shown during one visit to a page. Lazy rows leave composition when they scroll away, so without
 * this every row replayed its entrance (and the hero rebuilt its morph) each time it scrolled back into view.
 */
internal class BrinkListeningEntrances {
    private val shown = HashMap<Any, Any?>()

    /** True the first time this call site shows [key]; new data at the same site plays again. */
    fun first(site: Any, key: Any?): Boolean {
        if (site in shown && shown[site] == key) return false
        shown[site] = key
        return true
    }
}

/** Provided by a page for one visit; without it every entrance plays whenever its row is composed. */
internal val LocalBrinkListeningEntrances = staticCompositionLocalOf<BrinkListeningEntrances?> { null }

@Composable
private fun rememberBrinkFirstEntrance(key: Any?): Boolean {
    val entrances = LocalBrinkListeningEntrances.current
    val site = currentCompositeKeyHashCode
    return remember(key) { entrances?.first(site, key) ?: true }
}

@Composable
internal fun rememberBrinkListeningEntrance(key: Any? = Unit): Animatable<Float, *> {
    val animate = rememberBrinkDeviceProfile().decorativeEffects && rememberBrinkFirstEntrance(key)
    val progress = remember(key, animate) { Animatable(if (animate) 0f else 1f) }
    val spec = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    LaunchedEffect(progress) { if (animate) progress.animateTo(1f, spec) }
    return progress
}

@Composable
internal fun BrinkListeningValue(value: String, style: TextStyle, modifier: Modifier = Modifier, order: Long? = null) {
    BrinkChangingText(value, style, modifier, maxLines = 2, order = order)
}

@Composable
internal fun BrinkListeningHero(
    label: String,
    value: String,
    caption: String?,
    icon: ImageVector,
    shape: RoundedPolygon,
    accent: Int,
    modifier: Modifier = Modifier,
    valueOrder: Long? = null,
    recap: Boolean = false,
) {
    val (panel, ink) = brinkPastelPanel(accent)
    val (badge, badgeInk) = brinkPastelPair(accent + 1)
    // The badge morph plays once per visit; scrolling back to the top shows the settled shape.
    val morph = rememberBrinkFirstEntrance(shape)
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = panel, contentColor = ink) {
        BoxWithConstraints(Modifier.padding(BrinkSpacing.large)) {
            val compact = maxWidth < 252.dp || LocalDensity.current.fontScale >= 1.35f
            val illustration: @Composable () -> Unit = {
                val badgeSize = if (compact) 56.dp else 92.dp
                val glyph: @Composable () -> Unit = {
                    Icon(icon, contentDescription = null, Modifier.size(if (compact) 26.dp else 42.dp), tint = badgeInk)
                }
                if (morph) BrinkMorphingBadge(MaterialShapes.Square, shape, badge, size = badgeSize, content = glyph)
                else BrinkShapedBadge(shape, badge, size = badgeSize, content = glyph)
            }
            val metric: @Composable (Modifier) -> Unit = { metricModifier ->
                Column(metricModifier, verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                    Text(label, style = MaterialTheme.typography.titleMediumEmphasized)
                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.surface, contentColor = MaterialTheme.colorScheme.onSurface) {
                        Box(Modifier.padding(horizontal = BrinkSpacing.large, vertical = BrinkSpacing.medium)) {
                            val type = MaterialTheme.typography
                            val display = if (compact) type.headlineMediumEmphasized else type.displaySmallEmphasized
                            val style = if (recap) display.brinkRecapDisplay() else display.copy(fontWeight = FontWeight.W800)
                            val entrance = if (recap) rememberBrinkListeningEntrance() else null
                            val reveal = if (entrance == null) Modifier else Modifier.graphicsLayer {
                                val fraction = entrance.value.coerceIn(0f, 1f)
                                alpha = fraction
                                translationY = 8.dp.toPx() * (1f - fraction)
                            }
                            BrinkListeningValue(value, style, modifier = reveal, order = valueOrder)
                        }
                    }
                    if (caption != null) Text(caption, style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (compact) Column(verticalArrangement = Arrangement.spacedBy(BrinkSpacing.medium)) {
                illustration()
                metric(Modifier.fillMaxWidth())
            } else Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.medium), verticalAlignment = Alignment.CenterVertically) {
                metric(Modifier.weight(1f))
                illustration()
            }
        }
    }
}
