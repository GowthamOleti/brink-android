@file:OptIn(androidx.compose.material3.ExperimentalMaterial3ExpressiveApi::class)
package club.cred.brink

import android.os.Build
import android.os.PowerManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

internal data class BrinkStripArtwork(val episodeId: String, val resource: Int, val url: String, val fallbackUrl: String)

@Composable
internal fun rememberBrinkPlayerStripMotion(artwork: BrinkStripArtwork): BrinkPlayerStripMotion {
    val context = LocalContext.current
    val decorative = rememberBrinkDeviceProfile().decorativeEffects
    val motion = remember { BrinkPlayerStripMotion(artwork) }
    val scheme = MaterialTheme.motionScheme
    val latestArtwork by rememberUpdatedState(artwork)
    SideEffect { motion.refreshArtwork(artwork) }
    LaunchedEffect(artwork.episodeId) {
        val animate = motion.artwork.episodeId != artwork.episodeId
        val durationScale = coroutineContext[MotionDurationScale]?.scaleFactor ?: 1f
        val power = context.getSystemService(PowerManager::class.java)
        val hot = Build.VERSION.SDK_INT >= 29 && (power?.currentThermalStatus ?: 0) >= PowerManager.THERMAL_STATUS_CRITICAL
        motion.present(latestArtwork, animate && durationScale > 0f, decorative && !hot && power?.isPowerSaveMode != true, scheme)
        motion.refreshArtwork(latestArtwork)
    }
    return motion
}

/** The cover travels from below the center of the band, catches light, then docks at the leading edge. */
@Stable
internal class BrinkPlayerStripMotion(initial: BrinkStripArtwork) {
    var artwork by mutableStateOf(initial)
        private set

    // A single cover path with stops for its start, center, dock, and episode-swap exit.
    private val travel = Animatable(2f, visibilityThreshold = .005f)
    private val sheen = Animatable(-1f)
    private var detailed by mutableStateOf(false)
    var showingSheen by mutableStateOf(false)
        private set

    fun refreshArtwork(latest: BrinkStripArtwork) {
        if (artwork.episodeId == latest.episodeId) artwork = latest
    }

    /** The artwork moves on its own layer while playback controls stay available. */
    suspend fun present(next: BrinkStripArtwork, animate: Boolean, useDetailedMotion: Boolean, scheme: MotionScheme) {
        showingSheen = false
        if (!animate) {
            artwork = next
            detailed = false
            travel.snapTo(2f)
            return
        }
        if (artwork.episodeId != next.episodeId && travel.value >= 1.99f) {
            travel.animateTo(3f, scheme.fastEffectsSpec())
        }
        artwork = next
        detailed = useDetailedMotion
        travel.snapTo(0f)
        if (detailed) {
            // A brief highlight follows the cover into its slot, while it is already moving.
            sheen.snapTo(-1f)
            showingSheen = true
            coroutineScope {
                launch { sheen.animateTo(1f, tween(360, easing = LinearEasing)) }
                travel.animateTo(2f, scheme.defaultSpatialSpec())
            }
            showingSheen = false
        } else travel.animateTo(2f, scheme.fastSpatialSpec())
        detailed = false
    }

    fun artworkLayer(centerTravel: Dp, direction: Float): Modifier = Modifier.graphicsLayer {
        val position = travel.value
        val exit = (position - 2f).coerceIn(0f, 1f)
        val entrance = (position / 2f).coerceIn(0f, 1f)
        compositingStrategy = CompositingStrategy.ModulateAlpha
        if (detailed) {
            val rise = position.coerceIn(0f, 1f)
            val settle = (position - 1f).coerceIn(0f, 1f)
            translationX = direction * (centerTravel.toPx() * (1f - settle) - 18.dp.toPx() * exit)
            translationY = 80.dp.toPx() * (1f - rise)
            val scale = lerp(.4f, 1.08f, rise) - .08f * settle
            scaleX = scale
            scaleY = scale
            rotationZ = -10f * direction * (1f - settle)
            alpha = rise * (1f - exit)
        } else {
            translationX = -18.dp.toPx() * direction * exit
            translationY = 24.dp.toPx() * (1f - entrance)
            alpha = entrance * (1f - exit)
        }
    }.then(if (detailed) Modifier.drawWithCache {
        val radius = size.minDimension * .82f
        val halo = Brush.radialGradient(listOf(Color.White.copy(alpha = .24f), Color.Transparent), size.center, radius)
        onDrawBehind {
            val bloom = (1f - kotlin.math.abs(1f - travel.value)).coerceIn(0f, 1f)
            if (bloom > 0f) drawCircle(halo, radius = radius, alpha = bloom)
        }
    } else Modifier)

    fun sheenLayer(cornerRadius: Dp): Modifier = Modifier.drawWithCache {
        // The iOS sweep is a nearly upright beam with a bright core and soft edges.
        val angle = -5.0 * PI / 180.0
        val spread = Offset(cos(angle).toFloat(), sin(angle).toFloat()) * 26.dp.toPx()
        val center = Offset(0f, size.height / 2f)
        val clear = Color.White.copy(alpha = 0f)
        val edge = Color.White.copy(alpha = .12f)
        val shoulder = Color.White.copy(alpha = .50f)
        val core = Color.White.copy(alpha = .76f)
        val brush = Brush.linearGradient(
            0f to clear, .18f to edge, .32f to shoulder, .40f to core,
            .60f to core, .68f to shoulder, .82f to edge, 1f to clear,
            start = center - spread, end = center + spread,
        )
        val travel = size.width + 32.dp.toPx()
        val radius = CornerRadius(cornerRadius.toPx())
        onDrawWithContent {
            drawContent()
            val x = size.width / 2f + sheen.value * travel
            // Move the gradient through the stationary rounded cover, including past both edges.
            translate(left = x) {
                drawRoundRect(brush, topLeft = Offset(-x, 0f), size = size, cornerRadius = radius)
            }
        }
    }
}
