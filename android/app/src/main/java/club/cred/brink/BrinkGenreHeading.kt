@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun BrinkGenreHeading(category: BrinkChartCategory, title: String) {
    val base = MaterialTheme.typography.brinkEditorialMasthead
    val editorial = MaterialTheme.typography.brinkEditorialMasthead
    val style = when (category.genre) {
        1321, 1487, 1489, 1527, 1324 -> base.copy(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Bold)
        1318, 1509 -> base.copy(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
        1545, 1310, 1309 -> base.brinkRecapDisplay()
        1488, 1412, 1491 -> base.brinkDiscoverDisplay(FontWeight.ExtraBold)
        else -> base.copy(fontFamily = editorial.fontFamily, fontWeight = editorial.fontWeight,
            letterSpacing = editorial.letterSpacing)
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = BrinkSpacing.space200), horizontalArrangement = Arrangement.spacedBy(BrinkSpacing.space100),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() },
            style = style, overflow = TextOverflow.Clip)
        BrinkGenreBadge(category)
    }
}

@Composable
private fun BrinkGenreBadge(category: BrinkChartCategory) {
    val shape = when (category.genre) {
        1321, 1412, 1491 -> MaterialShapes.Gem
        1545, 1509, 1310 -> MaterialShapes.SoftBurst
        1303, 1402, 1512 -> MaterialShapes.Flower
        1318, 1533, 1488 -> MaterialShapes.Cookie6Sided
        else -> MaterialShapes.Cookie9Sided
    }
    val (fill, ink) = brinkPastelPair(category.genre)
    val motion = if (rememberBrinkDeviceProfile().decorativeEffects) {
        val swing = rememberInfiniteTransition(label = "Genre badge").animateFloat(
            initialValue = -5f, targetValue = 5f,
            animationSpec = infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "Gentle tilt")
        Modifier.graphicsLayer { rotationZ = swing.value }
    } else Modifier
    BrinkMorphingBadge(MaterialShapes.Cookie4Sided, shape, fill, motion, size = 80.dp) {
        Icon(brinkGenreIcon(category.name), null, Modifier.size(36.dp), tint = ink)
    }
}
