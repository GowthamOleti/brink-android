@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.RoundedPolygon

@Composable
internal fun rememberBrinkListeningEntrance(key: Any? = Unit): Animatable<Float, *> {
    val animate = rememberBrinkDeviceProfile().decorativeEffects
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
    val (panel, ink) = brinkPastelPair(accent)
    val (badge, badgeInk) = brinkPastelPair(accent + 1)
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = panel, contentColor = ink) {
        BoxWithConstraints(Modifier.padding(BrinkSpacing.large)) {
            val compact = maxWidth < 252.dp || LocalDensity.current.fontScale >= 1.35f
            val illustration: @Composable () -> Unit = {
                BrinkMorphingBadge(MaterialShapes.Square, shape, badge, size = if (compact) 56.dp else 92.dp) {
                    Icon(icon, contentDescription = null, Modifier.size(if (compact) 26.dp else 42.dp), tint = badgeInk)
                }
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
