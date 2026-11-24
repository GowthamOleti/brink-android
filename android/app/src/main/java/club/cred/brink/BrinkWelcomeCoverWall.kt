@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)

package club.cred.brink

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/** A short reveal of chart artwork. This decoration owns a small, fixed number of image requests. */
@Composable
internal fun BrinkWelcomeCoverWall(shows: List<Show>) {
    val covers = remember(shows) {
        shows.asSequence().filter { it.artworkUrl.startsWith("https://", ignoreCase = true) }
            .distinctBy { BrinkSearchPolicy.normalizedText(it.title) }.distinctBy(Show::artworkUrl).take(20).toList()
    }
    if (covers.size < 10) return
    var appeared by remember { mutableStateOf(false) }
    val reveal = animateFloatAsState(if (appeared) 1f else 0f, MaterialTheme.motionScheme.defaultEffectsSpec(), label = "Chart artwork")
    LaunchedEffect(Unit) { appeared = true }
    BoxWithConstraints(Modifier.fillMaxWidth().height(360.dp).clipToBounds().drawWithCache {
        val shade = Brush.verticalGradient(0f to Color.Black.copy(alpha = .65f),
            .24f to Color.Black.copy(alpha = .10f), .42f to Color.Black.copy(alpha = .35f),
            .60f to Color.Black.copy(alpha = .92f), .70f to Color.Black)
        onDrawWithContent { drawContent(); drawRect(shade) }
    }, contentAlignment = Alignment.TopCenter) {
        val tile = (maxWidth / 4).coerceIn(72.dp, 112.dp)
        val gap = 8.dp
        Column(Modifier.requiredWidth(tile * 5 + gap * 4).offset(y = (-42).dp).graphicsLayer {
            rotationZ = -14f
            translationY = (1f - reveal.value) * 22.dp.toPx()
            alpha = reveal.value.coerceIn(0f, 1f)
        }, verticalArrangement = Arrangement.spacedBy(gap)) {
            covers.chunked(5).forEachIndexed { row, group ->
                Row(Modifier.offset(x = if (row % 2 == 0) 0.dp else 16.dp), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    group.forEach { show ->
                        Cover(show.artwork, artworkUrl = show.artworkUrl, size = tile, cornerRadius = 16.dp)
                    }
                }
            }
        }
    }
}
